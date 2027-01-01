package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException

class MailPaginationTest {
    private val account = MailAccount("a", "qa@example.invalid", "synthetic=value", "1", "key", "in")
    private val profile = WebProfile(JSONObject().put("modelsPath", "/models").put("service", "WEB").put("version", "1")
        .put("models", JSONObject().put("messages", "messages")))
    private fun row(id: String, date: Long) = JSONObject().put("mid", id).put("fid", "in").put("subject", "Synthetic")
        .put("date", JSONObject().put("timestamp", date)).put("new", 0)
    private class Transport(val load: (Int) -> Pair<List<JSONObject>, Boolean>) : MailTransport {
        override val cookies = "synthetic=value"
        val offsets = mutableListOf<Int>()
        override fun post(path: String, json: JSONObject): JSONObject {
            val params = json.getJSONArray("models").getJSONObject(0).getJSONObject("params")
            assertFalse("Notification scans must use individual messages", params.has("threaded"))
            assertEquals("in", params.getString("fid"))
            val offset = params.getInt("first"); offsets.add(offset)
            val (items, more) = load(offset)
            return JSONObject().put("uid", "1").put("models", JSONArray().put(JSONObject().put("name", "messages")
                .put("status", "ok").put("data", JSONObject().put("messages", JSONArray(items))
                    .put("details", JSONObject().put("has-more-pages", more)))))
        }
        override fun form(path: String, fields: Map<String, String>) = error("No writes expected")
        override fun download(path: String) = error("No download expected")
    }
    private fun transport(rows: List<JSONObject>) = Transport { offset -> rows.drop(offset).take(30) to (offset + 30 < rows.size) }
    private fun repository(t: Transport) = MailRepository(account, profile, t)
    private val previous = NewMailState("1", listOf("old"), 100)

    @Test fun burstLargerThanThreePagesIsFullyCollectedBeforeCheckpointAdvances() {
        val rows = (0 until 95).map { row("new-$it", 1000L - it) } + row("old", 100) + row("older", 99)
        val t = transport(rows); val (next, incoming) = repository(t).newMail(previous)
        assertEquals(listOf(0, 30, 60, 90), t.offsets)
        assertEquals((0 until 95).map { "new-$it" }, incoming.map { it.ref.mid })
        assertEquals(1000L, next.newestDate)
        assertTrue(repository(transport(rows)).newMail(next).second.isEmpty())
    }
    @Test fun equalTimestampBoundaryLargerThanHistoryLimitNeverReplaysOrDropsMessages() {
        val rows = (0 until 650).map { row("new-$it", 100) } + row("old", 100) + row("older", 99)
        val t = transport(rows); val (next, incoming) = repository(t).newMail(previous)
        assertEquals(650, incoming.size); assertEquals(22, t.offsets.size)
        assertEquals(500, next.knownIds.size); assertEquals(651, next.boundaryIds.size)
        assertTrue(repository(transport(rows)).newMail(next).second.isEmpty())
    }
    @Test fun firstConnectionBaselinesWithoutReadingTheEntireHistoricalMailbox() {
        val t = transport((0 until 1000).map { row("old-$it", 2000L - it) })
        val (next, incoming) = repository(t).newMail(null)
        assertEquals(listOf(0), t.offsets); assertTrue(incoming.isEmpty()); assertEquals(listOf("old-0"), next.boundaryIds)
    }
    @Test fun initialBaselineIncludesAllMessagesTiedAtItsNewestTimestamp() {
        val rows = (0 until 65).map { row("old-$it", 100) } + row("older", 99)
        val t = transport(rows); val (next, incoming) = repository(t).newMail(null)
        assertTrue(incoming.isEmpty()); assertEquals(listOf(0, 30, 60), t.offsets); assertEquals(65, next.boundaryIds.size)
        assertTrue(repository(transport(rows)).newMail(next).second.isEmpty())
    }
    @Test fun overlappingPagesAreDeduplicatedWithoutDroppingLaterArrivals() {
        val t = Transport { offset ->
            if (offset == 0) (0 until 30).map { row("n$it", 200) } to true
            else ((25 until 50).map { row("n$it", 200) } + row("old", 100) + row("older", 99)) to true
        }
        val (_, incoming) = repository(t).newMail(previous)
        assertEquals(50, incoming.size); assertEquals(50, incoming.map { it.ref.mid }.distinct().size); assertEquals(listOf(0, 30), t.offsets)
    }
    @Test fun brokenOrEmptyContinuationFailsInsteadOfSilentlyAdvancing() {
        for (empty in listOf(false, true)) {
            val first = (0 until 30).map { row("new-$it", 200) }
            val t = Transport { offset -> (if (offset == 0 || !empty) first else emptyList()) to true }
            assertThrows(WebMailException::class.java) { repository(t).newMail(previous) }
            assertEquals(listOf(0, 30), t.offsets)
        }
    }
    @Test fun cancelledScanStopsBeforeFetchingAnotherPage() {
        val t = transport((0 until 90).map { row("new-$it", 200) }); var checks = 0
        assertThrows(InterruptedIOException::class.java) { repository(t).newMail(previous) { ++checks < 3 } }
        assertEquals(listOf(0), t.offsets)
    }
    @Test fun laterPageFailureNeitherPublishesPartialResultsNorSavesCheckpoint() {
        val t = Transport { offset -> if (offset == 0) (0 until 30).map { row("new-$it", 200) } to true else throw IOException("Synthetic page failure") }
        var saved = false; var published = false
        val access = object : MailSyncAccess {
            override fun enabled() = true
            override fun accounts() = listOf(account)
            override fun state(account: MailAccount) = previous
            override fun load(account: MailAccount, previous: NewMailState?) = repository(t).newMail(previous)
            override fun publish(account: MailAccount, message: MailSummary): Boolean { published = true; return true }
            override fun save(account: MailAccount, state: NewMailState) { saved = true }
        }
        val result = MailSyncRunner(access).run()
        assertTrue(result.retry); assertFalse(published); assertFalse(saved); assertEquals(100L, previous.newestDate)
    }
    @Test fun switchingMailboxDiscardsTheOtherMailboxesTimestampAndIds() {
        val t = transport(listOf(row("first", 200), row("older", 100)))
        val (next, incoming) = repository(t).newMail(NewMailState("other", listOf("foreign"), 9999))
        assertTrue(incoming.isEmpty()); assertEquals(200L, next.newestDate); assertFalse("foreign" in next.knownIds)
    }
    @Test fun persistedBoundarySurvivesRestart() {
        val state = NewMailState("1", listOf("recent"), 100, (0 until 650).map { "tie-$it" })
        assertEquals(state, NewMailState.fromJson(state.toJson()))
        assertNull(NewMailState.fromJson(JSONObject().put("timeVersion", 1)))
    }
    @Test fun upgradeKeepsQueuedArrivalsWithoutReplayingOldThreadCopies() {
        val legacy = NewMailState.fromJson(JSONObject().put("timeVersion", 2).put("accountUid", "1")
            .put("knownIds", JSONArray().put("sent-copy")).put("newestDate", 100))!!
        assertTrue(legacy.legacyGrouped)
        val t = transport((0 until 65).map { row("new-$it", 200) } + row("inbox-copy", 100) + row("older", 99))
        val (next, incoming) = repository(t).newMail(legacy)
        assertEquals(65, incoming.size); assertFalse(next.legacyGrouped)
        assertEquals(65, next.boundaryIds.size); assertEquals(200L, next.newestDate)
        assertEquals(next, NewMailState.fromJson(next.toJson()))
    }
    @Test fun boundaryIdsAreReleasedWhenTheWatermarkMovesForward() {
        val before = NewMailState("1", listOf("old"), 100, (0 until 650).map { "tie-$it" })
        val next = MailRules.nextState("1", listOf(MailSummary(MailRef("in", "new"), "", "", 200, false, false, false)), before)
        assertEquals(listOf("new"), next.boundaryIds)
    }
}
