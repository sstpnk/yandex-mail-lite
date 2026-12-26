package tech.stpnk.yamail

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class WebBootstrap(val account: MailAccount, val accounts: List<Pair<String, String>>)

class MailRepository(private val account: MailAccount, private val profile: WebProfile, private val transport: MailTransport) {
    private val connectionId = UUID.randomUUID().toString()

    private fun models(requests: List<Pair<String, JSONObject>>, compose: Boolean = false): Map<String, Any> {
        val request = JSONObject().put("models", JSONArray().apply {
            requests.forEach { (operation, params) -> put(JSONObject().put("name", profile.model(operation)).put("params", params)) }
        }).put("_service", if (compose) profile.value("composeService") else account.service.ifBlank { profile.value("service") })
            .put("_version", if (compose) profile.value("composeVersion") else account.version.ifBlank { profile.value("version") })
            .put("_connection_id", connectionId).put("_reqid", UUID.randomUUID().toString())
        if (account.webUid.isNotBlank()) request.put("_uid", account.webUid)
        if (account.ckey.isNotBlank()) request.put("_ckey", account.ckey)
        val response = transport.post(profile.value(if (compose) "composeModelsPath" else "modelsPath"), request)
        val uid = response.optString("uid")
        if (!uid.matches(Regex("[0-9]{1,30}")) || (account.webUid.isNotBlank() && uid != account.webUid)) throw WebSessionRequiredException()
        val rows = response.optJSONArray("models") ?: throw WebMailException("Не удалось прочитать ответ веб-почты")
        val result = mutableMapOf<String, Any>()
        for ((operation, _) in requests) {
            val row = (0 until rows.length()).map { rows.getJSONObject(it) }.find { it.optString("name") == profile.model(operation) }
                ?: throw WebMailException("Веб-почта не вернула запрошенные данные")
            if (row.optString("status") != "ok") throw WebMailException("Веб-почта отклонила запрос. Обновите сессию входа.")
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
                 category: String = "", attachments: Boolean = false): MailPage {
        val params = JSONObject().put("first", offset).put("mcount", 30)
        params.put("threaded", "yes")
        if (category.isNotBlank()) params.put("tab", profile.category(category))
        else params.put(if (query.isNotBlank() || unread || attachments) "search_fid" else "fid", fid(folder))
        if (query.isNotBlank() || unread) params.put("request", query)
        if (attachments) params.put("has_attachments", "yes")
        if (unread) params.put("search_unread", "yes")
        if (important) {
            if (account.importantLabel.isBlank()) throw WebMailException("Метка важных писем недоступна")
            params.put("lid", account.importantLabel)
        }
        return WebMailData.page(model("messages", params) as JSONObject, account.importantLabel, offset)
    }

    fun body(ref: MailRef): MailBody {
        val params = JSONObject().put("mid", ref.mid)
        val result = models(listOf("message" to params, "body" to params))
        return WebMailData.body(result.getValue("message") as JSONObject, result.getValue("body") as JSONObject, account.importantLabel)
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
        if (flag == MailFlag.READ) model("change", ids(refs).put("action", profile.action(if (value) "read" else "unread")))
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
        return JSONObject().put(if (labels) "ids" else "mids", JSONArray(refs.map { it.mid }.distinct())).put("tids", JSONArray())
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
        move(refs, target)
    }
    fun spam(refs: List<MailRef>) { model("change", ids(refs).put("action", profile.action("spam"))) }
    fun labels(): List<MailLabel> = (model("labels") as JSONObject).getJSONArray("labels").objects()
        .filter { it.optString("symbolicName").isBlank() }.map { MailLabel(it.getString("lid"), it.getString("name")) }
    fun applyLabel(refs: List<MailRef>, label: String, value: Boolean = true) {
        model(if (value) "label" else "unlabel", ids(refs, true).put("lid", JSONArray().put(label)))
    }

    private fun subscriptionRequest(operation: String, body: JSONObject): JSONObject {
        model("identity") // Validate the selected mailbox before a response without a UID is accepted.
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
        subscriptionRequest("subscriptionsUpdatePath", JSONObject().put("optinEnabled", optinEnabled).put("_ckey", account.ckey)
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

    fun newMail(previous: NewMailState?): Pair<NewMailState, List<MailSummary>> {
        val messages = messages("INBOX").messages
        return MailRules.nextState(account.webUid, messages, previous) to MailRules.newMessages(previous, account.webUid, messages)
    }

    fun send(draft: ComposeDraft, signature: String) {
        val initialized = model("initCompose", compose = true) as JSONObject
        val fields = linkedMapOf("to" to draft.to, "cc" to draft.cc, "bcc" to draft.bcc, "subj" to draft.subject,
            "from_mailbox" to account.email, "from_name" to "", "message_id" to initialized.getString("messageId"),
            "send" to WebMailData.html(draft.body + if (signature.isBlank()) "" else "\n\n$signature"), "ttype" to "html",
            "nosend" to "", "save_symbol" to "draft", "overwrite" to "", "store_fid" to "", "parts_json" to "",
            "inreplyto" to draft.replyId, "references" to draft.replyId, "send_type" to "native",
            "_uid" to account.webUid, "_mailboxUid" to "", "mailboxUid" to "",
            "_ckey" to account.ckey, "_connection_id" to connectionId, "current_time" to "")
        val response = transport.form(profile.value("sendPath"), fields)
        val deliveryStatus = response.optJSONObject("\$sendbernar")?.optString("status")
        if (response.optString("status") != "ok" || (deliveryStatus != null && deliveryStatus != "ok") || response.optString("storedmid").isBlank())
            throw WebMailException("Сервер не подтвердил отправку. Проверьте Отправленные перед повтором.")
    }

    companion object {
        fun create(context: Context, account: MailAccount) = MailRepository(account, WebProfile.load(context), BrowserMailTransport(account, MailStorage(context)))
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
        return MailSummary(MailRef(data.getString("fid"), data.optString("last_mid").ifBlank { data.getString("mid") }),
            name, data.optString("subject").ifBlank { "Без темы" },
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
        val info = data.optJSONObject("info") ?: message
        val attachments = data.optJSONArray("attachment")?.objects()?.mapIndexed { i, part ->
            MailAttachment(i, listOf("disposition_filename", "name", "filename").map { part.optString(it) }.firstOrNull { it.isNotBlank() } ?: "attachment",
                part.optString("type", "application") + "/" + part.optString("subtype", "octet-stream"), part.optInt("size"), part.getString("hid"))
        } ?: emptyList()
        return MailBody(summary(message, importantLabel), address(info, "to"), address(info, "cc"), text, html, attachments, info.optString("message-id"))
    }
    fun html(text: String): String = "<div>" + text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("\n", "<br>") + "</div>"
}
