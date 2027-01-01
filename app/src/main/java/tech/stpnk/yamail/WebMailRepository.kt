package tech.stpnk.yamail

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class WebBootstrap(val account: MailAccount, val accounts: List<Pair<String, String>>)

class MailRepository(private val account: MailAccount, private val profile: WebProfile, private val transport: MailTransport,
                     private val readAttachment: (OutgoingAttachment) -> ByteArray = { throw WebMailException("Файл вложения недоступен") }) {
    private val connectionId = UUID.randomUUID().toString()
    private var requestKey = account.ckey
    private val mutatingModels = setOf("change", "label", "unlabel", "archiveCreate", "folderClear", "settingsUpdate", "initCompose")

    private fun models(requests: List<Pair<String, JSONObject>>, compose: Boolean = false): Map<String, Any> {
        // Composer reads also need the composer key rather than the stored mail
        // key. Identity is excluded so the refresh itself cannot recurse.
        if (requests.any { it.first in mutatingModels || (compose && it.first != "identity") }) refreshRequestKey(compose)
        val request = JSONObject().put("models", JSONArray().apply {
            requests.forEach { (operation, params) -> put(JSONObject().put("name", profile.model(operation)).put("params", params)
                .put("meta", JSONObject().put("requestAttempt", 1))) }
        }).put("_service", if (compose) profile.value("composeService") else account.service.ifBlank { profile.value("service") })
            .put("_version", if (compose) profile.value("composeVersion") else account.version.ifBlank { profile.value("version") })
            .put("_connection_id", connectionId).put("_reqid", UUID.randomUUID().toString())
        if (account.webUid.isNotBlank()) request.put("_uid", account.webUid)
        if (requestKey.isNotBlank()) request.put("_ckey", requestKey)
        val response = transport.post(profile.value(if (compose) "composeModelsPath" else "modelsPath"), request)
        val uid = response.optString("uid")
        if (!uid.matches(Regex("[0-9]{1,30}")) || (account.webUid.isNotBlank() && uid != account.webUid)) throw WebSessionRequiredException()
        val rows = response.optJSONArray("models") ?: throw WebMailException("Не удалось прочитать ответ веб-почты")
        val result = mutableMapOf<String, Any>()
        for ((operation, _) in requests) {
            val row = (0 until rows.length()).map { rows.getJSONObject(it) }.find { it.optString("name") == profile.model(operation) }
                ?: throw WebMailException("Веб-почта не вернула запрошенные данные")
            if (row.optString("status") != "ok") {
                val stage = when (operation) {
                    "identity" -> "проверку аккаунта"; "initCompose" -> "подготовку редактора"; "change" -> "изменение письма"
                    "folderClear" -> "очистку папки"; else -> "запрос данных"
                }
                throw WebMailException("Веб-почта отклонила $stage.")
            }
            val data = row.opt("data") ?: throw WebMailException("Пустой ответ веб-почты")
            if (data is JSONObject && data.has("error") && !data.isNull("error") && data.opt("error") !in listOf("", false, 0))
                throw WebMailException("Веб-почта не подтвердила действие")
            result[operation] = data
        }
        val identity = result["identity"] as? JSONObject
        if (identity != null && identity.optString("uid") != uid) throw WebSessionRequiredException()
        transport.validated(uid)
        return result
    }

    private fun model(operation: String, params: JSONObject = JSONObject(), compose: Boolean = false): Any =
        models(listOf(operation to params), compose).getValue(operation)

    private fun refreshRequestKey(compose: Boolean = false) {
        requestKey = ""
        val identity = model("identity", compose = compose) as JSONObject
        requestKey = identity.optString("ckey").takeIf { it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl) }
            ?: throw WebSessionRequiredException()
    }

    fun bootstrap(): WebBootstrap {
        val result = models(listOf("identity", "folders", "labels", "accounts").map { it to JSONObject() })
        val identity = result.getValue("identity") as JSONObject
        val uid = identity.getString("uid")
        if (account.webUid.isNotBlank() && uid != account.webUid) throw WebSessionRequiredException()
        val candidates = (result.getValue("accounts") as JSONArray).objects().mapNotNull {
            val email = it.optString("default_email")
            if (email.isBlank()) null else it.getString("uid") to email
        }
        val email = candidates.find { it.first == uid }?.second ?: identity.optJSONArray("email")?.objects()?.firstOrNull()?.let {
            it.getString("login") + "@" + it.getString("domain")
        } ?: throw WebMailException("Не удалось определить адрес аккаунта")
        val folders = (result.getValue("folders") as JSONObject).getJSONArray("folders").objects()
        val inbox = folders.find { it.optString("symbol") == "inbox" }?.getString("fid")
            ?: throw WebMailException("Веб-почта не вернула папку Входящие")
        val labels = (result.getValue("labels") as JSONObject).getJSONArray("labels").objects()
        val important = labels.find { it.optString("symbolicName") == profile.value("importantSymbol") }?.getString("lid") ?: ""
        val connected = account.copy(email = email, cookies = transport.cookies, webUid = uid,
            ckey = identity.optString("ckey").ifBlank { account.ckey }, inboxFid = inbox, importantLabel = important)
        if (!connected.hasWebSession) throw WebSessionRequiredException()
        return WebBootstrap(connected, candidates)
    }

    fun folders(): List<MailFolder> {
        val data = model("folders") as JSONObject
        val rows = data.getJSONArray("folders").objects()
        val parents = mutableMapOf<String, String>()
        rows.forEach { parent -> parent.optJSONArray("subfolder")?.let { children ->
            for (i in 0 until children.length()) if (children.opt(i) is String) parents[children.getString(i)] = parent.getString("fid")
        } }
        return rows.map {
            val symbol = it.optString("symbol")
            val name = if (symbol == "inbox") "INBOX" else it.getString("fid")
            MailFolder(name, MailPresentation.folderName(symbol, it.optString("name")), it.optInt("new"), listOf(symbol), parents[it.getString("fid")].orEmpty(), it.optInt("count"))
        }
    }

    fun accountProfile(): MailSummary {
        val settings = model("settings") as JSONObject
        val name = settings.optString("from_name").ifBlank { account.email }
        val address = "\"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\" <${account.email}>"
        val avatars = model("avatars", JSONObject().put("parsed", JSONArray().put(address).toString())) as JSONObject
        val avatar = avatars.optJSONObject(address)
        return MailSummary(MailRef("", ""), name, "", 0, false, false, false, senderEmail = account.email,
            avatarUrl = avatar?.optString("url").orEmpty(), avatarText = avatar?.optString("mono").orEmpty(), avatarColor = avatar?.optString("color").orEmpty())
    }

    private fun fid(folder: String) = if (folder == "INBOX") account.inboxFid else folder
    fun messages(folder: String, offset: Int = 0, query: String = "", unread: Boolean = false, important: Boolean = false,
                 category: String = "", attachments: Boolean = false, pinned: Boolean = false, threaded: Boolean = true): MailPage {
        val params = JSONObject().put("first", offset).put("mcount", 30)
        if (threaded) params.put("threaded", "yes")
        if (category.isNotBlank()) params.put("tab", profile.category(category))
        else if (!pinned) params.put(if (query.isNotBlank() || unread || attachments) "search_fid" else "fid", fid(folder))
        if (query.isNotBlank() || unread) params.put("request", query)
        if (attachments) params.put("has_attachments", "yes")
        if (unread) params.put("search_unread", "yes")
        if (important) {
            if (account.importantLabel.isBlank()) throw WebMailException("Метка важных писем недоступна")
            params.put("lid", account.importantLabel)
        }
        if (pinned) params.put("lid", pinnedLid())
        return WebMailData.page(model("messages", params) as JSONObject, account.importantLabel, offset)
    }

    fun body(ref: MailRef): MailBody {
        val params = JSONObject().put("mid", ref.mid)
        val result = models(listOf("message" to params, "body" to params))
        return WebMailData.body(result.getValue("message") as JSONObject, result.getValue("body") as JSONObject, account.importantLabel)
    }
    fun translationLanguages(): List<TranslationLanguage> {
        val data = model("translationLanguages", JSONObject().put("lang", "ru")) as JSONObject
        val values = data.optJSONArray("translationLangs")?.objects().orEmpty().mapNotNull { item ->
            val code = item.optString("lang"); val name = item.optString("name")
            if (!YandexMailTranslator.validLanguage(code) || name.isBlank()) null else TranslationLanguage(code, name)
        }.distinctBy { it.code }.sortedBy { it.name.lowercase(java.util.Locale("ru")) }
        if (values.isEmpty()) throw WebMailException("Не удалось получить языки перевода")
        return values
    }

    fun thread(ref: MailRef, offset: Int = 0): MailPage {
        validateRefs(listOf(ref)); require(ref.threadId.isNotBlank()) { "Идентификатор цепочки отсутствует" }
        val pageSize = 10
        val params = JSONObject().put("first", offset).put("tid", ref.threadId).put("mcount", pageSize)
        return WebMailData.page(model("messages", params) as JSONObject, account.importantLabel, offset)
            // Thread pages can include neighbours beyond the requested window.
            // Advancing by their count skips messages; overlaps are deduplicated by the reader.
            .let { it.copy(nextOffset = offset + minOf(pageSize, it.messages.size),
                messages = it.messages.map { message -> message.copy(ref = message.ref.copy(accountId = account.id, threadId = "")) }) }
    }

    fun serverDraft(ref: MailRef): ComposeDraft {
        validateRefs(listOf(ref))
        val params = JSONObject().put("ids", ref.mid).put("mailboxUid", JSONObject.NULL).put("usePublicName", "")
        val bodyParams = JSONObject(params.toString()).put("draft", "true").put("frequency", "0").put("is_spam", "false").put("raw", "false")
        val result = models(listOf("message" to params, "body" to bodyParams), compose = true)
        val data = result.getValue("body") as JSONObject
        val message = result.getValue("message") as JSONObject
        val parts = data.optJSONArray("body")?.objects().orEmpty()
        val plain = parts.filter { it.optString("subtype") == "plain" }.joinToString("\n") { it.optString("content") }
        val html = parts.filter { it.optString("subtype") == "html" }.joinToString("\n") { it.optString("content") }
        val info = data.optJSONObject("info") ?: throw WebMailException("Не удалось прочитать черновик")
        val attachments = data.optJSONArray("attachment")?.objects().orEmpty().map { part ->
            OutgoingAttachment(part.optString("name").ifBlank { part.optString("filename", "attachment") },
                part.optString("type", "application") + "/" + part.optString("subtype", "octet-stream"),
                part.optInt("length", part.optInt("size")), partId = part.getString("hid"))
        }
        val text = plain.ifBlank { android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY).toString() }
        return ComposeDraft(WebMailData.address(info, "to"), WebMailData.address(info, "cc"), WebMailData.address(info, "bcc"),
            message.optString("subject"), text, info.optString("in-reply-to"), signature = "", serverMid = ref.mid,
            messageId = info.optString("message-id"), attachments = attachments, originalHtml = html.ifBlank { null }, originalText = text)
    }

    fun replyAddresses(ref: MailRef, all: Boolean): Pair<String, String> {
        val data = model("body", JSONObject().put("mid", ref.mid)) as JSONObject
        val info = data.optJSONObject("info") ?: throw WebMailException("Не удалось прочитать получателей")
        val reply = WebMailData.address(info, "reply-to").ifBlank { WebMailData.address(info, "from") }
        val cc = if (all) listOf(WebMailData.address(info, "to"), WebMailData.address(info, "cc"))
            .flatMap { javax.mail.internet.InternetAddress.parse(it).toList() }.filterNot { it.address.equals(account.email, true) }.distinctBy { it.address.lowercase() }.joinToString(", ") else ""
        return reply to cc
    }

    fun flag(ref: MailRef, flag: MailFlag, value: Boolean) = flag(listOf(ref), flag, value)
    fun flag(refs: List<MailRef>, flag: MailFlag, value: Boolean) {
        validateRefs(refs)
        if (flag == MailFlag.READ) {
            model("change", ids(refs).put("action", profile.action(if (value) "read" else "unread")))
        }
        else {
            if (account.importantLabel.isBlank()) throw WebMailException("Метка важных писем недоступна")
            applyLabel(refs, account.importantLabel, value)
        }
    }

    private fun validateRefs(refs: List<MailRef>) {
        require(refs.isNotEmpty() && refs.all { it.accountId.isBlank() || it.accountId == account.id }) { "Письма относятся к другому аккаунту" }
    }
    private fun ids(refs: List<MailRef>, labels: Boolean = false): JSONObject {
        validateRefs(refs)
        return JSONObject().put(if (labels) "ids" else "mids", JSONArray(refs.filter { it.threadId.isBlank() }.map { it.mid }.distinct()))
            // Message changes use the list's t-prefixed ID, while label changes
            // and thread reads use the numeric thread ID kept in MailRef.
            .put("tids", JSONArray(refs.map { it.threadId }.filter { it.isNotBlank() }.distinct().map { if (labels) it else "t$it" }))
    }
    fun move(ref: MailRef, target: String) = move(listOf(ref), target)
    fun move(refs: List<MailRef>, target: String) {
        model("change", ids(refs).put("action", profile.action("move")).put("movefile", fid(target)))
    }
    fun moveTo(refs: List<MailRef>, symbol: String) {
        validateRefs(refs)
        var target = folders().find { symbol in it.attributes }?.name
        if (target == null && symbol == "archive") {
            val created = model("archiveCreate") as JSONObject
            target = created.getString("fid")
        }
        if (target.isNullOrBlank()) throw WebMailException("Папка недоступна: ${MailPresentation.folderName(symbol, symbol)}")
        if (symbol == "trash") {
            require(refs.none { fid(it.folder) == target }) { "Письмо уже в Удалённых. Для безвозвратного удаления используйте очистку папки." }
            model("change", ids(refs).put("action", profile.action("delete")).put("movefile", target))
        } else move(refs, target)
    }
    fun spam(refs: List<MailRef>) {
        validateRefs(refs)
        val target = folders().find { "spam" in it.attributes }?.name ?: throw WebMailException("Папка Спам недоступна")
        model("change", ids(refs).put("action", profile.action("spam")).put("movefile", target).put("originalAction", "spam"))
    }
    fun labels(): List<MailLabel> = (model("labels") as JSONObject).getJSONArray("labels").objects()
        .filter { it.optString("symbolicName").isBlank() }.map { MailLabel(it.getString("lid"), it.getString("name")) }
    fun applyLabel(refs: List<MailRef>, label: String, value: Boolean = true) {
        model(if (value) "label" else "unlabel", ids(refs, true).put("lid", JSONArray().put(label)))
    }

    fun pinned(ref: MailRef): Boolean {
        validateRefs(listOf(ref))
        val lid = pinnedLid()
        val message = model("message", JSONObject().put("mid", ref.mid)) as JSONObject
        return message.optJSONArray("lid")?.let { values -> (0 until values.length()).any { values.optString(it) == lid } } ?: false
    }
    fun pin(refs: List<MailRef>, value: Boolean) {
        validateRefs(refs); refreshRequestKey()
        applyLabel(refs, pinnedLid(), value)
    }
    private fun pinnedLid(): String {
        val labels = (model("labels") as JSONObject).getJSONArray("labels").objects()
        return labels.find { it.optString("symbolicName") == profile.value("pinnedSymbol") }?.getString("lid")
            ?: throw WebMailException("Закрепление недоступно для этого ящика")
    }
    fun clearFolder(folder: String) {
        val target = folders().find { it.name == folder } ?: throw WebMailException("Папка недоступна")
        require(target.attributes.any { it in listOf("trash", "spam") }) { "Безвозвратная очистка доступна только для Спама и Удалённых" }
        model("folderClear", JSONObject().put("fid", fid(folder)).put("method", profile.value("clearMethod")))
    }

    private fun signatureRows(): JSONArray = (model("signatures") as JSONObject).getJSONArray("signs")
    fun suggestContacts(query: String = ""): List<String> {
        require(query.length <= 200) { "Слишком длинный запрос контактов" }
        val params = JSONObject().put("climit", "5").put("glimit", "5").put("friendly_org_users_is_external", "")
            .put("usePublicName", "").put("reqId", UUID.randomUUID().toString()).put("reqid", UUID.randomUUID().toString())
        if (query.isBlank()) params.put("popular", "true") else params.put("q", query).put("useAbook", "on")
        val contacts = (model("contactSuggest", params, compose = true) as JSONObject).optJSONArray("contacts")?.objects().orEmpty()
        return contacts.mapNotNull { row ->
            val email = row.optString("email").ifBlank { row.optJSONArray("emails")?.objects()?.firstOrNull()?.optString("value").orEmpty() }
            if (email.any(Char::isISOControl)) return@mapNotNull null
            try {
                val address = javax.mail.internet.InternetAddress(email, true); address.validate()
                val name = row.optString("publicName").ifBlank { row.optString("name") }.filterNot(Char::isISOControl)
                if (name.isBlank()) address.toUnicodeString() else javax.mail.internet.InternetAddress(address.address, name, "UTF-8").toUnicodeString()
            } catch (_: javax.mail.internet.AddressException) { null }
        }.distinct().take(5)
    }
    fun serverSignatures(): List<MailSignature> = signatureRows().objects().map { MailSignature(it.getInt("_idx"), it.optString("text"), it.optBoolean("isDefault")) }
    fun saveSignature(id: Int?, text: String?, expectedHtml: String? = null): List<MailSignature> {
        require(id != null || text != null) { "Выберите подпись" }
        refreshRequestKey()
        val original = signatureRows().objects()
        if (id != null && original.none { it.optInt("_idx", -1) == id }) throw WebMailException("Подпись изменилась на сервере. Обновите список.")
        if (id != null && expectedHtml != null && original.first { it.getInt("_idx") == id }.optString("text") != expectedHtml)
            throw WebMailException("Подпись изменилась на сервере. Обновите список перед сохранением.")
        fun editable(row: JSONObject) = JSONObject(row.toString())
        val rows = original.map(::editable).toMutableList()
        val html = text?.let(WebMailData::html)
        if (id != null) {
            val position = rows.indexOfFirst { it.getInt("_idx") == id }
            if (html == null) rows.removeAt(position) else rows[position].put("text", html)
        } else if (html != null) rows.add(JSONObject().put("_idx", (original.maxOfOrNull { it.getInt("_idx") } ?: -1) + 1)
            .put("emails", JSONArray()).put("isDefault", rows.isEmpty()).put("text", html))
        if (rows.isNotEmpty() && original.any { it.optBoolean("isDefault") } && rows.none { it.optBoolean("isDefault") })
            rows.first().put("isDefault", true)
        val params = JSONObject().put("list", "signs").put("params", JSONObject().put("signs", JSONArray(rows)).toString())
        model("settingsUpdate", params)
        val refreshed = signatureRows().objects()
        fun contents(values: List<JSONObject>) = values.map { Triple(it.optString("text"), it.optBoolean("isDefault"), it.optJSONArray("emails")?.toString() ?: "[]") }
        if (contents(rows) != contents(refreshed))
            throw WebMailException("Сервер пока не подтвердил изменение подписи. Обновите список перед повтором.")
        return refreshed.map { MailSignature(it.getInt("_idx"), it.optString("text"), it.optBoolean("isDefault")) }
    }

    private fun subscriptionRequest(operation: String, body: JSONObject): JSONObject {
        if (operation == "subscriptionsUpdatePath") {
            refreshRequestKey()
            body.put("_ckey", requestKey)
        } else model("identity") // Validate the mailbox before accepting a response without a UID.
        val path = profile.value(operation) + "?client_name=" + MailWebOrigin.encode(profile.value("subscriptionClientName")) +
            "&client_version=" + MailWebOrigin.encode(profile.value("subscriptionClientVersion")) +
            "&connection_id=" + MailWebOrigin.encode(connectionId) + "&uid=" + MailWebOrigin.encode(account.webUid)
        val response = transport.post(path, body)
        if (response.has("error") || response.has("errors")) throw WebMailException("Веб-почта не подтвердила настройку рассылки")
        return response.optJSONObject("result") ?: throw WebMailException("Не удалось прочитать настройки рассылок")
    }
    fun subscriptions(): MailSubscriptions {
        val settings = model("settings") as JSONObject
        val optin = settings.opt("isOptinSubsEnabled") in listOf(true, 1, "1", "true")
        val result = subscriptionRequest("subscriptionsPath", JSONObject().put("withEmailsInfo", true)
            .put("optinEnabled", optin).put("optinEnabledAt", System.currentTimeMillis() / 1000))
        fun read(key: String, hidden: Boolean) = result.getJSONArray(key).objects().map { row ->
            MailSubscription(row.getString("email"), row.optString("displayName").ifBlank { row.getString("email") }, hidden,
                row.optJSONObject("avatar")?.optString("url").orEmpty(), row.optJSONObject("monogram")?.optString("letters").orEmpty(),
                row.optJSONObject("monogram")?.optString("color").orEmpty())
        }
        return MailSubscriptions(read("active", false) + read("hidden", true), optin)
    }
    fun setSubscription(item: MailSubscription, hidden: Boolean, moveExisting: Boolean, optinEnabled: Boolean): MailSubscriptions {
        subscriptionRequest("subscriptionsUpdatePath", JSONObject().put("optinEnabled", optinEnabled)
            .put("connectionId", connectionId).put("subscriptions", JSONArray().put(JSONObject().put("email", item.email)
                .put("action", profile.action(if (hidden) "hideSubscription" else "activateSubscription")).put("moveExisting", moveExisting))))
        val refreshed = subscriptions()
        if (refreshed.items.none { it.email.equals(item.email, true) && it.hidden == hidden })
            throw WebMailException("Настройка ещё не подтверждена сервером. Обновите список рассылок перед повтором.")
        return refreshed
    }

    fun attachment(ref: MailRef, index: Int): ByteArray {
        val part = body(ref).attachments.firstOrNull { it.index == index } ?: throw WebMailException("Вложение недоступно")
        if (part.size > 20 * 1024 * 1024) throw WebMailException("Вложение больше 20 МБ")
        return transport.download(profile.value("attachmentPath") + MailWebOrigin.encode(part.name) + "?hid=" +
            MailWebOrigin.encode(part.partId) + "&ids=" + MailWebOrigin.encode(ref.mid) + "&name=" + MailWebOrigin.encode(part.name))
    }

    fun newMail(previous: NewMailState?, current: () -> Boolean = { true }): Pair<NewMailState, List<MailSummary>> {
        val before = previous?.takeIf { it.accountUid == account.webUid }
        val found = linkedMapOf<String, MailSummary>()
        var offset = 0
        var boundaryTime = before?.newestDate
        fun checkActive() {
            if (!current() || Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Проверка почты прервана")
        }
        while (true) {
            checkActive()
            // Thread summaries hide multiple arrivals in the same conversation.
            val page = messages("INBOX", offset, threaded = false)
            checkActive()
            val added = page.messages.count { found.putIfAbsent(it.ref.mid, it) == null }
            if (boundaryTime == null) boundaryTime = page.messages.maxOfOrNull { it.date } ?: 0L
            // First connection records a baseline, never replays the mailbox.
            // Equal timestamps must be scanned completely before stopping.
            if (!page.hasMore || page.messages.any { it.date < boundaryTime!! }) break
            if (page.nextOffset <= offset || added == 0)
                throw WebMailException("Сервер не продолжил список писем. Проверка будет повторена без потери позиции.")
            offset = page.nextOffset
        }
        val messages = found.values.toList()
        return MailRules.nextState(account.webUid, messages, before) to MailRules.newMessages(before, account.webUid, messages)
    }

    fun send(draft: ComposeDraft, signature: String, beforeSubmit: () -> Unit = {}) { submit(draft, signature, false, beforeSubmit) }
    fun saveServerDraft(draft: ComposeDraft, signature: String): ComposeDraft = submit(draft, signature, true) {}
    private fun submit(draft: ComposeDraft, signature: String, save: Boolean, beforeSubmit: () -> Unit): ComposeDraft {
        require(draft.attachments.sumOf { it.size.toLong() } <= 25 * 1024 * 1024) { "Общий размер вложений больше 25 МБ" }
        val now = System.currentTimeMillis()
        require(draft.sendAt == 0L || draft.sendAt in (now + 1)..(now + 365L * 24 * 60 * 60 * 1000)) { "Выберите будущее время отправки в пределах года" }
        require(draft.replyReminderAt == 0L || draft.replyReminderAt > maxOf(now + 1000, draft.sendAt)) { "Напоминание должно быть позже отправки" }
        val messageId = draft.messageId.ifBlank { (model("initCompose", compose = true) as JSONObject).getString("messageId") }
        val uploaded = mutableListOf<String>()
        var attachmentBytes = draft.attachments.filter { it.uri.isBlank() }.sumOf { it.size.toLong() }
        for (attachment in draft.attachments.filter { it.uri.isNotBlank() }) {
            val bytes = readAttachment(attachment)
            require(bytes.size <= 20 * 1024 * 1024) { "Вложение больше 20 МБ" }
            attachmentBytes += bytes.size
            require(attachmentBytes <= 25 * 1024 * 1024) { "Общий размер вложений больше 25 МБ" }
            refreshRequestKey(compose = true)
            val query = mapOf("_ckey" to requestKey, "_uid" to account.webUid, "_connection_id" to connectionId,
                "_service" to profile.value("composeService"), "_version" to profile.value("composeVersion"), "_locale" to "ru")
                .entries.joinToString("&") { MailWebOrigin.encode(it.key) + "=" + MailWebOrigin.encode(it.value) }
            val response = transport.upload(profile.value("uploadPath") + "?" + query, attachment.name, attachment.type, bytes)
            val id = response.optJSONObject("write_attachment")?.optString("id").orEmpty()
            if (id.isBlank()) throw WebMailException("Сервер не подтвердил загрузку вложения")
            uploaded.add(id)
        }
        val text = draft.body + if (signature.isBlank()) "" else "\n\n$signature"
        val html = if (draft.originalHtml != null && draft.body == draft.originalText && signature.isBlank()) draft.originalHtml else WebMailData.html(text)
        // Reading files and uploading attachments may take long enough to age the
        // compose key. Refresh before submission, outside the uncertain-send block.
        refreshRequestKey(compose = true)
        val fields = linkedMapOf("to" to draft.to, "cc" to draft.cc, "bcc" to draft.bcc, "subj" to draft.subject,
            "from_mailbox" to account.email, "from_name" to "", "message_id" to messageId,
            "send" to html, "ttype" to "html",
            "nosend" to if (save) "yes" else "", "save_symbol" to "draft", "overwrite" to draft.serverMid, "store_fid" to "", "parts_json" to "",
            "att_ids" to "", "parts" to "",
            "withUpdatedUndoAndDelayedErrorHandling" to "yes",
            "send_time" to if (draft.sendAt == 0L) "" else draft.sendAt.toString(),
            "remind_period" to if (draft.replyReminderAt == 0L) "" else ((draft.replyReminderAt - System.currentTimeMillis()) / 1000).coerceAtLeast(1).toString(),
            "notify_on_send" to if (draft.deliveryReport) "yes" else "no",
            "inreplyto" to draft.replyId, "references" to draft.replyId, "send_type" to "native",
            "_uid" to account.webUid, "_mailboxUid" to "", "mailboxUid" to "",
            "_ckey" to requestKey, "_connection_id" to connectionId, "current_time" to "")
        require(draft.sendAt == 0L || draft.sendAt > System.currentTimeMillis()) { "Время отправки уже наступило. Выберите новое время." }
        require(draft.replyReminderAt == 0L || draft.replyReminderAt > System.currentTimeMillis() + 1000) { "Время напоминания уже наступило. Выберите новое время." }
        beforeSubmit()
        val formFields = fields.flatMap { (key, value) ->
            val values = when (key) {
                "att_ids" -> uploaded
                "parts" -> draft.attachments.filter { it.uri.isBlank() && it.partId.isNotBlank() }.map { it.partId }
                else -> emptyList()
            }
            if (values.isEmpty()) listOf(key to value) else values.map { key to it }
        }
        val response = try { transport.form(profile.value(if (save) "savePath" else "sendPath"), formFields) }
            catch (error: WebSessionRequiredException) { throw error }
            catch (_: java.io.IOException) { throw MailSubmissionUncertainException() }
        val deliveryStatus = response.optJSONObject("\$sendbernar")?.optString("status")
        if (response.optString("status") in setOf("error", "illegal_params") || deliveryStatus in setOf("error", "bad_request"))
            throw WebMailException("Сервер отклонил письмо. Проверьте получателей и вложения.")
        // A send acknowledgement does not have to contain a stored draft ID.
        // Immediate sends and saved/delayed messages have different response shapes.
        val confirmed = response.optString("status") == "ok" && deliveryStatus == "ok"
        if (!confirmed || (save && response.optString("storedmid").isBlank()))
            throw MailSubmissionUncertainException()
        transport.validated(account.webUid)
        if (!save) return draft.copy(uncertain = false)
        val attachments = response.optJSONArray("attachment")?.objects().orEmpty().map {
            OutgoingAttachment(it.getString("name"), it.optString("type", "application") + "/" + it.optString("subtype", "octet-stream"),
                it.optInt("length", it.optInt("size")), partId = it.getString("hid"))
        }
        if (save && attachments.size != draft.attachments.size) throw MailSubmissionUncertainException()
        return draft.copy(serverMid = response.getString("storedmid"), messageId = response.optString("message_id").ifBlank { messageId },
            body = text, signature = "", uncertain = false, attachments = attachments, originalHtml = html, originalText = text)
    }

    companion object {
        fun create(context: Context, account: MailAccount): MailRepository {
            val storage = MailStorage(context)
            val current = storage.accounts().find { it.id == account.id && it.webUid == account.webUid } ?: account
            return MailRepository(current, WebProfile.load(context), BrowserMailTransport(current, storage)) { attachment ->
                require(attachment.uri.startsWith("content://")) { "Недопустимый адрес вложения" }
                context.contentResolver.openInputStream(android.net.Uri.parse(attachment.uri))?.use { input ->
                    val result = java.io.ByteArrayOutputStream(); val bytes = ByteArray(16384)
                    while (true) {
                        val count = input.read(bytes); if (count < 0) break
                        require(result.size() + count <= 20 * 1024 * 1024) { "Вложение больше 20 МБ" }
                        result.write(bytes, 0, count)
                    }
                    result.toByteArray()
                } ?: throw WebMailException("Файл вложения недоступен. Выберите его заново.")
            }
        }
    }
}

internal fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

object WebMailData {
    fun address(data: JSONObject, type: String): String = data.optJSONArray("field")?.objects()?.filter { it.optString("type") == type }
        ?.joinToString(", ") { val email = it.optString("email"); val name = it.optString("name"); if (name.isBlank()) email else "$name <$email>" } ?: ""

    fun summary(data: JSONObject, importantLabel: String): MailSummary {
        val labels = data.optJSONArray("lid")
        val sender = data.optJSONArray("field")?.objects()?.firstOrNull { it.optString("type") == "from" }
        val email = sender?.optString("email") ?: ""
        val name = sender?.optString("name")?.trim()?.trim('"').orEmpty().ifBlank { email }.ifBlank { "Без отправителя" }
        val avatar = sender?.optJSONObject("avatar")
        val attachments = data.optJSONArray("attachments")?.objects() ?: emptyList()
        val preview = attachments.firstOrNull { it.optString("preview_url").isNotBlank() }
            ?: attachments.firstOrNull { it.optString("mime_type").startsWith("image/") && it.optLong("size") in 1..2 * 1024 * 1024 }
        val threadId = if (data.optInt("count", 1) > 1 || data.optString("mid").startsWith("t")) data.optString("tid").ifBlank { data.getString("mid") }.removePrefix("t") else ""
        val baseSubject = data.optString("subject").ifBlank { "Без темы" }
        val prefix = data.optString("subject_prefix").trim()
        val subject = if (threadId.isBlank() && prefix.isNotBlank() && !baseSubject.startsWith(prefix, true)) "$prefix $baseSubject" else baseSubject
        return MailSummary(MailRef(data.getString("fid"), data.optString("last_mid").ifBlank { data.getString("mid") }, threadId = threadId),
            name, subject,
            data.optJSONObject("date")?.optLong("timestamp") ?: 0L,
            data.optInt("new") > 0, importantLabel.isNotBlank() && labels != null && (0 until labels.length()).any { labels.optString(it) == importantLabel },
            attachments.isNotEmpty(), data.optString("firstline"), data.optInt("count", 1), email,
            avatar?.optString("url").orEmpty(), avatar?.optString("mono").orEmpty(), avatar?.optString("color").orEmpty(),
            preview?.optString("preview_url").orEmpty().ifBlank { preview?.optString("download_url").orEmpty() }, (preview ?: attachments.firstOrNull())?.optString("name").orEmpty())
    }
    fun page(data: JSONObject, importantLabel: String, offset: Int): MailPage {
        val rows = data.getJSONArray("messages").objects()
        return MailPage(rows.map { summary(it, importantLabel) }, data.optJSONObject("details")?.optBoolean("has-more-pages") ?: false, offset + rows.size)
    }
    fun body(message: JSONObject, data: JSONObject, importantLabel: String): MailBody {
        val parts = data.optJSONArray("body")?.objects() ?: emptyList()
        val html = parts.filter { it.optString("subtype") == "html" }.joinToString("\n") { it.optString("content") }.ifBlank { null }
        val text = parts.filter { it.optString("subtype") == "plain" }.joinToString("\n") { it.optString("content") }
            .ifBlank { html?.let(::plainText).orEmpty() }
        val info = data.optJSONObject("info") ?: message
        val attachments = data.optJSONArray("attachment")?.objects()?.mapIndexed { i, part ->
            MailAttachment(i, listOf("disposition_filename", "name", "filename").map { part.optString(it) }.firstOrNull { it.isNotBlank() } ?: "attachment",
                part.optString("type", "application") + "/" + part.optString("subtype", "octet-stream"), part.optInt("size"), part.getString("hid"))
        } ?: emptyList()
        return MailBody(summary(message, importantLabel), address(info, "to"), address(info, "cc"), text, html, attachments, info.optString("message-id"))
    }
    private fun plainText(html: String): String {
        val document = org.jsoup.Jsoup.parse(html)
        document.select("script,style,noscript").remove()
        document.select("br").forEach { it.replaceWith(org.jsoup.nodes.TextNode("\n")) }
        document.select("p,div,li,blockquote,tr,pre,h1,h2,h3,h4,h5,h6").forEach { it.appendChild(org.jsoup.nodes.TextNode("\n")) }
        return document.wholeText().replace("\r", "").lineSequence().joinToString("\n") { it.trim() }
            .trim().replace(Regex("\n{3,}"), "\n\n")
    }
    fun html(text: String): String = "<div>" + text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("\n", "<br>") + "</div>"
}
