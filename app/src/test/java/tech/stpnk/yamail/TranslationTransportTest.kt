package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer

class TranslationTransportTest {
    private fun response(request: Request, body: String = "{\"code\":200}") = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(body.toResponseBody("application/json".toMediaType())).build()
    @Test fun originAndUtf8TextReachTheHttpClientWithoutMailCredentials() {
        var sent: Request? = null
        val result = AnonymousTranslationTransport { request -> sent = request; response(request) }
            .post("https://translate.yandex.net/api/v1/tr.json/translate", "text=Synthetic+%D0%AF")
        assertEquals(200, result.status)
        val request = sent!!
        assertEquals("POST", request.method)
        assertEquals("https://translate.yandex.ru", request.header("Origin"))
        assertNull(request.header("Cookie")); assertNull(request.header("Authorization"))
        assertEquals("no-store", request.header("Cache-Control"))
        val buffer = Buffer(); request.body!!.writeTo(buffer)
        assertEquals("text=Synthetic+%D0%AF", buffer.readUtf8())
    }
    @Test fun catalogUsesAnonymousGetAndDoesNotCreateAMailOrTranslationSession() {
        var sent: Request? = null
        AnonymousTranslationTransport { request -> sent = request; response(request) }
            .get("https://translate.yandex.net/api/v1/tr.json/getLangs?ui=ru&srv=tr-text")
        assertEquals("GET", sent!!.method); assertNull(sent!!.body)
        assertNull(sent!!.header("Cookie")); assertNull(sent!!.header("Authorization"))
    }
    @Test fun unexpectedOriginsPathsAndMethodsNeverReachTheHttpClient() {
        val transport = AnonymousTranslationTransport { error("Must not open") }
        for (url in listOf("http://translate.yandex.net/api/v1/tr.json/translate", "https://evil.invalid/api/v1/tr.json/translate", "https://user@translate.yandex.net/api/v1/tr.json/translate", "https://translate.yandex.net/another")) {
            try { transport.post(url, "text=private"); fail() } catch (_: IllegalArgumentException) { }
        }
        try { transport.get("https://translate.yandex.net/api/v1/tr.json/translate"); fail() } catch (_: IllegalArgumentException) { }
        try { transport.post("https://translate.yandex.net/api/v1/tr.json/getLangs", ""); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test fun oversizedResponseIsStopped() {
        val transport = AnonymousTranslationTransport { request -> response(request, "x".repeat(1024 * 1024 + 1)) }
        try { transport.post("https://translate.yandex.net/api/v1/tr.json/translate", "text=Synthetic"); fail() } catch (_: MailTranslationException) { }
    }
}
