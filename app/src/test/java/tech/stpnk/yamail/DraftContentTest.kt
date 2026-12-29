package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test

class DraftContentTest {
    @Test fun whitespaceSignatureAndDeliverySettingsDoNotCreateALetter() {
        assertFalse(ComposeDraft(to = " ", cc = "\t", bcc = "\n", subject = "\u00a0", body = " \n\t",
            signature = "Automatic signature", messageId = "generated", serverMid = "old-empty",
            sendAt = 1234, replyReminderAt = 5678, deliveryReport = true).hasContent)
    }
    @Test fun recipientsTextOrAttachmentsKeepADraft() {
        val drafts = listOf(ComposeDraft(to = "to@example.invalid"), ComposeDraft(cc = "cc@example.invalid"),
            ComposeDraft(bcc = "bcc@example.invalid"), ComposeDraft(subject = "Subject"), ComposeDraft(body = "Text"),
            ComposeDraft(attachments = listOf(OutgoingAttachment("empty.txt", "text/plain", 0, "content://file"))))
        assertTrue(drafts.all { it.hasContent })
    }
    @Test fun untouchedHtmlContentIsKeptButClearedTextDoesNotRestoreTheOldBody() {
        assertTrue(ComposeDraft(originalHtml = "<img src='cid:photo'>").hasContent)
        assertFalse(ComposeDraft(originalHtml = "<p>&nbsp;</p>").hasContent)
        assertFalse(ComposeDraft(body = "", originalText = "Original", originalHtml = "<b>Original</b>").hasContent)
    }
    @Test fun uncertainSubmissionEvidenceMustNotBeDiscarded() {
        assertTrue(ComposeDraft(uncertain = true).hasContent)
    }
}
