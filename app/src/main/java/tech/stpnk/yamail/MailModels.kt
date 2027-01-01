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
data class MailRef(val folder: String, val mid: String, val accountId: String = "", val threadId: String = "")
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
                        val uncertain: Boolean = false, val signature: String? = null,
                        val serverMid: String = "", val messageId: String = "",
                        val attachments: List<OutgoingAttachment> = emptyList(),
                        val originalHtml: String? = null, val originalText: String = "",
                        val sendAt: Long = 0, val replyReminderAt: Long = 0, val deliveryReport: Boolean = false) {
    val hasContent: Boolean get() {
        if (listOf(to, cc, bcc, subject, body).any { it.isNotBlank() } || attachments.isNotEmpty() || uncertain) return true
        // An automatic signature and delivery settings do not create a letter.
        // Preserve untouched HTML-only server drafts, including inline images.
        if (originalHtml != null && body == originalText) {
            val document = org.jsoup.Jsoup.parse(originalHtml)
            return document.text().isNotBlank() || document.select("img,svg,video,audio").isNotEmpty()
        }
        return false
    }
    fun toJson() = JSONObject().put("to", to).put("cc", cc).put("bcc", bcc).put("subject", subject).put("body", body)
        .put("replyId", replyId).put("uncertain", uncertain).put("serverMid", serverMid).put("messageId", messageId)
        .put("attachments", org.json.JSONArray().apply { attachments.forEach { put(it.toJson()) } })
        .put("originalText", originalText).put("sendAt", sendAt).put("replyReminderAt", replyReminderAt).put("deliveryReport", deliveryReport)
        .apply { signature?.let { put("signature", it) }; originalHtml?.let { put("originalHtml", it) } }
    companion object {
        fun fromJson(json: JSONObject) = ComposeDraft(json.optString("to"), json.optString("cc"), json.optString("bcc"),
            json.optString("subject"), json.optString("body"), json.optString("replyId"), json.optBoolean("uncertain"),
            if (json.has("signature")) json.getString("signature") else null, json.optString("serverMid"), json.optString("messageId"),
            json.optJSONArray("attachments")?.objects()?.map(OutgoingAttachment::fromJson) ?: emptyList(),
            if (json.has("originalHtml")) json.getString("originalHtml") else null, json.optString("originalText"),
            json.optLong("sendAt"), json.optLong("replyReminderAt"), json.optBoolean("deliveryReport"))
    }
}

data class OutgoingAttachment(val name: String, val type: String, val size: Int, val uri: String = "", val partId: String = "") {
    fun toJson() = JSONObject().put("name", name).put("type", type).put("size", size).put("uri", uri).put("partId", partId)
    companion object {
        fun fromJson(json: JSONObject) = OutgoingAttachment(json.getString("name"), json.getString("type"), json.getInt("size"), json.optString("uri"), json.optString("partId"))
    }
}
data class NewMailState(val accountUid: String, val knownIds: List<String>, val newestDate: Long,
                        val boundaryIds: List<String> = emptyList(), val legacyGrouped: Boolean = false) {
    fun toJson() = JSONObject().put("timeVersion", 3).put("accountUid", accountUid)
        .put("knownIds", org.json.JSONArray(knownIds)).put("newestDate", newestDate).put("boundaryIds", org.json.JSONArray(boundaryIds))
    companion object {
        fun fromJson(json: JSONObject): NewMailState? {
            val version = json.optInt("timeVersion")
            if (version !in listOf(2, 3)) return null
            fun ids(key: String) = json.getJSONArray(key).let { values -> (0 until values.length()).map(values::getString) }
            return NewMailState(json.getString("accountUid"), ids("knownIds"), json.getLong("newestDate"),
                if (version == 3) ids("boundaryIds") else emptyList(), version == 2)
        }
    }
}
enum class MailFlag { READ, IMPORTANT }

data class MailLabel(val id: String, val name: String)
data class MailSignature(val id: Int, val html: String, val isDefault: Boolean)
data class MailSubscription(val email: String, val name: String, val hidden: Boolean,
                            val avatarUrl: String = "", val letters: String = "", val color: String = "") {
    fun portrait() = MailSummary(MailRef("", ""), name, "", 0, false, false, false,
        senderEmail = email, avatarUrl = avatarUrl, avatarText = letters, avatarColor = color)
}
data class MailSubscriptions(val items: List<MailSubscription>, val optinEnabled: Boolean)

object MailRules {
    fun newMessages(previous: NewMailState?, accountUid: String, messages: List<MailSummary>): List<MailSummary> {
        if (previous == null || previous.accountUid != accountUid) return emptyList()
        // A newly arrived message may already be marked read by the server.
        // Arrival detection must not depend on that independently changing flag.
        val known = (previous.knownIds + previous.boundaryIds).toHashSet()
        // A legacy thread ID can point to its Sent copy instead of the Inbox
        // copy. Preserve the old watermark on upgrade, but don't announce those
        // historical equal-timestamp copies as fresh arrivals.
        return messages.filter { it.ref.mid !in known && (it.date > previous.newestDate ||
            (!previous.legacyGrouped && it.date == previous.newestDate)) }
            .distinctBy { it.ref.mid }
    }
    fun nextState(accountUid: String, messages: List<MailSummary>, previous: NewMailState?): NewMailState {
        val before = previous?.takeIf { it.accountUid == accountUid }
        val newest = maxOf(messages.maxOfOrNull { it.date } ?: 0L, before?.newestDate ?: 0L)
        val boundary = messages.filter { it.date == newest }.map { it.ref.mid } +
            if (before?.newestDate == newest) before.boundaryIds else emptyList()
        return NewMailState(accountUid, (messages.map { it.ref.mid } + before?.knownIds.orEmpty()).distinct().take(500), newest, boundary.distinct())
    }
}
