package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WebMailRepositoryTest {
    private val account = MailAccount("id", "person@example.invalid", "cookie=value", "1", "key", "in", "important")
    private val profile = WebProfile(JSONObject().put("modelsPath", "/models").put("composeModelsPath", "/compose")
        .put("sendPath", "/send").put("service", "WEB").put("version", "1").put("composeService", "COMPOSE").put("importantSymbol", "important")
        .put("composeVersion", "1").put("tabs", JSONObject().put("news", "newsletter-tab").put("social", "social-tab")).put("models", JSONObject().apply {
            listOf("messages", "identity", "folders", "labels", "accounts", "change", "label", "unlabel", "initCompose", "settings", "avatars", "translationLanguages").forEach { put(it, it) }
        }).put("actions", JSONObject().put("read", "read").put("unread", "unread").put("move", "move")))
    private class Transport : MailTransport {
        override val cookies = "cookie=value"
        var uid = "1"
        var data: Any = JSONObject().put("messages", JSONArray()).put("details", JSONObject())
        var lastRequest = JSONObject()
        val requests = mutableListOf<JSONObject>()
        var fields = emptyMap<String, String>()
        var calls = 0
        var validatedUid = ""
        var status = "ok"
        var payloads = emptyMap<String, Any>()
        override fun post(path: String, json: JSONObject): JSONObject {
            lastRequest = json; requests.add(json); calls++
            return JSONObject().put("uid", uid).put("models", JSONArray().apply {
                json.getJSONArray("models").objects().forEach {
                    val name = it.getString("name")
                    put(JSONObject().put("name", name).put("status", status).put("data", payloads[name]
                        ?: if (name == "identity") JSONObject().put("uid", uid).put("ckey", "current-key") else data))
                }
            })
        }
        override fun form(path: String, fields: Map<String, String>): JSONObject {
            calls++; this.fields = fields
            return JSONObject().put("status", "ok").put("storedmid", "sent-id").put("\$sendbernar", JSONObject().put("status", "ok"))
        }
        override fun download(path: String) = byteArrayOf()
        override fun validated(uid: String) { validatedUid = uid }
    }
    @Test fun bootstrapUsesVerifiedServerIdentityAndFreshKey() {
        val transport = Transport().apply {
            payloads = mapOf(
                "identity" to JSONObject().put("uid", "1").put("ckey", "fresh-key").put("email", JSONArray().put(JSONObject().put("login", "person").put("domain", "example.invalid"))),
                "folders" to JSONObject().put("folders", JSONArray().put(JSONObject().put("fid", "in").put("symbol", "inbox"))),
                "labels" to JSONObject().put("labels", JSONArray().put(JSONObject().put("lid", "fresh-label").put("symbolicName", "important"))),
                "accounts" to JSONArray().put(JSONObject().put("uid", "1").put("default_email", "person@example.invalid"))
            )
        }
        val result = MailRepository(account.copy(webUid = "", ckey = ""), profile, transport).bootstrap()
        assertEquals("fresh-key", result.account.ckey)
        assertEquals("fresh-label", result.account.importantLabel)
        assertEquals("person@example.invalid", result.account.email)
        assertFalse(transport.lastRequest.has("_ckey"))
        assertFalse(transport.lastRequest.has("_uid"))
        assertTrue(result.account.hasWebSession)
    }
    @Test fun translationLanguageCatalogUsesMailLocaleAndValidUniqueCodes() {
        val transport = Transport().apply {
            data = JSONObject().put("translationLangs", JSONArray().put(JSONObject().put("lang", "ru").put("name", "Русский"))
                .put(JSONObject().put("lang", "en").put("name", "Английский")).put(JSONObject().put("lang", "en").put("name", "Duplicate"))
                .put(JSONObject().put("lang", "invalid&value").put("name", "Invalid")))
        }
        val languages = MailRepository(account, profile, transport).translationLanguages()
        assertEquals(listOf("en", "ru"), languages.map { it.code })
        assertEquals("ru", transport.lastRequest.getJSONArray("models").getJSONObject(0).getJSONObject("params").getString("lang"))
    }
    @Test(expected = WebMailException::class) fun missingTranslationLanguagesAreNotShownAsAWorkingCatalog() {
        MailRepository(account, profile, Transport()).translationLanguages()
    }
    @Test fun missingResponseIdentityIsNotAcceptedDuringCookieOnlyBootstrap() {
        val transport = Transport().apply { uid = "" }
        try { MailRepository(account.copy(webUid = "", ckey = ""), profile, transport).bootstrap(); fail() }
        catch (_: WebSessionRequiredException) { }
        assertEquals("", transport.validatedUid)
    }
    @Test fun bootstrapRejectsConflictingIdentityBeforeSavingCookies() {
        val transport = Transport().apply { payloads = mapOf("identity" to JSONObject().put("uid", "2")) }
        try { MailRepository(account.copy(webUid = ""), profile, transport).bootstrap(); fail() }
        catch (_: WebSessionRequiredException) { }
        assertEquals("", transport.validatedUid)
    }
    @Test fun failedModelIsNotTreatedAsSuccessfulMutation() {
        val transport = Transport().apply { status = "error" }
        try { MailRepository(account, profile, transport).flag(MailRef("in", "id"), MailFlag.READ, true); fail() }
        catch (_: WebMailException) { }
        assertEquals(1, transport.calls)
        assertEquals("", transport.validatedUid)
    }
    @Test fun readAndUnreadRefreshTheRequestKeyBeforeMutating() {
        for (read in listOf(true, false)) {
            val transport = Transport()
            MailRepository(account.copy(ckey = "expired-key"), profile, transport).flag(MailRef("in", "id"), MailFlag.READ, read)
            assertEquals(2, transport.calls)
            assertFalse(transport.requests.first().has("_ckey"))
            assertEquals("current-key", transport.lastRequest.getString("_ckey"))
            val model = transport.lastRequest.getJSONArray("models").getJSONObject(0)
            assertEquals(1, model.getJSONObject("meta").getInt("requestAttempt"))
            assertEquals(if (read) "read" else "unread", model.getJSONObject("params").getString("action"))
            assertEquals("id", model.getJSONObject("params").getJSONArray("mids").getString(0))
        }
    }
    @Test fun readMutationRequiresAValidKeyAndMatchingIdentity() {
        for (identity in listOf(JSONObject().put("uid", "2").put("ckey", "other-account"), JSONObject().put("uid", "1"))) {
            val transport = Transport().apply { payloads = mapOf("identity" to identity) }
            try { MailRepository(account, profile, transport).flag(MailRef("in", "id"), MailFlag.READ, true); fail() }
            catch (_: WebSessionRequiredException) { }
            assertEquals(1, transport.calls)
        }
    }
    @Test fun rejectedReadMutationIsNotRetriedOrReportedAsSuccess() {
        val transport = Transport().apply { payloads = mapOf("change" to JSONObject().put("error", "denied")) }
        try { MailRepository(account, profile, transport).flag(MailRef("in", "id"), MailFlag.READ, true); fail() }
        catch (_: WebMailException) { }
        assertEquals(2, transport.calls)
    }
    @Test fun foldersWithChildIdsDoNotRequireNestedObjects() {
        val transport = Transport().apply {
            data = JSONObject().put("folders", JSONArray()
                .put(JSONObject().put("fid", "in").put("symbol", "inbox").put("name", "Inbox").put("new", 2))
                .put(JSONObject().put("fid", "parent").put("name", "Parent").put("subfolder", JSONArray().put("child")))
                .put(JSONObject().put("fid", "child").put("name", "Child").put("new", 3).put("subfolder", JSONArray())))
        }
        val folders = MailRepository(account, profile, transport).folders()
        assertEquals(listOf("INBOX", "parent", "child"), folders.map { it.name })
        assertEquals(listOf("Входящие", "Parent", "Child"), folders.map { it.label })
        assertEquals(listOf(2, 0, 3), folders.map { it.unread })
        assertEquals("parent", folders.last().parent)
    }
    @Test fun nestedMutationErrorIsNotIgnored() {
        val transport = Transport().apply { data = JSONObject().put("error", "denied") }
        try { MailRepository(account, profile, transport).flag(MailRef("in", "id"), MailFlag.IMPORTANT, true); fail() }
        catch (_: WebMailException) { }
        assertEquals(2, transport.calls)
    }
    @Test fun accountMismatchFailsBeforeDisplayingDataOrSavingCookies() {
        val transport = Transport().apply { uid = "2" }
        try { MailRepository(account, profile, transport).messages("INBOX"); fail() } catch (_: WebSessionRequiredException) { }
        assertEquals("", transport.validatedUid)
    }
    @Test fun searchUsesServerFolderAndFreshSessionMetadata() {
        val transport = Transport()
        MailRepository(account, profile, transport).messages("INBOX", 30, "query", true)
        val request = transport.lastRequest
        assertEquals("key", request.getString("_ckey")); assertEquals("1", request.getString("_uid"))
        val params = request.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("in", params.getString("search_fid")); assertEquals(30, params.getInt("first"))
        assertEquals("query", params.getString("request")); assertEquals("1", transport.validatedUid)
        assertEquals("yes", params.getString("threaded"))
    }
    @Test fun categoriesAndAttachmentsUseTheirServerFilters() {
        val transport = Transport()
        val repository = MailRepository(account, profile, transport)
        repository.messages("INBOX", category = "news")
        var params = transport.lastRequest.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("newsletter-tab", params.getString("tab"))
        assertFalse(params.has("fid"))
        repository.messages("INBOX", attachments = true)
        params = transport.lastRequest.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("yes", params.getString("has_attachments"))
        assertEquals("in", params.getString("search_fid"))
    }
    @Test fun individualFolderPagesOmitThreadGroupingAndKeepTheirCursor() {
        val transport = Transport()
        MailRepository(account, profile, transport).messages("junk", offset = 30, threaded = false)
        val params = transport.lastRequest.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertFalse(params.has("threaded")); assertEquals("junk", params.getString("fid")); assertEquals(30, params.getInt("first"))
    }
    @Test fun accountHeaderUsesServerNameAndPortrait() {
        val address = "\"Account Name\" <person@example.invalid>"
        val transport = Transport().apply {
            payloads = mapOf("settings" to JSONObject().put("from_name", "Account Name"),
                "avatars" to JSONObject().put(address, JSONObject().put("url", "https://images.example.invalid/photo").put("mono", "AN").put("color", "#335577")))
        }
        val identity = MailRepository(account, profile, transport).accountProfile()
        assertEquals("Account Name", identity.from)
        assertEquals("person@example.invalid", identity.senderEmail)
        assertEquals("https://images.example.invalid/photo", identity.avatarUrl)
        val parsed = transport.lastRequest.getJSONArray("models").getJSONObject(0).getJSONObject("params").getString("parsed")
        assertEquals(address, JSONArray(parsed).getString(0))
    }
    @Test fun sendUsesFreshComposeIdAndDoesNotSaveInsteadOfSend() {
        val transport = Transport().apply { data = JSONObject().put("messageId", "fresh-message-id") }
        MailRepository(account, profile, transport).send(ComposeDraft(to = "recipient@example.invalid", body = "<private>"), "signature")
        assertEquals("fresh-message-id", transport.fields["message_id"]); assertEquals("", transport.fields["nosend"])
        assertEquals("person@example.invalid", transport.fields["from_mailbox"])
        assertTrue(transport.fields.getValue("send").contains("&lt;private&gt;")); assertEquals(4, transport.calls)
    }
    @Test fun summaryKeepsStringIdsSnippetsAndUnreadState() {
        val message = JSONObject().put("mid", "thread-id").put("last_mid", "message-id").put("fid", "in")
            .put("new", 1).put("subject", "Subject").put("firstline", "Snippet").put("count", 3)
            .put("date", JSONObject().put("timestamp", 1797709860000L)).put("lid", JSONArray().put("important"))
            .put("field", JSONArray().put(JSONObject().put("type", "from").put("email", "sender@example.invalid").put("name", "Sender")))
        val page = WebMailData.page(JSONObject().put("messages", JSONArray().put(message))
            .put("details", JSONObject().put("has-more-pages", true)), "important", 30)
        assertEquals(31, page.nextOffset); assertTrue(page.hasMore)
        val item = page.messages.single()
        assertEquals("message-id", item.ref.mid); assertEquals("Snippet", item.snippet); assertEquals(3, item.count)
        assertEquals(1797709860000L, item.date); assertTrue(item.unread && item.important)
        assertEquals("Sender", item.from)
        assertEquals("sender@example.invalid", item.senderEmail)
    }
    @Test fun bodyKeepsHtmlSeparateFromTextAndAttachmentPartIds() {
        val message = JSONObject().put("mid", "id").put("fid", "in")
        val body = JSONObject().put("body", JSONArray().put(JSONObject().put("subtype", "html").put("content", "<p>Hello</p>")))
            .put("attachment", JSONArray().put(JSONObject().put("hid", "1.2").put("filename", "file.pdf").put("type", "application").put("subtype", "pdf").put("size", 20)))
        val result = WebMailData.body(message, body, "")
        assertEquals("<p>Hello</p>", result.html); assertEquals("Hello", result.text)
        assertEquals("1.2", result.attachments.single().partId); assertEquals("application/pdf", result.attachments.single().type)
    }
    @Test fun individualReplySubjectsKeepServerPrefixesWithoutDuplicatingThemOrChangingThreadTitles() {
        fun summary(subject: String, prefix: String, thread: Boolean = false) = WebMailData.summary(JSONObject()
            .put("mid", if (thread) "t123" else "123").put("fid", "in").put("count", if (thread) 2 else 1)
            .put("subject", subject).put("subject_prefix", prefix), "")
        assertEquals("Re: Subject", summary("Subject", "Re:").subject)
        assertEquals("Re: Subject", summary("Re: Subject", "Re:").subject)
        assertEquals("Fwd: Subject", summary("Subject", "Fwd:").subject)
        assertEquals("Subject", summary("Subject", "Re:", thread = true).subject)
    }
    @Test fun htmlOnlyMailHasReadableTextForRepliesAndForwarding() {
        val html = "<p>First<br>Second</p><p>Third</p><script>hidden()</script><style>.secret{}</style>"
        val result = WebMailData.body(JSONObject().put("mid", "id").put("fid", "in"), JSONObject().put("body", JSONArray()
            .put(JSONObject().put("subtype", "html").put("content", html))), "")
        assertEquals("First\nSecond\nThird", result.text)
        assertEquals(html, result.html)
    }
    @Test fun explicitPlainPartTakesPriorityOverGeneratedHtmlText() {
        val result = WebMailData.body(JSONObject().put("mid", "id").put("fid", "in"), JSONObject().put("body", JSONArray()
            .put(JSONObject().put("subtype", "html").put("content", "<p>HTML</p>"))
            .put(JSONObject().put("subtype", "plain").put("content", "Original plain text"))), "")
        assertEquals("Original plain text", result.text)
    }
}
