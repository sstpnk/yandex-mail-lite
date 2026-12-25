package tech.stpnk.yamail

import com.sun.mail.imap.IMAPFolder
import com.sun.mail.imap.IMAPMessage
import com.sun.mail.imap.IMAPStore
import java.io.ByteArrayOutputStream
import java.util.Date
import java.util.Properties
import javax.mail.*
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import javax.mail.search.*

class MailRepository(private val account: MailAccount) {
    private fun properties(protocol: String): Properties = Properties().apply {
        if (account.oauth && account.expiresAt > 0 && account.expiresAt <= System.currentTimeMillis()) throw AuthenticationFailedException("OAuth token expired")
        setProperty("mail.$protocol.connectiontimeout", "15000")
        setProperty("mail.$protocol.timeout", "25000")
        setProperty("mail.$protocol.writetimeout", "25000")
        setProperty("mail.$protocol.ssl.checkserveridentity", "true")
        setProperty("mail.$protocol.ssl.protocols", "TLSv1.2 TLSv1.3")
        if (account.oauth) setProperty("mail.$protocol.auth.mechanisms", "XOAUTH2")
        if (protocol == "imaps") {
            setProperty("mail.imaps.peek", "true")
            setProperty("mail.imaps.fetchsize", "16384")
        }
    }

    private fun <T> store(block: (IMAPStore) -> T): T {
        val store = Session.getInstance(properties("imaps")).getStore("imaps") as IMAPStore
        try { store.connect("imap.yandex.ru", 993, account.email, account.secret); return block(store) }
        finally { if (store.isConnected) store.close() }
    }

    private fun <T> folder(name: String, writable: Boolean = false, block: (IMAPFolder) -> T): T = store { store ->
        val folder = store.getFolder(name) as IMAPFolder
        try { folder.open(if (writable) Folder.READ_WRITE else Folder.READ_ONLY); block(folder) }
        finally { if (folder.isOpen) folder.close(false) }
    }

    fun folders(): List<MailFolder> = store { store ->
        store.defaultFolder.list("*").filter { it.type and Folder.HOLDS_MESSAGES != 0 }.map { item ->
            val imap = item as IMAPFolder
            MailFolder(imap.fullName, folderLabel(imap.fullName, imap.attributes.toList()), imap.unreadMessageCount, imap.attributes.toList())
        }.sortedWith(compareBy<MailFolder> { if (it.name.equals("INBOX", true)) 0 else 1 }.thenBy { it.label })
    }

    private fun summary(folder: IMAPFolder, message: Message): MailSummary {
        val sender = message.from?.firstOrNull()
        return MailSummary(MailRef(folder.fullName, folder.uidValidity, folder.getUID(message)),
            if (sender is InternetAddress) sender.personal ?: sender.address else sender?.toString() ?: "Неизвестный отправитель",
            message.subject ?: "Без темы", (message.sentDate ?: message.receivedDate)?.time ?: 0L,
            !message.isSet(Flags.Flag.SEEN), message.isSet(Flags.Flag.FLAGGED), message.isMimeType("multipart/mixed"))
    }

    fun messages(name: String, offset: Int = 0, query: String = "", unread: Boolean = false, important: Boolean = false): MailPage = folder(name) { folder ->
        val terms = mutableListOf<SearchTerm>()
        if (query.isNotBlank()) terms += OrTerm(arrayOf(SubjectTerm(query), FromStringTerm(query), BodyTerm(query)))
        if (unread) terms += FlagTerm(Flags(Flags.Flag.SEEN), false)
        if (important) terms += FlagTerm(Flags(Flags.Flag.FLAGGED), true)
        val count = folder.messageCount
        val filtered = if (terms.isNotEmpty()) folder.search(AndTerm(terms.toTypedArray())).reversed() else null
        val messages = if (filtered != null) filtered.drop(offset).take(30).toTypedArray() else {
            val end = count - offset
            if (end <= 0) emptyArray() else folder.getMessages(maxOf(1, end - 29), end).reversedArray()
        }
        folder.fetch(messages, FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS); add(FetchProfile.Item.CONTENT_INFO); add(UIDFolder.FetchProfileItem.UID) })
        MailPage(folder.uidValidity, messages.map { summary(folder, it) }, offset + messages.size < (filtered?.size ?: count))
    }

    fun body(ref: MailRef): MailBody = folder(ref.folder) { folder ->
        MailRules.checkValidity(ref.validity, folder.uidValidity)
        val message = folder.getMessageByUID(ref.uid) ?: error("Письмо больше не находится в этой папке")
        val result = MimeReader.read(message)
        MailBody(summary(folder, message), InternetAddress.toString(message.getRecipients(Message.RecipientType.TO) ?: emptyArray()),
            InternetAddress.toString(message.getRecipients(Message.RecipientType.CC) ?: emptyArray()), result.text, result.html,
            result.attachments, message.getHeader("Message-ID")?.firstOrNull() ?: "")
    }

    fun replyAddresses(ref: MailRef, all: Boolean): Pair<String, String> = folder(ref.folder) { folder ->
        MailRules.checkValidity(ref.validity, folder.uidValidity)
        val message = folder.getMessageByUID(ref.uid) ?: error("Письмо удалено")
        fun addresses(values: Array<out Address>?): List<InternetAddress> = values.orEmpty().filterIsInstance<InternetAddress>()
            .filterNot { it.address.equals(account.email, true) }.distinctBy { it.address.lowercase() }
        val to = addresses(message.replyTo).ifEmpty { addresses(message.from) }
        val cc = if (all) addresses(message.getRecipients(Message.RecipientType.TO)) + addresses(message.getRecipients(Message.RecipientType.CC)) else emptyList()
        InternetAddress.toString(to.toTypedArray()) to InternetAddress.toString(cc.distinctBy { it.address.lowercase() }
            .filterNot { other -> to.any { it.address.equals(other.address, true) } }.toTypedArray())
    }

    fun flag(ref: MailRef, flag: Flags.Flag, enabled: Boolean) = folder(ref.folder, true) { folder ->
        MailRules.checkValidity(ref.validity, folder.uidValidity)
        val message = folder.getMessageByUID(ref.uid) ?: error("Письмо удалено")
        message.setFlag(flag, enabled)
    }

    fun move(ref: MailRef, target: String) = store { store ->
        require(target != ref.folder)
        val source = store.getFolder(ref.folder) as IMAPFolder
        try {
            source.open(Folder.READ_WRITE)
            MailRules.checkValidity(ref.validity, source.uidValidity)
            val message = source.getMessageByUID(ref.uid) ?: error("Письмо удалено")
            check(store.hasCapability("MOVE")) { "Сервер не поддерживает безопасный перенос IMAP MOVE" }
            source.moveMessages(arrayOf(message), store.getFolder(target))
        } finally { if (source.isOpen) source.close(false) }
    }

    fun attachment(ref: MailRef, index: Int): ByteArray = folder(ref.folder) { folder ->
        MailRules.checkValidity(ref.validity, folder.uidValidity)
        val message = folder.getMessageByUID(ref.uid) ?: error("Письмо удалено")
        val part = MimeReader.attachmentPart(message, index) ?: error("Вложение не найдено")
        part.inputStream.use { stream ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                require(result.size() + count <= 20 * 1024 * 1024) { "В этой версии поддержаны вложения до 20 МБ" }
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        }
    }

    fun syncState(): NewMailState = folder("INBOX") { folder ->
        NewMailState(folder.uidValidity, if (folder.messageCount == 0) 0 else folder.getUID(folder.getMessage(folder.messageCount)))
    }

    fun newMail(previous: NewMailState?): Pair<NewMailState, List<MailSummary>> = folder("INBOX") { folder ->
        val newest = if (folder.messageCount == 0) 0 else folder.getUID(folder.getMessage(folder.messageCount))
        val next = NewMailState(folder.uidValidity, newest)
        if (MailRules.baseline(previous, next.validity, newest) || newest == previous?.lastUid) return@folder next to emptyList()
        val messages = folder.getMessagesByUID(previous!!.lastUid + 1, newest).filterNotNull().takeLast(100)
        folder.fetch(messages.toTypedArray(), FetchProfile().apply { add(FetchProfile.Item.ENVELOPE); add(FetchProfile.Item.FLAGS) })
        val newUids = MailRules.newUids(previous, next.validity, messages.map { folder.getUID(it) }).toSet()
        next to messages.filter { folder.getUID(it) in newUids && !it.isSet(Flags.Flag.SEEN) }.takeLast(10).map { summary(folder, it) }
    }

    fun send(draft: ComposeDraft, signature: String) {
        val session = Session.getInstance(properties("smtps"))
        val message = MimeMessage(session).apply {
            setFrom(InternetAddress(account.email))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(draft.to, true))
            if (draft.cc.isNotBlank()) setRecipients(Message.RecipientType.CC, InternetAddress.parse(draft.cc, true))
            if (draft.bcc.isNotBlank()) setRecipients(Message.RecipientType.BCC, InternetAddress.parse(draft.bcc, true))
            require(allRecipients?.isNotEmpty() == true) { "Укажите получателя" }
            setSubject(draft.subject, "UTF-8")
            setText(draft.body + if (signature.isBlank()) "" else "\n\n--\n$signature", "UTF-8")
            if (draft.replyId.isNotBlank()) { setHeader("In-Reply-To", draft.replyId); setHeader("References", draft.replyId) }
            sentDate = Date()
            saveChanges()
        }
        val transport = session.getTransport("smtps")
        try { transport.connect("smtp.yandex.ru", 465, account.email, account.secret); transport.sendMessage(message, message.allRecipients) }
        finally { if (transport.isConnected) transport.close() }
    }

    companion object {
        fun folderLabel(name: String, attributes: List<String>): String {
            val key = attributes.firstOrNull { it in listOf("\\Sent", "\\Trash", "\\Junk", "\\Drafts", "\\Archive") } ?: name
            return when (key.lowercase()) {
                "inbox" -> "Входящие"; "\\sent", "sent" -> "Отправленные"; "\\trash", "trash" -> "Удалённые"
                "\\junk", "spam" -> "Спам"; "\\drafts", "drafts" -> "Черновики"; "\\archive", "archive" -> "Архив"
                else -> name
            }
        }
    }
}

object MimeReader {
    data class Content(val text: String, val html: String?, val attachments: List<MailAttachment>)
    private fun isAttachment(part: Part): Boolean = Part.ATTACHMENT.equals(part.disposition, true) || part.fileName != null

    fun read(part: Part): Content {
        var plain: String? = null
        var html: String? = null
        val attachments = mutableListOf<MailAttachment>()
        fun visit(item: Part, depth: Int) {
            require(depth <= 30) { "Слишком глубокая структура письма" }
            if (isAttachment(item)) {
                attachments += MailAttachment(attachments.size, item.fileName?.let { javax.mail.internet.MimeUtility.decodeText(it) } ?: "Вложение",
                    item.contentType, item.size)
            } else if (item.isMimeType("multipart/*")) {
                val multi = item.content as Multipart
                for (i in 0 until multi.count) visit(multi.getBodyPart(i), depth + 1)
            } else if (item.isMimeType("text/plain") && plain == null) {
                plain = readText(item)
            } else if (item.isMimeType("text/html") && html == null) {
                html = readText(item)
            }
        }
        visit(part, 0)
        return Content(plain ?: "", html, attachments)
    }

    private fun readText(part: Part): String = part.inputStream.use { stream ->
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(result.size() + count <= 512 * 1024) { "Текст письма превышает 512 КБ" }
            result.write(buffer, 0, count)
        }
        val encoding = javax.mail.internet.ContentType(part.contentType).getParameter("charset") ?: "UTF-8"
        result.toByteArray().toString(charset(encoding))
    }

    fun attachmentPart(part: Part, index: Int): Part? {
        var position = 0
        fun visit(item: Part, depth: Int): Part? {
            require(depth <= 30)
            if (isAttachment(item)) return if (position++ == index) item else null
            if (item.isMimeType("multipart/*")) {
                val multi = item.content as Multipart
                for (i in 0 until multi.count) visit(multi.getBodyPart(i), depth + 1)?.let { return it }
            }
            return null
        }
        return visit(part, 0)
    }
}
