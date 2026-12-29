package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.net.URL
import java.security.cert.Certificate
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MailHtmlTest {
    private class ImageConnection(url: String, private val code: Int = 200, private val mime: String = "image/png", private val destination: String? = null,
                                  private val bytes: ByteArray = byteArrayOf(1, 2, 3)) : HttpsURLConnection(URL(url)) {
        var closed = false
        override fun connect() {}
        override fun disconnect() { closed = true }
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getResponseCode() = code
        override fun getContentType() = mime
        override fun getHeaderField(name: String?) = if (name == "Location") destination else null
        override fun getInputStream() = ByteArrayInputStream(bytes)
    }
    @Test fun documentRestrictsRemoteContentToImagesAndKeepsInlineFormatting() {
        val doc = MailHtml.document("<p>Text</p><img src='https://images.example.invalid/a.png'>")
        assertTrue(doc.indexOf("Content-Security-Policy") < doc.indexOf("<body>"))
        assertTrue(doc.contains("default-src 'none'")); assertTrue(doc.contains("img-src https: data:"))
        assertTrue(doc.contains("style-src 'unsafe-inline'")); assertTrue(doc.contains("form-action 'none'"))
    }
    @Test fun imageDownloadSendsNoCookiesOrAuthorizationAndClosesConnection() {
        val connection = ImageConnection("https://images.example.invalid/a.png")
        val response = MailHtml.image(connection.url.toString()) { connection }
        assertEquals("image/png", response.mimeType)
        assertArrayEquals(byteArrayOf(1, 2, 3), response.data.readBytes())
        assertEquals("", connection.getRequestProperty("Cookie"))
        assertEquals("", connection.getRequestProperty("Authorization"))
        assertFalse(connection.instanceFollowRedirects); assertFalse(connection.useCaches); assertTrue(connection.closed)
    }
    @Test fun fixedDesktopViewportIsReplacedWithoutLosingHeadStylesOrBodyContent() {
        val html = "<html><head><meta name='viewport' content='width=960, initial-scale=1'><style>.mail{color:red}</style></head>" +
            "<body class='mail'><table width='960'><tr><td>Original text</td></tr></table></body></html>"
        val doc = org.jsoup.Jsoup.parse(MailHtml.document(html))
        assertEquals(1, doc.select("meta[name=viewport]").size)
        assertEquals("width=device-width", doc.selectFirst("meta[name=viewport]")!!.attr("content"))
        assertTrue(doc.select("style").any { it.data().contains(".mail{color:red}") })
        assertTrue(doc.body().hasClass("mail")); assertEquals("Original text", doc.selectFirst("td")!!.text())
    }
    @Test fun nonImageResponsesAndLargeImagesAreBlocked() {
        for (connection in listOf(ImageConnection("https://images.example.invalid/a", mime = "text/html"),
            ImageConnection("https://images.example.invalid/a", bytes = ByteArray(10 * 1024 * 1024 + 1)))) {
            assertEquals(0, MailHtml.image(connection.url.toString()) { connection }.data.readBytes().size)
            assertTrue(connection.closed)
        }
    }
    @Test fun redirectsAreRevalidatedAndBounded() {
        var calls = 0
        val response = MailHtml.image("https://images.example.invalid/a") {
            calls++; ImageConnection(it, 302, destination = "http://unsafe.example.invalid/image")
        }
        assertEquals(1, calls); assertEquals(0, response.data.readBytes().size)
        calls = 0
        MailHtml.image("https://images.example.invalid/a") { calls++; ImageConnection(it, 302, destination = "/loop") }
        assertEquals(4, calls)
    }
    @Test fun unsafeAddressesNeverOpenAConnection() {
        for (url in listOf("http://images.example.invalid/a", "file:///a", "content://a", "https://user:pass@images.example.invalid/a", "https://images.example.invalid:8443/a")) {
            assertFalse(MailHtml.imageUrl(url))
            assertEquals(0, MailHtml.image(url) { error("Must not open a connection") }.data.readBytes().size)
        }
    }
}
