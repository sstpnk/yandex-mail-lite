package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test

class MailRulesTest {
    @Test fun firstSyncDoesNotNotifyOldMail() {
        assertTrue(MailRules.newUids(null, 10, listOf(1, 2, 30)).isEmpty())
    }
    @Test fun recreatedFolderDoesNotNotifyOldMail() {
        assertTrue(MailRules.newUids(NewMailState(10, 5), 11, listOf(100, 101)).isEmpty())
    }
    @Test fun repeatedSyncOnlyReturnsNewUniqueUids() {
        assertEquals(listOf(8L, 9L), MailRules.newUids(NewMailState(10, 7), 10, listOf(9, 7, 8, 8)))
    }
    @Test fun shrinkingMailboxDoesNotReplayNotifications() {
        assertTrue(MailRules.newUids(NewMailState(10, 100), 10, listOf(4, 5)).isEmpty())
    }
    @Test(expected = IllegalStateException::class) fun staleReferenceCannotChangeAnotherMessage() {
        MailRules.checkValidity(100, 101)
    }
    @Test fun emptyMailboxDoesNotReplay() {
        assertTrue(MailRules.newUids(NewMailState(1, 40), 1, emptyList()).isEmpty())
    }
}
