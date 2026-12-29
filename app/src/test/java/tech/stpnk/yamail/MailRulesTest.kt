package tech.stpnk.yamail
import org.junit.Assert.*
import org.junit.Test
class MailRulesTest {
    private fun message(id: String, date: Long = 100, unread: Boolean = true) = MailSummary(MailRef("in", id), "Sender", "Subject", date, unread, false, false)
    @Test fun firstSyncDoesNotNotifyOldMail() { assertTrue(MailRules.newMessages(null, "1", listOf(message("old"))).isEmpty()) }
    @Test fun changedAccountDoesNotNotifyOldMail() { assertTrue(MailRules.newMessages(NewMailState("1", emptyList(), 0), "2", listOf(message("old"))).isEmpty()) }
    @Test fun reorderingAndDuplicatesDoNotReplayNotifications() {
        val result = MailRules.newMessages(NewMailState("1", listOf("a"), 100), "1", listOf(message("b"), message("a"), message("b"), message("read", unread = false), message("older", 99)))
        assertEquals(listOf("b", "read"), result.map { it.ref.mid })
    }
    @Test fun serverReadFlagDoesNotSuppressNewIncomingMail() {
        val previous = NewMailState("1", listOf("old"), 100)
        val received = listOf(message("new", 200, unread = false), message("old"))
        assertEquals(listOf("new"), MailRules.newMessages(previous, "1", received).map { it.ref.mid })
        val next = MailRules.nextState("1", received, previous)
        assertTrue(MailRules.newMessages(next, "1", received).isEmpty())
    }
    @Test fun emptyMailboxPreservesWatermark() {
        val before = NewMailState("1", listOf("old"), 100)
        assertEquals(before, MailRules.nextState("1", emptyList(), before))
    }
    @Test fun historyIsBoundedAndDatesNeverRegress() {
        val state = MailRules.nextState("1", (0..600).map { message("m$it", 50) }, NewMailState("1", listOf("old"), 100))
        assertEquals(500, state.knownIds.size); assertEquals(100L, state.newestDate)
    }
}
