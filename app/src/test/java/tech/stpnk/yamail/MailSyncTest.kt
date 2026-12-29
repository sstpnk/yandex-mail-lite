package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MailSyncTest {
    private val a = MailAccount("a", "a@example.invalid", "synthetic=value", "1", "key", "in")
    private val b = a.copy(id = "b", webUid = "2")
    private class Access(val initial: MailAccount) : MailSyncAccess {
        var enabled = true; var allowed = true; var saved = 0
        var accounts = listOf(initial)
        var state: NewMailState? = NewMailState(initial.webUid, listOf("old"), 100)
        var onLoad: () -> Unit = {}
        var failure: Exception? = null
        val published = mutableListOf<String>()
        val loaded = mutableListOf<String>()
        override fun enabled() = enabled
        override fun accounts() = accounts
        override fun state(account: MailAccount) = state?.copy(accountUid = account.webUid)
        override fun load(account: MailAccount, previous: NewMailState?): Pair<NewMailState, List<MailSummary>> {
            loaded.add(account.id); onLoad(); if (account.id == initial.id) failure?.let { throw it }
            val message = MailSummary(MailRef("in", "new", account.id), "Sender", "Subject", 200, true, false, false)
            return NewMailState(account.webUid, listOf("new", "old"), 200) to if (previous == null) emptyList() else listOf(message)
        }
        override fun publish(account: MailAccount, message: MailSummary): Boolean { if (allowed) published.add(account.id); return allowed }
        override fun save(account: MailAccount, state: NewMailState) { this.state = state; saved++ }
    }
    @Test fun deliveredMessagesAdvanceStateAndReportCounts() {
        val access = Access(a); val result = MailSyncRunner(access, now = { 1234 }).run()
        assertEquals(1, result.checked); assertEquals(1, result.found); assertEquals(1, result.posted)
        assertEquals(1, access.saved); assertEquals(1234L, result.at); assertTrue(result.problems.isEmpty())
    }
    @Test fun blockedNotificationsDoNotConsumeUnseenMessages() {
        val access = Access(a).apply { allowed = false }; val before = access.state
        val result = MailSyncRunner(access).run()
        assertEquals(0, access.saved); assertEquals(before, access.state); assertEquals(setOf(SyncProblem.PERMISSION), result.problems)
        access.allowed = true; val retry = MailSyncRunner(access).run()
        assertEquals(1, retry.posted); assertEquals(1, access.saved)
    }
    @Test fun initialBaselineDoesNotReplayOldMail() {
        val access = Access(a).apply { state = null }; val result = MailSyncRunner(access).run()
        assertEquals(1, result.baselines); assertEquals(0, result.posted); assertEquals(1, access.saved)
    }
    @Test fun oneExpiredSessionDoesNotPreventOtherAccountsFromChecking() {
        val access = Access(a).apply { accounts = listOf(a, b); failure = WebSessionRequiredException() }
        val result = MailSyncRunner(access).run()
        assertEquals(listOf("b"), access.published); assertTrue(SyncProblem.SESSION in result.problems); assertFalse(result.retry)
    }
    @Test fun networkFailuresAreVisibleAndRetriedWithoutSavingState() {
        val access = Access(a).apply { failure = IOException("Synthetic transport error") }
        val result = MailSyncRunner(access).run()
        assertTrue(result.retry); assertEquals(setOf(SyncProblem.NETWORK), result.problems); assertEquals(0, access.saved)
    }
    @Test fun malformedResponsesAreVisibleAndDoNotConsumeState() {
        val access = Access(a).apply { failure = org.json.JSONException("Synthetic invalid JSON") }
        val result = MailSyncRunner(access).run()
        assertTrue(result.retry); assertEquals(setOf(SyncProblem.RESPONSE), result.problems); assertEquals(0, access.saved)
    }
    @Test fun cancelledOrDisabledChecksDoNotPostAfterTheNetworkReturns() {
        for (cancel in listOf(true, false)) {
            var current = true
            val access = Access(a).apply { onLoad = { if (cancel) current = false else enabled = false } }
            val result = MailSyncRunner(access, { current }).run()
            assertEquals(0, result.posted); assertEquals(0, access.saved)
        }
    }
    @Test fun removedAccountDoesNotReceiveNotificationsOrBlockTheNextAccount() {
        val access = Access(a).apply { accounts = listOf(a, b); onLoad = { accounts = listOf(b) } }
        val result = MailSyncRunner(access).run()
        assertEquals(listOf("b"), access.published); assertEquals(1, result.posted)
    }
    @Test fun disabledChecksDoNotAccessTheNetwork() {
        val access = Access(a).apply { enabled = false }; MailSyncRunner(access).run(); assertTrue(access.loaded.isEmpty())
    }
    @Test fun reportRoundTripContainsNoMailContentsOrCredentials() {
        val report = MailSyncReport(1000, 2, 3, 3, 1, setOf(SyncProblem.SESSION))
        assertEquals(report, MailSyncReport.fromJson(report.toJson()))
        assertFalse(report.toJson().toString().contains("example.invalid"))
    }
}
