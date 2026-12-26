package tech.stpnk.yamail

import org.json.JSONObject

data class MailAccount(val id: String, val email: String, val cookies: String = "", val webUid: String = "",
                       val ckey: String = "", val inboxFid: String = "", val importantLabel: String = "",
                       val service: String = "", val version: String = "", val userAgent: String = "") {
    val hasWebSession get() = cookies.isNotBlank() && webUid.isNotBlank() && ckey.isNotBlank()
    override fun toString() = "MailAccount(id=$id)"
    fun toJson(): JSONObject = JSONObject().put("id", id).put("email", email).put("cookies", cookies)
        .put("webUid", webUid).put("ckey", ckey).put("inboxFid", inboxFid).put("importantLabel", importantLabel)
        .put("service", service).put("version", version).put("userAgent", userAgent)
    companion object {
        fun fromJson(json: JSONObject) = MailAccount(json.getString("id"), json.getString("email"),
            json.optString("cookies"), json.optString("webUid"), json.optString("ckey"), json.optString("inboxFid"),
            json.optString("importantLabel"), json.optString("service"), json.optString("version"), json.optString("userAgent"))
    }
}
data class MailFolder(val name: String, val label: String, val unread: Int, val attributes: List<String>,
                      val parent: String = "", val total: Int = 0)
data class MailRef(val folder: String, val mid: String, val accountId: String = "")
data class MailSummary(val ref: MailRef, val from: String, val subject: String, val date: Long,
                       val unread: Boolean, val important: Boolean, val attachment: Boolean,
                       val snippet: String = "", val count: Int = 1, val senderEmail: String = "",
                       val avatarUrl: String = "", val avatarText: String = "", val avatarColor: String = "",
                       val thumbnailUrl: String = "", val attachmentName: String = "")
data class MailPage(val messages: List<MailSummary>, val hasMore: Boolean, val nextOffset: Int = messages.size)
data class MailAttachment(val index: Int, val name: String, val type: String, val size: Int, val partId: String = "")
data class MailBody(val summary: MailSummary, val to: String, val cc: String, val text: String,
                    val html: String?, val attachments: List<MailAttachment>, val messageId: String)
data class ComposeDraft(val to: String = "", val cc: String = "", val bcc: String = "",
                        val subject: String = "", val body: String = "", val replyId: String = "",
                        val uncertain: Boolean = false, val signature: String? = null)
data class NewMailState(val accountUid: String, val knownIds: List<String>, val newestDate: Long)
enum class MailFlag { READ, IMPORTANT }

data class MailLabel(val id: String, val name: String)
data class MailSubscription(val email: String, val name: String, val hidden: Boolean,
                            val avatarUrl: String = "", val letters: String = "", val color: String = "") {
    fun portrait() = MailSummary(MailRef("", ""), name, "", 0, false, false, false,
        senderEmail = email, avatarUrl = avatarUrl, avatarText = letters, avatarColor = color)
}
data class MailSubscriptions(val items: List<MailSubscription>, val optinEnabled: Boolean)

object MailRules {
    fun newMessages(previous: NewMailState?, accountUid: String, messages: List<MailSummary>): List<MailSummary> {
        if (previous == null || previous.accountUid != accountUid) return emptyList()
        return messages.filter { it.ref.mid !in previous.knownIds && it.date >= previous.newestDate && it.unread }
            .distinctBy { it.ref.mid }
    }
    fun nextState(accountUid: String, messages: List<MailSummary>, previous: NewMailState?): NewMailState =
        NewMailState(accountUid, (messages.map { it.ref.mid } + if (previous?.accountUid == accountUid) previous.knownIds else emptyList()).distinct().take(500),
            maxOf(messages.maxOfOrNull { it.date } ?: 0L, if (previous?.accountUid == accountUid) previous.newestDate else 0L))
}
