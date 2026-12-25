package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import java.util.Properties
import javax.mail.Session
import javax.mail.internet.MimeMessage

class MimeReaderTest {
    private fun message(body: String): MimeMessage = MimeMessage(Session.getInstance(Properties()), body.trimIndent().replace("\n", "\r\n").byteInputStream())

    @Test fun decodesQuotedPrintableUtf8() {
        val result = MimeReader.read(message("""
            MIME-Version: 1.0
            Content-Type: text/plain; charset=UTF-8
            Content-Transfer-Encoding: quoted-printable

            =D0=9F=D1=80=D0=B8=D0=B2=D0=B5=D1=82
        """))
        assertEquals("Привет", result.text.trim())
    }

    @Test fun keepsAlternativeAndAttachmentSeparate() {
        val message = message("""
            MIME-Version: 1.0
            Content-Type: multipart/mixed; boundary=outer

            --outer
            Content-Type: multipart/alternative; boundary=inner

            --inner
            Content-Type: text/plain; charset=UTF-8

            Plain body
            --inner
            Content-Type: text/html; charset=UTF-8

            <p>HTML body</p>
            --inner--
            --outer
            Content-Type: application/octet-stream
            Content-Disposition: attachment; filename="sample.bin"
            Content-Transfer-Encoding: base64

            AQIDBA==
            --outer--
        """)
        val result = MimeReader.read(message)
        assertEquals("Plain body", result.text.trim())
        assertEquals("<p>HTML body</p>", result.html?.trim())
        assertEquals("sample.bin", result.attachments.single().name)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), MimeReader.attachmentPart(message, 0)!!.inputStream.readBytes())
        assertNull(MimeReader.attachmentPart(message, 1))
    }

    @Test fun textAttachmentIsNotUsedAsMessageBody() {
        val result = MimeReader.read(message("""
            Content-Type: text/plain; charset=UTF-8
            Content-Disposition: attachment; filename="note.txt"

            Attachment text
        """))
        assertEquals("", result.text)
        assertEquals("note.txt", result.attachments.single().name)
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsOversizedBody() {
        val message = MimeMessage(Session.getInstance(Properties()))
        message.setText("x".repeat(512 * 1024 + 1), "UTF-8")
        message.saveChanges()
        MimeReader.read(message)
    }

    @Test fun preservesCustomFolderName() {
        assertEquals("Проект", MailRepository.folderLabel("Проект", emptyList()))
        assertEquals("Удалённые", MailRepository.folderLabel("Deleted", listOf("\\Trash")))
    }
}
