package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class MailFeedTest {
    private val a = MailAccount("a", "a@example.invalid")
    private val b = MailAccount("b", "b@example.invalid")
    private fun letter(id: String, date: Long) = MailSummary(MailRef("in", id), "Sender", id, date, false, false, false)
    @Test fun mergedPaginationKeepsGlobalOrderAcrossUnequalPages() {
        val data = mapOf("a" to (100L downTo 1 step 2).map { letter("id-$it", it) },
            "b" to (99L downTo 1 step 2).map { letter("id-$it", it) })
        val feed = MailFeed(listOf(a, b)) { account, offset ->
            val all = data.getValue(account.id); val size = if (account.id == "a") 7 else 11
            MailPage(all.drop(offset).take(size), offset + size < all.size, minOf(offset + size, all.size))
        }
        val received = mutableListOf<MailSummary>()
        do { val page = feed.next(); received.addAll(page.messages) } while (page.hasMore)
        assertEquals((100L downTo 1).toList(), received.map { it.date })
        assertEquals(100, received.map { it.ref }.distinct().size)
        assertTrue(received.all { it.ref.accountId in listOf("a", "b") })
    }
    @Test fun identicalMessageIdsFromDifferentAccountsDoNotCollapse() {
        val feed = MailFeed(listOf(a, b)) { _, _ -> MailPage(listOf(letter("same-id", 100)), false) }
        assertEquals(setOf("a", "b"), feed.next().messages.map { it.ref.accountId }.toSet())
    }
    @Test fun overlappingPagesDoNotDuplicateMessages() {
        val feed = MailFeed(listOf(a)) { _, offset -> if (offset == 0) MailPage(listOf(letter("1", 3), letter("2", 2)), true, 2)
            else MailPage(listOf(letter("2", 2), letter("3", 1)), false, 4) }
        assertEquals(listOf("1", "2", "3"), feed.next().messages.map { it.ref.mid })
    }
    @Test fun unavailableAccountDoesNotHideWorkingMailbox() {
        val feed = MailFeed(listOf(a, b)) { account, _ -> if (account.id == "a") throw IOException("offline") else MailPage(listOf(letter("ok", 1)), false) }
        assertEquals("b", feed.next().messages.single().ref.accountId)
        assertEquals("a", feed.failures.single().first.id)
    }
    @Test(expected = IOException::class) fun allUnavailableIsAnErrorRatherThanAnEmptyFolder() {
        MailFeed(listOf(a, b)) { _, _ -> throw IOException("offline") }.next()
    }
    @Test fun stalledServerPageDoesNotLoop() {
        val feed = MailFeed(listOf(a)) { _, _ -> MailPage(emptyList(), true, 0) }
        try { feed.next(); fail("Expected a paging error") } catch (_: IllegalStateException) { }
        assertEquals(1, feed.failures.size)
    }
    @Test fun removalBeforePageBoundaryDoesNotSkipTheNextMessage() {
        val data = (60L downTo 1).map { letter("id-$it", it) }.toMutableList()
        val feed = MailFeed(listOf(a)) { _, offset -> MailPage(data.drop(offset).take(30), offset + 30 < data.size, minOf(offset + 30, data.size)) }
        val first = feed.next(); val removed = first.messages.first().ref
        data.removeAt(0); feed.removed(listOf(removed))
        assertEquals((30L downTo 1).toList(), feed.next().messages.map { it.date })
    }
}
