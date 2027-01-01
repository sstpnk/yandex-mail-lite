package tech.stpnk.yamail

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.security.Principal
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
class AttachmentDownloadTest {
    private val source = "/message_part/file.txt?hid=1.2&ids=test&name=file.txt"
    private val signed = "https://webattach.mail.yandex.net/message_part_real/file.txt?signature=synthetic"
    private class Response(url: URL, private val status: Int, private val location: String? = null,
                           private val payload: ByteArray = byteArrayOf(), private val cookie: String? = null) : HttpsURLConnection(url) {
        val sent = mutableMapOf<String, String>()
        val output = ByteArrayOutputStream()
        var closed = false
        override fun setRequestProperty(key: String, value: String) { sent[key] = value }
        override fun getResponseCode() = status
        override fun getHeaderField(name: String): String? = if (name == "Location") location else null
        override fun getHeaderFields(): Map<String, List<String>> = cookie?.let { mapOf("Set-Cookie" to listOf(it)) } ?: emptyMap()
        override fun getInputStream() = ByteArrayInputStream(payload)
        override fun getOutputStream() = output
        override fun disconnect() { closed = true }
        override fun connect() {}
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getPeerPrincipal(): Principal? = null
        override fun getLocalPrincipal(): Principal? = null
    }
    private fun transport(open: (URL) -> HttpsURLConnection) = BrowserMailTransport(
        MailAccount("test", "qa@example.invalid", "session=private", "1", "key"),
        MailStorage(RuntimeEnvironment.getApplication()), open)

    @Test fun outgoingFormPreservesRepeatedAttachmentFieldsAndEscapesEachValue() {
        lateinit var response: Response
        val client = transport { url -> Response(url, 200, payload = "{\"status\":\"ok\"}".toByteArray()).also { response = it } }
        client.form("/send", listOf("att_ids" to "one+id", "att_ids" to "two&id", "parts" to "1.1", "parts" to "1.2", "send" to "a & b"))
        assertEquals("att_ids=one%2Bid&att_ids=two%26id&parts=1.1&parts=1.2&send=a+%26+b", response.output.toString("UTF-8"))
        assertEquals("application/x-www-form-urlencoded; charset=utf-8", response.sent["Content-Type"])
    }

    @Test fun signedDownloadPreservesBytesWithoutForwardingMailboxCookies() {
        val bytes = ByteArray(2452) { (it % 251).toByte() }
        val connections = mutableListOf<Response>()
        val client = transport { url ->
            Response(url, if (connections.isEmpty()) 302 else 200,
                if (connections.isEmpty()) signed else null, bytes,
                if (connections.isEmpty()) "session=renewed; Path=/" else "session=foreign; Path=/")
                .also { connections.add(it) }
        }
        assertArrayEquals(bytes, client.download(source))
        assertEquals(2, connections.size)
        assertEquals("session=private", connections[0].sent["Cookie"])
        assertFalse(connections[1].sent.containsKey("Cookie"))
        assertFalse(connections[1].sent.containsKey("Authorization"))
        assertEquals("session=renewed", client.cookies)
        assertTrue(connections.all { it.closed && !it.instanceFollowRedirects })
    }
    @Test fun redirectsCannotEscapeExactHttpsAttachmentEndpoints() {
        for (target in listOf("http://webattach.mail.yandex.net/message_part_real/a", "https://webattach.mail.yandex.net.evil.invalid/message_part_real/a",
            "https://user@webattach.mail.yandex.net/message_part_real/a", "https://webattach.mail.yandex.net:444/message_part_real/a",
            "https://webattach.mail.yandex.net/other/a", "https://mail.yandex.ru/other", "https://passport.yandex.ru/auth", "", ":::",
            "$signed#fragment", "https://webattach.mail.yandex.net/message_part_real/%2e%2e/other")) {
            assertNull(target, BrowserMailTransport.attachmentRedirect(URL(MailWebOrigin.BASE + source), target))
        }
        assertEquals(signed, BrowserMailTransport.attachmentRedirect(URL(MailWebOrigin.BASE + source), signed).toString())
    }
    @Test fun refusedRedirectIsNotRequested() {
        var calls = 0
        val client = transport { url -> calls++; Response(url, 302, "https://evil.invalid/file") }
        assertThrows(WebSessionRequiredException::class.java) { client.download(source) }
        assertEquals(1, calls)
    }
    @Test fun downloadRedirectsAreBounded() {
        var calls = 0
        val client = transport { url -> calls++; Response(url, 302, signed) }
        assertThrows(WebMailException::class.java) { client.download(source) }
        assertEquals(4, calls)
    }
    @Test fun writesAndJsonReadsNeverFollowAttachmentRedirects() {
        var calls = 0
        val client = transport { url -> calls++; Response(url, 302, signed) }
        assertThrows(WebSessionRequiredException::class.java) { client.post("/models", JSONObject()) }
        assertThrows(WebSessionRequiredException::class.java) { client.download("/other") }
        assertEquals(2, calls)
    }
    @Test fun attachmentHostRefusalIsNotMisreportedAsExpiredMailboxSession() {
        var calls = 0
        val client = transport { url -> Response(url, if (calls++ == 0) 302 else 403, signed) }
        val error = assertThrows(WebMailException::class.java) { client.download(source) }
        assertTrue(error.message!!.contains("403"))
    }
    @Test fun downloadedDataStillHonorsSizeLimit() {
        var calls = 0
        val client = transport { url -> Response(url, if (calls++ == 0) 302 else 200, signed, ByteArray(20 * 1024 * 1024 + 1)) }
        assertThrows(WebMailException::class.java) { client.download(source) }
    }
    @Test fun sameOriginAttachmentRedirectUsesRenewedCookie() {
        val requests = mutableListOf<Response>()
        val client = transport { url -> Response(url, if (requests.isEmpty()) 302 else 200,
            "/message_part/file.txt?token=synthetic", byteArrayOf(1, 2), "session=renewed; Path=/").also { requests.add(it) } }
        assertArrayEquals(byteArrayOf(1, 2), client.download(source))
        assertEquals("session=renewed", requests[1].sent["Cookie"])
    }
}
