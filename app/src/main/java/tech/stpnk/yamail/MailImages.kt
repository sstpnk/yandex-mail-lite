package tech.stpnk.yamail

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

class MailImages(context: Context, private val profile: WebProfile) {
    private val context = context.applicationContext
    private val worker = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<String, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: String, bitmap: Bitmap) = bitmap.byteCount
    }

    fun load(view: ImageView, source: String, account: MailAccount? = null) {
        if (source.isBlank()) return
        val url = if (source.startsWith("//")) "https:$source" else source
        val privatePart = account != null && (source.startsWith(profile.value("attachmentPath")) ||
            (MailWebOrigin.isMail(url) && URI(url).path.startsWith(profile.value("attachmentPath"))))
        if (!privatePart && !allowed(url, profile.imageHosts())) return
        val key = (if (privatePart) account!!.id else "") + url
        view.tag = key
        cache.get(key)?.let { view.setImageBitmap(it); return }
        worker.execute {
            val bitmap = try {
                val part = if (source.startsWith('/')) source else URI(url).let { it.rawPath + if (it.rawQuery == null) "" else "?${it.rawQuery}" }
                val data = if (privatePart) BrowserMailTransport(account!!, MailStorage(context)).download(part) else download(url)
                if (data.size > 2 * 1024 * 1024) return@execute
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@execute
                val options = BitmapFactory.Options().apply {
                    inSampleSize = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 256) inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(data, 0, data.size, options)
            } catch (_: java.io.IOException) { null } catch (_: IllegalArgumentException) { null }
            if (bitmap != null) {
                cache.put(key, bitmap)
                view.post { if (view.tag == key) view.setImageBitmap(bitmap) }
            }
        }
    }

    private fun download(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false; connection.connectTimeout = 5000; connection.readTimeout = 5000
            if (connection.responseCode != 200) throw java.io.IOException("Image unavailable")
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(); val bytes = ByteArray(8192)
                while (true) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    if (output.size() + count > 2 * 1024 * 1024) throw java.io.IOException("Image too large")
                    output.write(bytes, 0, count)
                }
                output.toByteArray()
            }
        } finally { connection.disconnect() }
    }
    fun close() { worker.shutdownNow(); cache.evictAll() }
    companion object {
        fun allowed(url: String, hosts: Set<String>): Boolean = try {
            val uri = URI(url)
            uri.scheme == "https" && uri.host in hosts && uri.rawUserInfo == null && uri.port in listOf(-1, 443)
        } catch (_: java.net.URISyntaxException) { false }
    }
}
