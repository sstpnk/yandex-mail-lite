package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ComposeOperationsTest {
    private val account = MailAccount("a", "a@example.invalid", "synthetic=value", "1", "expired-key", "in", "important", "WEB", "1")
    private val profile = WebProfile(JSONObject().put("modelsPath", "/models").put("composeModelsPath", "/compose-models")
        .put("service", "WEB").put("version", "1").put("composeService", "COMPOSER").put("composeVersion", "2")
        .put("sendPath", "/send").put("savePath", "/save").put("uploadPath", "/upload")
        .put("pinnedSymbol", "pin").put("clearMethod", "purge")
        .put("models", JSONObject().apply { listOf("identity", "initCompose", "body", "messages", "labels", "message", "label", "unlabel", "folders", "folderClear", "signatures", "settingsUpdate", "contactSuggest").forEach { put(it, it) } }))
    private class Transport : MailTransport {
        override val cookies = "synthetic=value"
        val requests = mutableListOf<Pair<String, JSONObject>>()
        val forms = mutableListOf<Pair<String, Map<String, String>>>()
        val repeatedForms = mutableListOf<List<Pair<String, String>>>()
        val uploads = mutableListOf<Pair<String, ByteArray>>()
        var failModel = ""
        var wrongIdentity = false
        var brokenForm = false
        var deniedForm = false
        var illegalForm = false
        var missingConfirmation = false
        var omitStoredMid = false
        var uploadAccepted = true
        var messagePinned = false
        var acceptSignatureUpdate = true
        var renumberSignatures = false
        var rotatingKeys = false
        var identityCount = 0
        var failIdentityAt = Int.MAX_VALUE
        var threadRows = 1
        val uploadPaths = mutableListOf<String>()
        var signs = JSONArray().put(JSONObject().put("_idx", 4).put("text", "<div>First</div>").put("isDefault", true).put("emails", JSONArray().put("a@example.invalid")))
            .put(JSONObject().put("_idx", 8).put("text", "<div>Second</div>").put("isDefault", false).put("emails", JSONArray().put("other@example.invalid")))
        override fun post(path: String, json: JSONObject): JSONObject {
            requests.add(path to json)
            val models = JSONArray()
            for (model in json.getJSONArray("models").objects()) {
                val name = model.getString("name")
                val data = when (name) {
                    "signatures" -> JSONObject().put("signs", JSONArray(signs.toString()))
                    "contactSuggest" -> JSONObject().put("contacts", JSONArray().put(JSONObject().put("name", "Contact Name").put("email", "contact@example.invalid"))
                        .put(JSONObject().put("email", "not an address")).put(JSONObject().put("email", "bad\r\n@example.invalid")))
                    "settingsUpdate" -> {
                        if (acceptSignatureUpdate) {
                            signs = JSONObject(model.getJSONObject("params").getString("params")).getJSONArray("signs")
                            if (renumberSignatures) for (index in 0 until signs.length()) signs.getJSONObject(index).put("_idx", index)
                        }
                        JSONObject()
                    }
                    "identity" -> {
                        identityCount++
                        JSONObject().put("uid", if (wrongIdentity) "2" else "1").put("ckey",
                            if (rotatingKeys) "current-$identityCount" else if (path == "/compose-models") "compose-key" else "mail-key")
                    }
                    "initCompose" -> JSONObject().put("messageId", "new-message-id")
                    "body" -> JSONObject().put("info", JSONObject().put("message-id", "saved-message-id")
                        .put("field", JSONArray().put(JSONObject().put("type", "to").put("email", "to@example.invalid"))))
                        .put("body", JSONArray().put(JSONObject().put("subtype", "plain").put("content", "Saved text")))
                        .put("attachment", JSONArray().put(JSONObject().put("name", "saved.txt").put("hid", "1.1").put("type", "text").put("subtype", "plain").put("length", 3)))
                    "messages" -> JSONObject().put("messages", JSONArray((0 until threadRows).map { JSONObject().put("fid", "other-folder").put("mid", if (it == 0) "member" else "member-$it")
                        .put("date", JSONObject().put("timestamp", 1797709860000L)) }))
                        .put("details", JSONObject().put("has-more-pages", true))
                    "labels" -> JSONObject().put("labels", JSONArray().put(JSONObject().put("lid", "pinned-id").put("symbolicName", "pin")))
                    "message" -> JSONObject().put("subject", "Existing draft").put("lid", if (messagePinned) JSONArray().put("pinned-id") else JSONArray())
                    "folders" -> JSONObject().put("folders", JSONArray().put(JSONObject().put("fid", "in").put("symbol", "inbox"))
                        .put(JSONObject().put("fid", "trash").put("symbol", "trash")).put(JSONObject().put("fid", "spam").put("symbol", "spam")))
                    else -> JSONObject()
                }
                models.put(JSONObject().put("name", name).put("status", if (failModel == name || (name == "identity" && identityCount == failIdentityAt)) "error" else "ok").put("data", data))
            }
            return JSONObject().put("uid", "1").put("models", models)
        }
        override fun form(path: String, fields: Map<String, String>) = form(path, fields.toList())
        override fun form(path: String, repeated: List<Pair<String, String>>): JSONObject {
            repeatedForms.add(repeated)
            val fields = repeated.toMap()
            forms.add(path to fields.toMap())
            if (brokenForm) throw IOException("Synthetic lost response")
            if (deniedForm) return JSONObject().put("status", "error")
            if (illegalForm) return JSONObject().put("status", "illegal_params").put("\$sendbernar", JSONObject().put("status", "bad_request"))
            if (missingConfirmation) return JSONObject().put("status", "ok")
            val parts = JSONArray()
            val count = repeated.count { (key, value) -> key in listOf("att_ids", "parts") && value.isNotBlank() }
            repeat(count) { parts.put(JSONObject().put("name", "saved.txt").put("hid", "1.${it + 2}").put("type", "text").put("subtype", "plain").put("length", 3)) }
            return JSONObject().put("status", "ok").apply { if (!omitStoredMid) put("storedmid", "saved-mid") }.put("message_id", "saved-message-id")
                .put("attachment", parts).put("\$sendbernar", JSONObject().put("status", "ok"))
        }
        override fun upload(path: String, name: String, type: String, bytes: ByteArray): JSONObject {
            uploadPaths.add(path)
            uploads.add(path to bytes)
            return if (uploadAccepted) JSONObject().put("write_attachment", JSONObject().put("id", "uploaded-id")) else JSONObject()
        }
        override fun download(path: String) = byteArrayOf()
    }
    private fun repository(transport: Transport, bytes: ByteArray = byteArrayOf(1, 2, 3)) = MailRepository(account, profile, transport) { bytes }
    private val draft = ComposeDraft(to = "to@example.invalid", subject = "Subject", body = "Text")
    @Test fun explicitAttachmentParameterRefusalIsNotReportedAsAnUnknownSubmission() {
        val t = Transport().apply { illegalForm = true }
        assertThrows(WebMailException::class.java) { repository(t).send(draft, "") }
        assertEquals(1, t.forms.size)
    }
    @Test fun multipleAttachmentsUseRepeatedFormFieldsAndRetainEachExistingPart() {
        val t = Transport()
        val saved = repository(t).saveServerDraft(draft.copy(attachments = listOf(
            OutgoingAttachment("a", "text/plain", 3, uri = "content://synthetic/a"),
            OutgoingAttachment("b", "text/plain", 3, uri = "content://synthetic/b"),
            OutgoingAttachment("c", "text/plain", 3, partId = "1.1"),
            OutgoingAttachment("d", "text/plain", 3, partId = "1.2"))), "")
        assertEquals(4, saved.attachments.size)
        val fields = t.repeatedForms.single()
        assertEquals(listOf("uploaded-id", "uploaded-id"), fields.filter { it.first == "att_ids" }.map { it.second })
        assertEquals(listOf("1.1", "1.2"), fields.filter { it.first == "parts" }.map { it.second })
    }
    @Test fun threadCursorDoesNotSkipNeighboursIncludedBeyondTheRequestedPageWindow() {
        val t = Transport().apply { threadRows = 12 }
        val page = repository(t).thread(MailRef("in", "last", "a", "thread-id"), 10)
        assertEquals(12, page.messages.size)
        assertEquals(20, page.nextOffset)
        assertEquals(10, t.requests.single().second.getJSONArray("models").getJSONObject(0).getJSONObject("params").getInt("mcount"))
    }
    @Test fun sendRefreshesComposerKeyAndUsesTheComposerContext() {
        val t = Transport(); repository(t).send(draft, "Signature")
        assertEquals(listOf("/compose-models", "/compose-models", "/compose-models"), t.requests.map { it.first })
        assertFalse(t.requests.first().second.has("_ckey")); assertFalse(t.requests.last().second.has("_ckey"))
        assertEquals("compose-key", t.requests[1].second.getString("_ckey"))
        assertTrue(t.requests.all { it.second.getString("_service") == "COMPOSER" })
        val sent = t.forms.single(); assertEquals("/send", sent.first)
        assertEquals("compose-key", sent.second["_ckey"]); assertEquals("", sent.second["nosend"])
        assertTrue(sent.second.getValue("send").contains("Signature"))
    }
    @Test fun eachUploadAndFinalSendOrSaveUseAKeyRefreshedAfterPriorWork() {
        for (save in listOf(false, true)) for (existing in listOf(false, true)) {
            val t = Transport().apply { rotatingKeys = true }
            val current = draft.copy(messageId = if (existing) "existing-id" else "", attachments = listOf(
                OutgoingAttachment("a.txt", "text/plain", 3, "content://a"), OutgoingAttachment("b.txt", "text/plain", 3, "content://b")))
            if (save) repository(t).saveServerDraft(current, "") else repository(t).send(current, "")
            val offset = if (existing) 0 else 1
            assertEquals(2, t.uploadPaths.size)
            t.uploadPaths.forEachIndexed { index, path -> assertTrue(path.contains("_ckey=current-${offset + index + 1}")) }
            assertEquals("current-${offset + 3}", t.forms.single().second["_ckey"])
        }
    }
    @Test fun lateRefreshFailureLeavesSubmissionUnstarted() {
        val t = Transport().apply { failIdentityAt = 2 }; var marked = false
        val current = draft.copy(messageId = "existing-id", attachments = listOf(OutgoingAttachment("a.txt", "text/plain", 3, "content://a")))
        try { repository(t).send(current, "") { marked = true }; fail() } catch (_: WebMailException) { }
        assertEquals(1, t.uploads.size); assertTrue(t.forms.isEmpty()); assertFalse(marked)
    }
    @Test fun preparationFailureNeverPostsAPossibleMessageOrCallsTheSubmissionMarker() {
        for (stage in listOf("identity", "initCompose")) {
            val t = Transport().apply { failModel = stage }; var marked = false
            try { repository(t).send(draft, "") { marked = true }; fail() } catch (_: WebMailException) { }
            assertFalse(marked); assertTrue(t.forms.isEmpty())
        }
    }
    @Test fun composerIdentityCannotSwitchTheMailbox() {
        val t = Transport().apply { wrongIdentity = true }
        try { repository(t).send(draft, ""); fail() } catch (_: WebSessionRequiredException) { }
        assertTrue(t.forms.isEmpty()); assertEquals(1, t.requests.size)
    }
    @Test fun missingResponseIsUncertainAndNeverAutomaticallyRetried() {
        for (missing in listOf(false, true)) {
            val t = Transport().apply { brokenForm = !missing; missingConfirmation = missing }; var marked = false
            try { repository(t).send(draft, "") { marked = true }; fail() } catch (_: MailSubmissionUncertainException) { }
            assertTrue(marked); assertEquals(1, t.forms.size)
        }
    }
    @Test fun explicitServerRefusalIsReportedAsRejected() {
        val t = Transport().apply { deniedForm = true }
        try { repository(t).send(draft, ""); fail() } catch (_: WebMailException) { }
        assertEquals(1, t.forms.size)
    }
    @Test fun acknowledgedImmediateSendDoesNotRequireAStoredDraftId() {
        val t = Transport().apply { omitStoredMid = true }
        repository(t).send(draft, "")
        assertEquals(1, t.forms.size)
    }
    @Test fun savedDraftStillRequiresTheStoredId() {
        val t = Transport().apply { omitStoredMid = true }
        try { repository(t).saveServerDraft(draft, ""); fail() } catch (_: MailSubmissionUncertainException) { }
        assertEquals(1, t.forms.size)
    }
    @Test fun scheduledSendAndReplyReminderAreSentToTheServer() {
        val now = System.currentTimeMillis(); val t = Transport()
        val current = draft.copy(sendAt = now + 60_000, replyReminderAt = now + 3_600_000, deliveryReport = true)
        repository(t).send(current, "")
        val fields = t.forms.single().second
        assertEquals(current.sendAt.toString(), fields["send_time"])
        assertTrue(fields.getValue("remind_period").toLong() in 3590..3600)
        assertEquals("yes", fields["notify_on_send"])
        assertEquals(current, ComposeDraft.fromJson(current.toJson()))
    }
    @Test fun ordinarySendDoesNotEnableAnyTimeOrDeliveryOptions() {
        val t = Transport(); repository(t).send(draft, "")
        assertEquals("", t.forms.single().second["send_time"])
        assertEquals("", t.forms.single().second["remind_period"])
        assertEquals("no", t.forms.single().second["notify_on_send"])
    }
    @Test fun invalidScheduleIsRejectedBeforeAnyNetworkOrSubmission() {
        val now = System.currentTimeMillis()
        for (invalid in listOf(draft.copy(sendAt = now - 1), draft.copy(sendAt = now + 366L * 24 * 60 * 60 * 1000),
            draft.copy(replyReminderAt = now - 1), draft.copy(sendAt = now + 600_000, replyReminderAt = now + 60_000))) {
            val t = Transport()
            try { repository(t).send(invalid, ""); fail() } catch (_: IllegalArgumentException) { }
            assertTrue(t.requests.isEmpty()); assertTrue(t.forms.isEmpty())
        }
    }
    @Test fun editingOneServerSignatureKeepsOtherSignaturesAndEmailAssociations() {
        val t = Transport(); val result = repository(t).saveSignature(4, "Edited")
        assertEquals(2, result.size); assertTrue(result.single { it.id == 4 }.isDefault)
        assertEquals("<div>Second</div>", result.single { it.id == 8 }.html)
        assertEquals("a@example.invalid", t.signs.objects().single { it.getInt("_idx") == 4 }.getJSONArray("emails").getString(0))
        val request = t.requests.single { it.second.getJSONArray("models").getJSONObject(0).getString("name") == "settingsUpdate" }.second
        assertEquals("signs", request.getJSONArray("models").getJSONObject(0).getJSONObject("params").getString("list"))
        assertEquals("mail-key", request.getString("_ckey"))
    }
    @Test fun creatingAndRemovingServerSignaturesPreservesTheRemainingEntries() {
        val t = Transport(); val repo = repository(t)
        val created = repo.saveSignature(null, "Third")
        assertEquals(setOf(4, 8, 9), created.map { it.id }.toSet())
        val remaining = repo.saveSignature(4, null)
        assertEquals(setOf(8, 9), remaining.map { it.id }.toSet()); assertTrue(remaining.any { it.isDefault })
    }
    @Test fun missingOrUnconfirmedSignatureCannotBeReportedAsSaved() {
        val t = Transport(); val repo = repository(t)
        try { repo.saveSignature(99, "Absent"); fail() } catch (_: WebMailException) { }
        assertFalse(t.requests.any { it.second.getJSONArray("models").getJSONObject(0).getString("name") == "settingsUpdate" })
        t.acceptSignatureUpdate = false
        try { repo.saveSignature(4, "Refused"); fail() } catch (_: WebMailException) { }
    }
    @Test fun signatureReadbackAllowsServerIndexesToBeRenumbered() {
        val t = Transport().apply {
            renumberSignatures = true
            signs = JSONArray().put(JSONObject().put("_idx", 0).put("text", "First").put("isDefault", true).put("emails", JSONArray()))
                .put(JSONObject().put("_idx", 1).put("text", "Second").put("isDefault", false).put("emails", JSONArray()))
        }
        val repo = repository(t)
        assertEquals(2, repo.saveSignature(0, "Edited", "First").size)
        val remaining = repo.saveSignature(0, null, "<div>Edited</div>")
        assertEquals(0, remaining.single().id); assertEquals("Second", remaining.single().html)
    }
    @Test fun signatureEditsPreserveTheAbsenceOfADefaultAndLanguageMetadata() {
        val t = Transport().apply {
            signs = JSONArray().put(JSONObject().put("_idx", 0).put("text", "Original").put("isDefault", false)
                .put("emails", JSONArray().put("a@example.invalid")).put("lang", "en").put("userLang", "ru"))
        }
        val repo = repository(t)
        val added = repo.saveSignature(null, "Temporary"); assertTrue(added.none { it.isDefault })
        assertEquals("en", t.signs.getJSONObject(0).getString("lang")); assertEquals("ru", t.signs.getJSONObject(0).getString("userLang"))
        repo.saveSignature(added.single { it.id != 0 }.id, null)
        assertFalse(t.signs.getJSONObject(0).getBoolean("isDefault"))
        assertEquals("en", t.signs.getJSONObject(0).getString("lang")); assertEquals("ru", t.signs.getJSONObject(0).getString("userLang"))
        assertEquals("a@example.invalid", t.signs.getJSONObject(0).getJSONArray("emails").getString(0))
    }
    @Test fun staleSignatureEditorCannotOverwriteChangedServerText() {
        val t = Transport()
        try { repository(t).saveSignature(4, "Edited", "Older text"); fail() } catch (_: WebMailException) { }
        assertFalse(t.requests.any { it.second.getJSONArray("models").getJSONObject(0).getString("name") == "settingsUpdate" })
    }
    @Test fun contactLookupUsesPopularOrSearchAndRejectsInvalidAddresses() {
        val t = Transport(); val repo = repository(t)
        assertEquals(listOf("Contact Name <contact@example.invalid>"), repo.suggestContacts())
        var params = t.requests.last().second.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("true", params.getString("popular")); assertEquals("/compose-models", t.requests.last().first)
        assertEquals(1, repo.suggestContacts("Contact").size)
        params = t.requests.last().second.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("Contact", params.getString("q")); assertEquals("on", params.getString("useAbook")); assertFalse(params.has("popular"))
    }
    @Test fun contactLookupUsesAFreshComposerKeyInsteadOfTheStoredMailKey() {
        val t = Transport(); repository(t).suggestContacts("Contact")
        assertFalse(t.requests.first().second.has("_ckey"))
        val request = t.requests.last()
        assertEquals("/compose-models", request.first); assertEquals("compose-key", request.second.getString("_ckey"))
        assertEquals("COMPOSER", request.second.getString("_service"))
        assertEquals("contactSuggest", request.second.getJSONArray("models").getJSONObject(0).getString("name"))
    }
    @Test fun uploadCompletesBeforeSubmissionAndItsIdIsAttached() {
        val t = Transport(); val bytes = byteArrayOf(5, 6, 7)
        repository(t, bytes).send(draft.copy(attachments = listOf(OutgoingAttachment("file.txt", "text/plain", 3, "content://file"))), "")
        assertArrayEquals(bytes, t.uploads.single().second)
        assertTrue(t.uploads.single().first.contains("_ckey=compose-key"))
        assertEquals("uploaded-id", t.forms.single().second["att_ids"])
    }
    @Test fun rejectedUploadPreventsTheSendAndTheSubmissionMarker() {
        val t = Transport().apply { uploadAccepted = false }; var marked = false
        try { repository(t).send(draft.copy(attachments = listOf(OutgoingAttachment("file.txt", "text/plain", 3, "content://file"))), "") { marked = true }; fail() }
        catch (_: WebMailException) { }
        assertFalse(marked); assertTrue(t.forms.isEmpty())
    }
    @Test fun attachmentSizeIsCheckedFromActualBytesBeforeSubmission() {
        val t = Transport()
        try { repository(t, ByteArray(20 * 1024 * 1024 + 1)).send(draft.copy(attachments = listOf(OutgoingAttachment("file", "text/plain", 0, "content://file"))), ""); fail() }
        catch (_: IllegalArgumentException) { }
        assertTrue(t.uploads.isEmpty()); assertTrue(t.forms.isEmpty())
    }
    @Test fun serverSaveReturnsTheOverwriteIdAndReusesSavedAttachmentParts() {
        val t = Transport(); val repo = repository(t)
        val saved = repo.saveServerDraft(draft.copy(attachments = listOf(OutgoingAttachment("file.txt", "text/plain", 3, "content://file"))), "Signature")
        assertEquals("saved-mid", saved.serverMid); assertEquals("saved-message-id", saved.messageId)
        assertEquals("", saved.attachments.single().uri); assertEquals("1.2", saved.attachments.single().partId)
        assertTrue(saved.body.contains("Signature")); assertEquals("", saved.signature)
        repo.saveServerDraft(saved, saved.signature.orEmpty())
        assertEquals(1, t.uploads.size)
        assertTrue(t.forms.all { it.first == "/save" && it.second["nosend"] == "yes" && it.second["save_symbol"] == "draft" })
        assertEquals("saved-mid", t.forms.last().second["overwrite"]); assertEquals("1.2", t.forms.last().second["parts"])
        assertEquals(1, t.requests.count { it.second.getJSONArray("models").getJSONObject(0).getString("name") == "initCompose" })
    }
    @Test fun serverDraftReopensWithRecipientsBodyAndAttachmentParts() {
        val t = Transport(); val saved = repository(t).serverDraft(MailRef("drafts", "old-mid", "a"))
        assertEquals("to@example.invalid", saved.to); assertEquals("Saved text", saved.body); assertEquals("Existing draft", saved.subject)
        assertEquals("old-mid", saved.serverMid); assertEquals("1.1", saved.attachments.single().partId)
        assertEquals("compose-key", t.requests.last().second.getString("_ckey"))
        val models = t.requests.last().second.getJSONArray("models").objects().associate { it.getString("name") to it.getJSONObject("params") }
        assertEquals("old-mid", models.getValue("message").getString("ids")); assertFalse(models.getValue("message").has("mid"))
        assertEquals("true", models.getValue("body").getString("draft"))
    }
    @Test fun changingOnlyRecipientsKeepsTheOriginalDraftHtml() {
        val t = Transport(); val original = "<p><b>Text</b></p>"
        val source = draft.copy(originalHtml = original, originalText = draft.body)
        val saved = repository(t).saveServerDraft(source.copy(to = "other@example.invalid"), "")
        assertEquals(original, t.forms.single().second["send"])
        assertEquals(original, saved.originalHtml); assertEquals(saved.body, saved.originalText)
        assertEquals(saved, ComposeDraft.fromJson(saved.toJson()))
    }
    @Test fun editedDraftTextIsEscapedAndUsesTheCurrentText() {
        val t = Transport()
        repository(t).send(draft.copy(body = "<new>", originalHtml = "<p>Text</p>", originalText = "Text"), "")
        assertTrue(t.forms.single().second.getValue("send").contains("&lt;new&gt;"))
    }
    @Test fun draftSerializationKeepsServerIdentityAndFileGrants() {
        val source = draft.copy(serverMid = "old-mid", messageId = "message-id", attachments = listOf(OutgoingAttachment("a", "text/plain", 2, "content://a")))
        assertEquals(source, ComposeDraft.fromJson(source.toJson()))
        assertEquals(ComposeDraft(), ComposeDraft.fromJson(JSONObject()))
    }
    @Test fun threadPagesKeepTheCursorAndEachMessagesRealFolderAndAccount() {
        val t = Transport(); val page = repository(t).thread(MailRef("in", "last", "a", "thread-id"), 30)
        val params = t.requests.single().second.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals(30, params.getInt("first")); assertEquals("thread-id", params.getString("tid")); assertFalse(params.has("threaded"))
        assertEquals(31, page.nextOffset); assertTrue(page.hasMore)
        assertEquals(MailRef("other-folder", "member", "a"), page.messages.single().ref)
    }
    @Test fun pinAndUnpinUseTheServerLabelAndThreadIds() {
        for (pin in listOf(true, false)) {
            val t = Transport(); repository(t).pin(listOf(MailRef("in", "last", "a", "thread-id")), pin)
            val request = t.requests.last().second.getJSONArray("models").getJSONObject(0)
            assertEquals(if (pin) "label" else "unlabel", request.getString("name"))
            val params = request.getJSONObject("params")
            assertEquals(0, params.getJSONArray("ids").length()); assertEquals("thread-id", params.getJSONArray("tids").getString(0))
            assertEquals("pinned-id", params.getJSONArray("lid").getString(0))
        }
        val t = Transport().apply { messagePinned = true }; assertTrue(repository(t).pinned(MailRef("in", "message", "a")))
    }
    @Test fun onlyTrashAndSpamCanBePurged() {
        for (folder in listOf("trash", "spam")) {
            val t = Transport(); repository(t).clearFolder(folder)
            val request = t.requests.last().second.getJSONArray("models").getJSONObject(0)
            assertEquals("folderClear", request.getString("name")); assertEquals("purge", request.getJSONObject("params").getString("method"))
            assertEquals("mail-key", t.requests.last().second.getString("_ckey"))
        }
        val t = Transport()
        try { repository(t).clearFolder("INBOX"); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(1, t.requests.size)
    }
    @Test fun foreignAccountCannotReadDraftsThreadsOrChangePinState() {
        val foreign = MailRef("in", "message", "other", "thread-id")
        val t = Transport(); val repo = repository(t)
        for (work in listOf<() -> Unit>({ repo.serverDraft(foreign) }, { repo.thread(foreign) }, { repo.pin(listOf(foreign), true) })) {
            try { work(); fail() } catch (_: IllegalArgumentException) { }
        }
        assertTrue(t.requests.isEmpty())
    }
}
