package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MailOperationsTest {
    private val account = MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in", "important", "WEB", "1")
    private val profile = WebProfile(JSONObject().put("modelsPath", "/models").put("service", "WEB").put("version", "1")
        .put("subscriptionClientName", "TEST").put("subscriptionClientVersion", "1").put("subscriptionsPath", "/subscriptions").put("subscriptionsUpdatePath", "/update")
        .put("actions", JSONObject().put("read", "read").put("move", "move").put("spam", "spam").put("hideSubscription", "hide").put("activateSubscription", "activate"))
        .put("models", JSONObject().apply { listOf("identity", "settings", "labels", "label", "unlabel", "folders", "archiveCreate", "change").forEach { put(it, it) } }))
    private class Transport : MailTransport {
        override val cookies = "synthetic=value"
        val requests = mutableListOf<Pair<String, JSONObject>>()
        var hidden = false
        var acceptUpdate = true
        var wrongUid = false
        var missingKey = false
        var error = false
        override fun post(path: String, json: JSONObject): JSONObject {
            requests.add(path to json)
            if (path.startsWith("/update")) {
                if (error || json.optString("_ckey") != "fresh-key") return JSONObject().put("error", "denied")
                if (acceptUpdate) hidden = json.getJSONArray("subscriptions").getJSONObject(0).getString("action") == "hide"
                return JSONObject().put("result", JSONObject())
            }
            if (path.startsWith("/subscriptions")) {
                val item = JSONObject().put("email", "letters@example.invalid").put("displayName", "Project")
                    .put("monogram", JSONObject().put("letters", "P").put("color", "#123456"))
                return JSONObject().put("result", JSONObject().put("active", if (hidden) JSONArray() else JSONArray().put(item))
                    .put("hidden", if (hidden) JSONArray().put(item) else JSONArray()))
            }
            val name = json.getJSONArray("models").getJSONObject(0).getString("name")
            val data = when (name) {
                "identity" -> JSONObject().put("uid", if (wrongUid) "2" else "1").apply { if (!missingKey) put("ckey", "fresh-key") }
                "settings" -> JSONObject().put("isOptinSubsEnabled", true)
                "folders" -> JSONObject().put("folders", JSONArray().put(JSONObject().put("fid", "in").put("symbol", "inbox")))
                "archiveCreate" -> JSONObject().put("fid", "archive-id")
                else -> JSONObject().put("result", "ok")
            }
            return JSONObject().put("uid", if (wrongUid) "2" else "1").put("models", JSONArray().put(JSONObject().put("name", name).put("status", "ok").put("data", data)))
        }
        override fun form(path: String, fields: Map<String, String>) = JSONObject()
        override fun download(path: String) = byteArrayOf()
    }
    private val refs = listOf(MailRef("in", "one", "a"), MailRef("in", "two", "a"))
    @Test fun bulkReadSendsOneRequestAndRejectsCrossAccountIds() {
        val transport = Transport(); val repository = MailRepository(account, profile, transport)
        repository.flag(refs, MailFlag.READ, true)
        assertEquals(2, transport.requests.size)
        val params = transport.requests.last().second.getJSONArray("models").getJSONObject(0).getJSONObject("params")
        assertEquals(listOf("one", "two"), params.getJSONArray("mids").let { (0 until it.length()).map(it::getString) })
        try { repository.flag(listOf(MailRef("in", "wrong", "b")), MailFlag.READ, true); fail("Cross-account request") } catch (_: IllegalArgumentException) { }
        assertEquals(2, transport.requests.size)
    }
    @Test fun archiveCreatesMissingFolderBeforeMovingMessages() {
        val transport = Transport(); MailRepository(account, profile, transport).moveTo(refs, "archive")
        assertEquals(listOf("folders", "identity", "archiveCreate", "identity", "change"), transport.requests.map { it.second.getJSONArray("models").getJSONObject(0).getString("name") })
        assertEquals("archive-id", transport.requests.last().second.getJSONArray("models").getJSONObject(0).getJSONObject("params").getString("movefile"))
    }
    @Test fun foreignAccountCannotCreateArchiveAsASideEffect() {
        val transport = Transport()
        try { MailRepository(account, profile, transport).moveTo(listOf(MailRef("in", "wrong", "b")), "archive"); fail("Cross-account request") }
        catch (_: IllegalArgumentException) { }
        assertTrue(transport.requests.isEmpty())
    }
    @Test fun subscriptionChangePreservesOptinAndVerifiesReadback() {
        val transport = Transport(); val repository = MailRepository(account, profile, transport)
        val catalog = repository.subscriptions(); assertTrue(catalog.optinEnabled)
        val refreshed = repository.setSubscription(catalog.items.single(), true, false, catalog.optinEnabled)
        assertTrue(refreshed.items.single().hidden)
        val request = transport.requests.single { it.first.startsWith("/update") }
        assertTrue(request.first.contains("uid=1")); assertTrue(request.second.getBoolean("optinEnabled"))
        assertFalse(request.second.getJSONArray("subscriptions").getJSONObject(0).getBoolean("moveExisting"))
        assertEquals("fresh-key", request.second.getString("_ckey"))
    }
    @Test fun subscriptionUpdateStopsBeforePostingWhenIdentityOrFreshKeyIsMissing() {
        for (wrong in listOf(false, true)) {
            val t = Transport(); val repository = MailRepository(account, profile, t)
            val catalog = repository.subscriptions()
            if (wrong) t.wrongUid = true else t.missingKey = true
            try { repository.setSubscription(catalog.items.single(), true, false, true); fail() }
            catch (_: WebSessionRequiredException) { }
            assertFalse(t.requests.any { it.first.startsWith("/update") })
        }
    }
    @Test(expected = WebMailException::class) fun unconfirmedSubscriptionUpdateIsNotSuccess() {
        val transport = Transport().apply { acceptUpdate = false }; val repository = MailRepository(account, profile, transport)
        repository.setSubscription(repository.subscriptions().items.single(), true, false, true)
    }
    @Test(expected = WebSessionRequiredException::class) fun subscriptionResponsesRequireSelectedIdentity() {
        MailRepository(account, profile, Transport().apply { wrongUid = true }).subscriptions()
    }
    @Test(expected = WebMailException::class) fun subscriptionServerErrorIsNotAccepted() {
        val transport = Transport().apply { error = true }; val repository = MailRepository(account, profile, transport)
        repository.setSubscription(repository.subscriptions().items.single(), true, false, true)
    }
}
