package tech.stpnk.yamail

data class MailAccount(val id: String, val email: String, val secret: String, val oauth: Boolean = false, val expiresAt: Long = 0) {
    override fun toString() = "MailAccount(id=$id, oauth=$oauth)"
}
data class MailFolder(val name: String, val label: String, val unread: Int, val attributes: List<String>)
data class MailRef(val folder: String, val validity: Long, val uid: Long)
data class MailSummary(val ref: MailRef, val from: String, val subject: String, val date: Long,
                       val unread: Boolean, val important: Boolean, val attachment: Boolean)
data class MailPage(val validity: Long, val messages: List<MailSummary>, val hasMore: Boolean)
data class MailAttachment(val index: Int, val name: String, val type: String, val size: Int)
data class MailBody(val summary: MailSummary, val to: String, val cc: String, val text: String,
                    val html: String?, val attachments: List<MailAttachment>, val messageId: String)
data class ComposeDraft(val to: String = "", val cc: String = "", val bcc: String = "",
                        val subject: String = "", val body: String = "", val replyId: String = "",
                        val uncertain: Boolean = false, val signature: String? = null)
data class NewMailState(val validity: Long, val lastUid: Long)

object MailRules {
    fun baseline(previous: NewMailState?, validity: Long, newestUid: Long): Boolean =
        previous == null || previous.validity != validity || newestUid < previous.lastUid

    fun newUids(previous: NewMailState?, validity: Long, uids: List<Long>): List<Long> {
        val newest = uids.maxOrNull() ?: 0L
        if (baseline(previous, validity, newest)) return emptyList()
        return uids.filter { it > previous!!.lastUid }.distinct().sorted()
    }

    fun checkValidity(expected: Long, actual: Long) {
        check(expected == actual) { "Папка изменилась на сервере. Обновите список писем." }
    }
}
