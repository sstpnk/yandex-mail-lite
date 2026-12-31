package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MessageMutationTest {
    private val account = MailAccount("a", "a@example.invalid", "synthetic=value", "1", "expired-key", "in", "important")
    private val profile = WebProfile(JSONObject().put("modelsPath", "/models").put("service", "WEB").put("version", "1")
        .put("pinnedSymbol", "pin").put("actions", JSONObject().apply {
            listOf("read", "unread", "move", "delete", "spam").forEach { put(it, it) }
        }).put("models", JSONObject().apply {
            listOf("identity", "folders", "change", "labels", "label", "unlabel", "archiveCreate").forEach { put(it, it) }
        }))
    private class Transport : MailTransport {
        override val cookies = "synthetic=value"
        val requests = mutableListOf<JSONObject>()
        var refreshes = 0
        var identityUid = "1"
        var missingKey = false
        var denyChange = false
        var archiveExists = true
        override fun post(path: String, json: JSONObject): JSONObject {
            requests.add(JSONObject(json.toString()))
            val rows = JSONArray()
            for (model in json.getJSONArray("models").objects()) {
                val name = model.getString("name")
                val mutation = name in listOf("change", "label", "unlabel", "archiveCreate")
                val params = model.getJSONObject("params")
                val correctDelete = name != "change" || params.optString("movefile") != "trash" || params.optString("action") == "delete"
                val accepted = !mutation || (json.optString("_ckey") == "fresh-$refreshes" && refreshes > 0 && correctDelete && !(name == "change" && denyChange))
                val data = when (name) {
                    "identity" -> JSONObject().put("uid", identityUid).apply {
                        refreshes++; if (!missingKey) put("ckey", "fresh-$refreshes")
                    }
                    "folders" -> JSONObject().put("folders", JSONArray()
                        .put(JSONObject().put("fid", "in").put("symbol", "inbox"))
                        .put(JSONObject().put("fid", "trash").put("symbol", "trash"))
                        .put(JSONObject().put("fid", "junk").put("symbol", "spam"))
                        .apply { if (archiveExists) put(JSONObject().put("fid", "archive").put("symbol", "archive")) })
                    "labels" -> JSONObject().put("labels", JSONArray().put(JSONObject().put("lid", "pinned").put("symbolicName", "pin")))
                    "archiveCreate" -> JSONObject().put("fid", "new-archive")
                    else -> JSONObject()
                }
                rows.put(JSONObject().put("name", name).put("status", if (accepted) "ok" else "error").put("data", data))
            }
            return JSONObject().put("uid", "1").put("models", rows)
        }
        override fun form(path: String, fields: Map<String, String>) = error("Unexpected form request")
        override fun download(path: String) = error("Unexpected download")
        fun named(name: String) = requests.filter { it.getJSONArray("models").getJSONObject(0).getString("name") == name }
    }
    @Test fun deleteObtainsFreshKeyBeforeMovingToTrash() {
        val transport = Transport()
        MailRepository(account, profile, transport).moveTo(listOf(MailRef("in", "message", "a")), "trash")
        val change = transport.named("change").single()
        val params = change.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals("fresh-1", change.getString("_ckey")); assertEquals("1", change.getString("_uid"))
        assertEquals("delete", params.getString("action")); assertEquals("trash", params.getString("movefile"))
        assertEquals(listOf("message"), params.getJSONArray("mids").let { (0 until it.length()).map(it::getString) })
        assertFalse(transport.named("identity").single().has("_ckey"))
    }
    private val refs = listOf(MailRef("in", "single", "a"), MailRef("in", "last", "a", "thread"))
    private fun operations(): List<Pair<String, (MailRepository, List<MailRef>) -> Unit>> = listOf(
        "change" to { r, m -> r.move(m, "custom") }, "change" to { r, m -> r.spam(m) },
        "label" to { r, m -> r.applyLabel(m, "tag") }, "unlabel" to { r, m -> r.applyLabel(m, "tag", false) },
        "label" to { r, m -> r.flag(m, MailFlag.IMPORTANT, true) }, "unlabel" to { r, m -> r.flag(m, MailFlag.IMPORTANT, false) },
        "label" to { r, m -> r.pin(m, true) }, "unlabel" to { r, m -> r.pin(m, false) })
    @Test fun allMessageMutationsUseCurrentKeysAndKeepSingleAndThreadIdsSeparate() {
        for ((name, operation) in operations()) {
            val t = Transport(); operation(MailRepository(account, profile, t), refs)
            val request = t.named(name).single(); assertEquals("fresh-${t.refreshes}", request.getString("_ckey"))
            val params = request.getJSONArray("models").getJSONObject(0).getJSONObject("params")
            assertEquals(if (name == "change") "tthread" else "thread", params.getJSONArray("tids").getString(0))
            assertEquals("single", params.getJSONArray(if (name == "change") "mids" else "ids").getString(0))
            assertEquals(1, params.getJSONArray(if (name == "change") "mids" else "ids").length())
            if (params.optString("action") == "spam") {
                assertEquals("junk", params.getString("movefile")); assertEquals("spam", params.getString("originalAction"))
            }
        }
    }
    @Test fun archiveCreationAndMoveEachObtainTheirOwnCurrentKey() {
        val t = Transport().apply { archiveExists = false }; MailRepository(account, profile, t).moveTo(refs, "archive")
        assertEquals("fresh-1", t.named("archiveCreate").single().getString("_ckey"))
        assertEquals("fresh-2", t.named("change").single().getString("_ckey"))
        assertEquals("new-archive", t.named("change").single().getJSONArray("models").getJSONObject(0).getJSONObject("params").getString("movefile"))
    }
    @Test fun readUnreadArchiveSpamAndBulkDeleteUsePrefixedThreadIds() {
        val threads = listOf(MailRef("in", "last-a", "a", "123456"), MailRef("in", "last-b", "a", "987654"))
        val operations: List<(MailRepository) -> Unit> = listOf(
            { it.flag(threads, MailFlag.READ, true) }, { it.flag(threads, MailFlag.READ, false) },
            { it.moveTo(threads, "archive") }, { it.spam(threads) }, { it.moveTo(threads, "trash") })
        for (operation in operations) {
            val transport = Transport(); operation(MailRepository(account, profile, transport))
            val params = transport.named("change").single().getJSONArray("models").getJSONObject(0).getJSONObject("params")
            assertEquals(listOf("t123456", "t987654"), params.getJSONArray("tids").let { values -> (0 until values.length()).map(values::getString) })
            assertEquals(0, params.getJSONArray("mids").length())
        }
    }
    @Test fun pinAndUnpinKeepBareThreadIdsForTheLabelEndpoint() {
        for (value in listOf(true, false)) {
            val transport = Transport()
            MailRepository(account, profile, transport).pin(listOf(MailRef("in", "last", "a", "123456")), value)
            val params = transport.named(if (value) "label" else "unlabel").single().getJSONArray("models").getJSONObject(0).getJSONObject("params")
            assertEquals("123456", params.getJSONArray("tids").getString(0))
            assertEquals(0, params.getJSONArray("ids").length())
        }
    }
    @Test fun badIdentityOrMissingKeyPreventsEveryMutation() {
        for (badUid in listOf(false, true)) for ((_, operation) in operations()) {
            val t = Transport().apply { if (badUid) identityUid = "2" else missingKey = true }
            try { operation(MailRepository(account, profile, t), refs); fail() } catch (_: WebSessionRequiredException) { }
            assertTrue(t.requests.none { it.getJSONArray("models").getJSONObject(0).getString("name") in listOf("change", "label", "unlabel", "archiveCreate") })
        }
    }
    @Test fun foreignAccountFailsBeforeAnyNetworkRequest() {
        for ((_, operation) in operations()) {
            val t = Transport()
            try { operation(MailRepository(account, profile, t), listOf(MailRef("in", "foreign", "b"))); fail() }
            catch (_: IllegalArgumentException) { }
            assertTrue(t.requests.isEmpty())
        }
    }
    @Test fun rejectedDeleteIsNotRetried() {
        val t = Transport().apply { denyChange = true }
        try { MailRepository(account, profile, t).moveTo(refs, "trash"); fail() }
        catch (error: WebMailException) { assertFalse(error.message.orEmpty().contains("Повторите вход")) }
        assertEquals(1, t.named("change").size)
    }
    @Test fun messageAlreadyInTrashIsNotPermanentlyDeletedWithoutConfirmation() {
        val t = Transport()
        try { MailRepository(account, profile, t).moveTo(listOf(MailRef("trash", "message", "a")), "trash"); fail() }
        catch (_: IllegalArgumentException) { }
        assertTrue(t.named("change").isEmpty()); assertEquals(0, t.refreshes)
    }
}
