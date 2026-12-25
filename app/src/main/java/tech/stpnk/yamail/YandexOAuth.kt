package tech.stpnk.yamail

import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

data class OAuthAttempt(val clientId: String, val email: String, val verifier: String,
                        val state: String, val createdAt: Long) {
    fun isCurrent(clientId: String, now: Long = System.currentTimeMillis()): Boolean =
        this.clientId == clientId && now >= createdAt && now - createdAt < 30 * 60 * 1000L
    override fun toString() = "OAuthAttempt(createdAt=$createdAt)"
}

object YandexOAuth {
    const val REDIRECT_URI = "https://oauth.yandex.ru/verification_code"
    private val random = SecureRandom()

    fun begin(clientId: String, email: String, now: Long = System.currentTimeMillis()): OAuthAttempt {
        require(clientId.matches(Regex("[A-Za-z0-9]{1,128}"))) { "Не настроен Client ID приложения" }
        require(email.contains('@')) { "Укажите полный адрес почты" }
        fun secret() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { random.nextBytes(it) })
        return OAuthAttempt(clientId, email, secret(), secret(), now)
    }

    internal fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    private fun form(parameters: Map<String, String>): String = parameters.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }

    fun authorizationUrl(attempt: OAuthAttempt): String = "https://oauth.yandex.ru/authorize?" + form(linkedMapOf(
        "response_type" to "code", "client_id" to attempt.clientId, "redirect_uri" to REDIRECT_URI,
        "login_hint" to attempt.email, "force_confirm" to "yes", "state" to attempt.state,
        "code_challenge" to challenge(attempt.verifier), "code_challenge_method" to "S256"))

    internal fun code(input: String, attempt: OAuthAttempt): String {
        val text = input.trim()
        require(text.length <= 8192) { "Слишком длинный код подтверждения" }
        val value = if (text.startsWith("https://", true)) {
            val uri = URI(text)
            require(uri.scheme.equals("https", true) && uri.host.equals("oauth.yandex.ru", true) &&
                uri.rawUserInfo == null && uri.port in listOf(-1, 443) && uri.rawPath == "/verification_code" && uri.rawFragment == null) {
                "Вставьте код с официальной страницы Яндекса"
            }
            val pairs = (uri.rawQuery ?: "").split('&').filter { it.isNotBlank() }.map { item ->
                val parts = item.split('=', limit = 2)
                URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts.getOrElse(1) { "" }, "UTF-8")
            }
            require(pairs.map { it.first }.distinct().size == pairs.size) { "Повторяющиеся параметры в адресе подтверждения" }
            val params = pairs.toMap()
            require(params["state"] == attempt.state) { "Код относится к другому входу. Начните заново." }
            params["code"] ?: throw IllegalArgumentException("В адресе нет кода. Скопируйте сам код со страницы Яндекса.")
        } else text
        require(value.matches(Regex("[A-Za-z0-9._~-]{4,2048}"))) { "Вставьте только одноразовый код подтверждения" }
        return value
    }

    internal fun tokenForm(attempt: OAuthAttempt, input: String): String = form(linkedMapOf(
        "grant_type" to "authorization_code", "client_id" to attempt.clientId,
        "code" to code(input, attempt), "code_verifier" to attempt.verifier))

    fun exchange(attempt: OAuthAttempt, input: String): MailAccount {
        require(attempt.isCurrent(BuildConfig.YANDEX_CLIENT_ID)) { "Время входа истекло. Начните заново." }
        val bytes = tokenForm(attempt, input).toByteArray(Charsets.UTF_8)
        val connection = URL("https://oauth.yandex.ru/token").openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "POST"; connection.doOutput = true; connection.instanceFollowRedirects = false
            connection.connectTimeout = 15000; connection.readTimeout = 25000
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val stream = if (status == 200) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                val result = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    check(result.length + count <= 128 * 1024) { "Неожиданный ответ Яндекса" }
                    result.append(buffer, 0, count)
                }
                result.toString()
            } ?: "{}"
            return tokenResponse(status, response, attempt.email)
        } finally { connection.disconnect() }
    }

    internal fun tokenResponse(status: Int, response: String, email: String, now: Long = System.currentTimeMillis()): MailAccount {
        val json = try { JSONObject(response) } catch (_: org.json.JSONException) {
            throw IllegalStateException("Яндекс вернул неожиданный ответ. Начните вход заново.")
        }
        if (status != 200 || json.has("error")) {
            val message = when (json.optString("error")) {
                "invalid_grant" -> "Код неверный, уже использован или истёк. Начните вход заново."
                "invalid_client", "unauthorized_client" -> "Яндекс не разрешил вход для этой регистрации приложения."
                "invalid_scope" -> "Права приложения изменились. Начните вход заново."
                else -> "Яндекс не подтвердил код. Проверьте соединение и начните вход заново."
            }
            throw IllegalStateException(message)
        }
        val token = json.optString("access_token")
        check(token.isNotBlank() && token.length <= 16384 && json.optString("token_type").equals("bearer", true)) {
            "В ответе Яндекса нет действительного OAuth-токена"
        }
        val seconds = json.optLong("expires_in", 0)
        check(seconds > 0) { "Яндекс не указал срок действия токена" }
        return MailAccount(UUID.randomUUID().toString(), email, token, true, now + seconds.coerceAtMost(315360000L) * 1000)
    }
}
