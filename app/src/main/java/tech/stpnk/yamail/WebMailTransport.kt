package tech.stpnk.yamail

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpCookie
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

class WebSessionRequiredException : IOException("Нужно снова войти в веб-почту Яндекса")
class WebMailException(message: String) : IOException(message)
class MailSubmissionUncertainException : IOException("Сервер не подтвердил результат. Проверьте Отправленные перед повтором.")

class WebProfile(private val json: JSONObject) {
    fun model(operation: String): String = json.getJSONObject("models").getString(operation)
    fun action(operation: String): String = json.getJSONObject("actions").getString(operation)
    fun category(name: String): String = json.getJSONObject("tabs").getString(name)
    fun imageHosts(): Set<String> = json.optJSONArray("imageHosts")?.let { values ->
        (0 until values.length()).map { values.getString(it) }.toSet()
    } ?: emptySet()
    fun value(name: String): String = json.getString(name)
    fun sessionScript(context: Context): String {
        val source = json.optJSONObject("sessionConfig") ?: JSONObject()
        val config = JSONObject().put("elementId", source.optString("elementId")).put("globalName", source.optString("globalName"))
        return "window.yamailConfigSource = $config;\n" + context.assets.open("mail-session.js").bufferedReader().use { it.readText() }
    }
    companion object {
        fun load(context: Context) = WebProfile(context.assets.open("mail-profile.json").bufferedReader().use { JSONObject(it.readText()) })
    }
}

interface MailTransport {
    val cookies: String
    fun post(path: String, json: JSONObject): JSONObject
    fun form(path: String, fields: Map<String, String>): JSONObject
    fun form(path: String, fields: List<Pair<String, String>>): JSONObject {
        require(fields.map { it.first }.distinct().size == fields.size) { "Повторяющиеся поля формы не поддерживаются транспортом" }
        return form(path, fields.toMap())
    }
    fun download(path: String): ByteArray
    fun upload(path: String, name: String, type: String, bytes: ByteArray): JSONObject = throw WebMailException("Загрузка вложений недоступна")
    fun validated(uid: String) {}
}

object MailWebOrigin {
    const val BASE = "https://mail.yandex.ru"
    const val INBOX = "$BASE/touch/"
    val LOGIN = "https://passport.yandex.ru/auth?retpath=" + URLEncoder.encode(INBOX, "UTF-8")
    fun isMail(url: String): Boolean = try {
        val uri = URI(url)
        uri.scheme == "https" && uri.host == "mail.yandex.ru" && uri.port in listOf(-1, 443) && uri.rawUserInfo == null
    } catch (_: java.net.URISyntaxException) { false }
    fun relative(path: String): String {
        require(path.startsWith('/') && !path.startsWith("//") && isMail(BASE + path)) { "Недопустимый адрес почтового запроса" }
        return BASE + path
    }
    fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}

class BrowserMailTransport(private val account: MailAccount, private val storage: MailStorage,
                           private val connect: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection }) : MailTransport {
    override var cookies: String = account.cookies
        private set

    override fun validated(uid: String) { storage.refreshCookies(account.id, uid, cookies) }
    override fun post(path: String, json: JSONObject): JSONObject = requestJson(path, json.toString().toByteArray(Charsets.UTF_8), "application/json")
    override fun form(path: String, fields: Map<String, String>): JSONObject = form(path, fields.toList())
    override fun form(path: String, fields: List<Pair<String, String>>): JSONObject = requestJson(path,
        fields.joinToString("&") { (key, value) -> MailWebOrigin.encode(key) + "=" + MailWebOrigin.encode(value) }.toByteArray(Charsets.UTF_8), "application/x-www-form-urlencoded")
    override fun download(path: String): ByteArray = request(path, null, "", 20 * 1024 * 1024)
    override fun upload(path: String, name: String, type: String, bytes: ByteArray): JSONObject {
        val boundary = "YaMail" + java.util.UUID.randomUUID().toString().replace("-", "")
        val safeName = name.replace(Regex("[\\r\\n\"\\\\]"), "_")
        val safeType = type.takeIf { it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+")) } ?: "application/octet-stream"
        val content = ByteArrayOutputStream().apply {
            write(("--$boundary\r\nContent-Disposition: form-data; name=\"Filename\"\r\n\r\n$safeName\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"attachment\"; filename=\"$safeName\"\r\nContent-Type: $safeType\r\n\r\n").toByteArray(Charsets.UTF_8))
            write(bytes); write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()
        return requestJson(path, content, "multipart/form-data; boundary=$boundary")
    }

    private fun requestJson(path: String, bytes: ByteArray, type: String): JSONObject {
        val response = request(path, bytes, type, 8 * 1024 * 1024).toString(Charsets.UTF_8)
        return try { JSONObject(response) } catch (_: org.json.JSONException) { throw WebMailException("Веб-почта вернула неожиданный ответ. Повторите вход.") }
    }

    private fun request(path: String, bytes: ByteArray?, type: String, limit: Int): ByteArray {
        var url = URL(MailWebOrigin.relative(path))
        val attachment = bytes == null && url.path.startsWith("/message_part/")
        for (redirects in 0..3) {
            val mailOrigin = MailWebOrigin.isMail(url.toString())
            val connection = connect(url)
            try {
                connection.instanceFollowRedirects = false; connection.connectTimeout = 15000; connection.readTimeout = 25000
                require(!cookies.contains('\r') && !cookies.contains('\n'))
                // Signed attachment URLs authenticate themselves. Never forward the
                // mailbox session to the attachment host (or accept its cookies).
                if (mailOrigin) connection.setRequestProperty("Cookie", cookies)
                connection.setRequestProperty("Origin", MailWebOrigin.BASE)
                connection.setRequestProperty("Referer", MailWebOrigin.INBOX)
                connection.setRequestProperty("Accept", "application/json, */*")
                if (account.userAgent.isNotBlank()) connection.setRequestProperty("User-Agent", account.userAgent)
                if (bytes != null) {
                    connection.requestMethod = "POST"; connection.doOutput = true
                    connection.setRequestProperty("Content-Type", if (type.startsWith("multipart/")) type else "$type; charset=utf-8")
                    connection.setFixedLengthStreamingMode(bytes.size); connection.outputStream.use { it.write(bytes) }
                }
                val status = connection.responseCode
                if (mailOrigin) {
                    val renewed = connection.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten()
                    cookies = mergeCookies(cookies, renewed)
                }
                if (status in listOf(301, 302, 303, 307, 308)) {
                    val target = attachmentRedirect(url, connection.getHeaderField("Location"))
                    if (!attachment || target == null) throw WebSessionRequiredException()
                    if (redirects == 3) throw WebMailException("Слишком много перенаправлений при загрузке вложения")
                    url = target
                    continue
                }
                if (status in listOf(401, 403)) {
                    if (mailOrigin) throw WebSessionRequiredException()
                    throw WebMailException("Сервер отклонил загрузку вложения (HTTP $status)")
                }
                if (status != 200) throw WebMailException("Веб-почта временно недоступна (HTTP $status)")
                return connection.inputStream.use { stream ->
                    val result = ByteArrayOutputStream()
                    val buffer = ByteArray(16384)
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (result.size() + count > limit) throw WebMailException("Ответ или вложение превышает допустимый размер")
                        result.write(buffer, 0, count)
                    }
                    result.toByteArray()
                }
            } finally { connection.disconnect() }
        }
        throw WebMailException("Не удалось загрузить вложение")
    }

    companion object {
        internal fun attachmentRedirect(source: URL, location: String?): URL? {
            if (location.isNullOrBlank()) return null
            return try {
                val target = source.toURI().resolve(location)
                if (target.scheme != "https" || target.rawUserInfo != null || target.port !in listOf(-1, 443) || target.rawFragment != null ||
                    target.path.orEmpty().split('/').any { it == "." || it == ".." }) null
                else if ((target.host == "webattach.mail.yandex.net" && target.path.startsWith("/message_part_real/")) ||
                    (target.host == "mail.yandex.ru" && target.path.startsWith("/message_part/"))) target.toURL() else null
            } catch (_: Exception) { null }
        }

        internal fun mergeCookies(previous: String, headers: List<String>): String {
            val values = linkedMapOf<String, String>()
            previous.split(';').forEach { item ->
                val pair = item.trim().split('=', limit = 2)
                if (pair.size == 2) values[pair[0]] = pair[1]
            }
            for (header in headers) for (cookie in HttpCookie.parse(header)) {
                val domain = cookie.domain?.trimStart('.')
                if (domain != null && !("mail.yandex.ru" == domain || "mail.yandex.ru".endsWith(".$domain"))) continue
                if (cookie.path != null && !"/".startsWith(cookie.path)) continue
                if (cookie.maxAge == 0L) values.remove(cookie.name) else values[cookie.name] = cookie.value
            }
            return values.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
    }
}
