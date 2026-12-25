package tech.stpnk.yamail

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WebSessionTest {
    @Test fun bridgeRejectsForeignOriginsFramesAndInvalidMetadata() {
        val before = SessionMetadata("1", "private-key")
        for (origin in listOf("http://mail.yandex.ru", "https://mail.yandex.ru.evil.invalid", "https://evil.invalid", "https://user@mail.yandex.ru"))
            assertNull(SessionMetadata.accept(before, origin, true, "{}"))
        assertNull(SessionMetadata.accept(before, MailWebOrigin.BASE, false, "{}"))
        assertNull(SessionMetadata.accept(before, MailWebOrigin.BASE, true, "{\"uid\":\"invalid\"}"))
        assertNull(SessionMetadata.accept(before, MailWebOrigin.BASE, true, "x".repeat(9000)))
    }
    @Test fun switchingAccountCannotReusePreviousRequestKey() {
        val result = SessionMetadata.accept(SessionMetadata("1", "old-key"), MailWebOrigin.BASE, true, "{\"uid\":\"2\"}")!!
        assertEquals("2", result.uid); assertEquals("", result.ckey)
    }
    @Test fun sameAccountMetadataKeepsKeyUntilRefresh() {
        assertEquals("fresh-key", SessionMetadata.accept(SessionMetadata("1", "fresh-key"), MailWebOrigin.BASE, true, "{\"uid\":1}")!!.ckey)
    }
    @Test fun secretsAreNotIncludedInStringRepresentations() {
        assertFalse(MailAccount("id", "person@example.invalid", "secret-cookie", "1", "secret-key").toString().contains("secret"))
        assertFalse(SessionMetadata("1", "secret-key").toString().contains("secret"))
    }
    @Test fun oldAccountRequiresWebSignIn() {
        val account = MailAccount.fromJson(JSONObject("{\"id\":\"old\",\"email\":\"person@example.invalid\",\"accessToken\":\"legacy\"}"))
        assertFalse(account.hasWebSession); assertFalse(account.toJson().has("accessToken"))
    }
    @Test fun sessionRoundTripPreservesAllMetadata() {
        val account = MailAccount("id", "person@example.invalid", "cookie=value", "1", "key", "in", "important", "WEB", "1", "agent")
        assertEquals(account, MailAccount.fromJson(account.toJson()))
    }
    @Test fun cookieRenewalRejectsForeignDomainsAndHandlesExpiry() {
        assertEquals("a=new", BrowserMailTransport.mergeCookies("a=old; b=drop", listOf("a=new; Domain=.yandex.ru; Path=/; Secure", "b=; Max-Age=0; Path=/", "evil=x; Domain=evil.invalid")))
    }
    @Test fun pathsCannotEscapeMailOrigin() {
        for (path in listOf("//evil.invalid/", "https://evil.invalid/", "\\evil.invalid\\")) {
            try { MailWebOrigin.relative(path); fail(path) } catch (_: IllegalArgumentException) { }
        }
        assertEquals(MailWebOrigin.BASE + "/mail", MailWebOrigin.relative("/mail"))
    }
}
