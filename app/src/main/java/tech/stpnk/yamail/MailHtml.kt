package tech.stpnk.yamail

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Image requests never use the sign-in WebView's cookies or the mail transport. */
internal object MailHtml {
    fun document(html: String): String {
        val document = org.jsoup.Jsoup.parse(html).apply { outputSettings().prettyPrint(false) }
        document.select("meta[name=viewport], base").remove()
        document.head().prependElement("meta").attr("http-equiv", "Content-Security-Policy")
            .attr("content", "default-src 'none'; img-src https: data:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'")
        document.head().appendElement("meta").attr("name", "viewport").attr("content", "width=device-width")
        document.head().appendElement("style").text("body{font-family:sans-serif;overflow-wrap:anywhere;margin:16px}img{max-width:100%;height:auto}table{max-width:100%}")
        return document.outerHtml()
    }

    fun imageUrl(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in listOf(-1, 443)
    } catch (_: java.net.URISyntaxException) { false }

    fun blocked() = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))

    fun image(source: String, open: (String) -> HttpsURLConnection = { URL(it).openConnection() as HttpsURLConnection }): WebResourceResponse {
        var target = source
        try {
            repeat(4) { attempt ->
                if (!imageUrl(target)) return blocked()
                val connection = open(target)
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 8000; connection.readTimeout = 10000
                    connection.useCaches = false
                    connection.setRequestProperty("Cookie", "")
                    connection.setRequestProperty("Authorization", "")
                    connection.setRequestProperty("Accept", "image/*")
                    val code = connection.responseCode
                    if (code in listOf(301, 302, 303, 307, 308) && attempt < 3) {
                        target = URI(target).resolve(connection.getHeaderField("Location") ?: return blocked()).toString()
                    } else {
                        val type = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
                        if (code != 200 || !type.startsWith("image/")) return blocked()
                        val bytes = connection.inputStream.use { input ->
                            val output = ByteArrayOutputStream(); val buffer = ByteArray(16384)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > 10 * 1024 * 1024) return blocked()
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                        return WebResourceResponse(type, null, ByteArrayInputStream(bytes))
                    }
                } finally { connection.disconnect() }
            }
        } catch (_: java.io.IOException) { /* A missing image must not close the reader. */ }
          catch (_: IllegalArgumentException) { /* Invalid remote address. */ }
        return blocked()
    }
}
