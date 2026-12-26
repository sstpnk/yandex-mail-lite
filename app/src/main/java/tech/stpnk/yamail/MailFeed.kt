package tech.stpnk.yamail

/** Merges independently paged mailboxes without skipping items at page boundaries. */
class MailFeed(accounts: List<MailAccount>, private val fetch: (MailAccount, Int) -> MailPage) {
    private class Source(val account: MailAccount) {
        val pending = ArrayDeque<MailSummary>()
        var offset = 0
        var more = true
        var failure: Exception? = null
    }
    private val sources = accounts.map { Source(it) }
    private val delivered = mutableSetOf<MailRef>()
    private var count = 0
    val failures: List<Pair<MailAccount, Exception>> get() = sources.mapNotNull { source -> source.failure?.let { source.account to it } }

    fun removed(refs: Collection<MailRef>) {
        for (source in sources) {
            val removed = refs.filter { it.accountId == source.account.id && it in delivered }.toSet()
            source.offset = (source.offset - removed.size).coerceAtLeast(0)
            source.pending.removeAll { it.ref in removed }
        }
    }

    fun next(): MailPage {
        val result = mutableListOf<MailSummary>()
        while (result.size < 30) {
            for (source in sources) {
                while (source.pending.isEmpty() && source.more && source.failure == null) {
                    try {
                        val page = fetch(source.account, source.offset)
                        check(!page.hasMore || page.nextOffset > source.offset) { "Сервер не продвинул страницу писем" }
                        source.offset = page.nextOffset; source.more = page.hasMore
                        source.pending.addAll(page.messages.map { it.copy(ref = it.ref.copy(accountId = source.account.id)) })
                    } catch (error: Exception) { source.failure = error }
                }
            }
            val source = sources.filter { it.pending.isNotEmpty() }.maxWithOrNull(
                compareBy<Source> { it.pending.first().date }.thenBy { it.account.id }) ?: break
            val message = source.pending.removeFirst()
            if (delivered.add(message.ref)) result.add(message)
        }
        if (result.isEmpty() && delivered.isEmpty() && sources.all { it.failure != null }) throw sources.first().failure!!
        count += result.size
        return MailPage(result, sources.any { it.pending.isNotEmpty() || (it.more && it.failure == null) }, count)
    }
}
