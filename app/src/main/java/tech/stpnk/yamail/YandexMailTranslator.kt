package tech.stpnk.yamail

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

internal data class TranslationReply(val status: Int, val json: JSONObject)
internal fun interface TranslationTransport {
    fun post(url: String, body: String): TranslationReply
    fun get(url: String): TranslationReply = throw MailTranslationException("Список языков недоступен")
}

/** Uses its own anonymous session; never reads the sign-in WebView or MailStorage. */
internal class AnonymousTranslationTransport(
    private val execute: (Request) -> Response = { client.newCall(it).execute() }
) : TranslationTransport {
    companion object {
        private val client = OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS).build()
    }
    override fun post(url: String, body: String) = request(url, body)
    override fun get(url: String) = request(url, null)
    private fun request(url: String, body: String?): TranslationReply {
        val uri = java.net.URI(url)
        require(uri.scheme == "https" && uri.rawUserInfo == null && uri.port in listOf(-1, 443) &&
            ((body != null && uri.host == "translate.yandex.ru" && uri.path == "/props/api/v1.0/sessions") ||
                (uri.host == "translate.yandex.net" && uri.path == if (body == null) "/api/v1/tr.json/getLangs" else "/api/v1/tr.json/translate")))
        val request = Request.Builder().url(url)
            .header("Origin", "https://translate.yandex.ru")
            .header("Referer", "https://translate.yandex.ru/")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
            .header("Accept", "application/json").header("Cache-Control", "no-store")
            .apply { if (body != null) post(body.toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType())) }
            .build()
        // Unlike the desktop JDK URLConnection, this transport sends Origin unchanged.
        // Both the anonymous session and its translation calls use the same HTTP stack.
        execute(request).use { response ->
            val raw = response.body?.byteStream()?.use { input ->
                val output = ByteArrayOutputStream(); val buffer = ByteArray(16384)
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    if (output.size() + count > 1024 * 1024) throw MailTranslationException("Ответ переводчика слишком большой")
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }.orEmpty()
            val json = try { JSONObject(raw) } catch (_: org.json.JSONException) { JSONObject() }
            return TranslationReply(response.code, json)
        }
    }
}

internal class YandexMailTranslator(
    private val transport: TranslationTransport = AnonymousTranslationTransport(),
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) : MailTranslator {
    private data class Session(val id: String, val expires: Long)
    private var session: Session? = null
    private var requestCounter = 0L
    private class SessionRejected : Exception()
    companion object {
        private const val SESSION = "https://translate.yandex.ru/props/api/v1.0/sessions?srv=tr-text"
        private const val API = "https://translate.yandex.net/api/v1/tr.json/translate"
        fun validLanguage(code: String) = code.matches(Regex("[a-z]{2,3}(?:-[a-zA-Z]{2,8})?"))
        private fun form(values: List<Pair<String, String>>) = values.joinToString("&") {
            URLEncoder.encode(it.first, "UTF-8") + "=" + URLEncoder.encode(it.second, "UTF-8")
        }
    }
    fun languages(): List<TranslationLanguage> {
        val response = transport.get("https://translate.yandex.net/api/v1/tr.json/getLangs?ui=ru&srv=tr-text")
        if (response.status != 200) throw MailTranslationException("Не удалось получить языки перевода (HTTP ${response.status})")
        val values = response.json.optJSONObject("langs") ?: throw MailTranslationException("Список языков перевода пуст")
        return values.keys().asSequence().filter(::validLanguage).mapNotNull { code ->
            values.optString(code).takeIf { it.isNotBlank() }?.let { TranslationLanguage(code, it) }
        }.sortedBy { it.name.lowercase(java.util.Locale("ru")) }.toList().also {
            if (it.isEmpty()) throw MailTranslationException("Список языков перевода пуст")
        }
    }
    @Synchronized override fun translate(body: MailBody, source: String, target: String): MailTranslation {
        require(source == "auto" || validLanguage(source)) { "Выберите исходный язык" }
        require(validLanguage(target)) { "Выберите язык перевода" }
        val plan = MailTranslationPlan(body)
        val translated = mutableListOf<String>(); var detected = source
        var index = 0
        while (index < plan.texts.size) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val batch = mutableListOf<String>(); var length = 0
            while (index < plan.texts.size && batch.size < 20 && length + plan.texts[index].length <= MailTranslationPlan.PART_LIMIT) {
                val value = plan.texts[index++]; batch.add(value); length += value.length
            }
            val result = translateBatch(batch, source, target)
            if (detected == "auto") detected = result.optString("lang").removeSuffix("-$target").takeIf(::validLanguage) ?: "auto"
            val values = result.optJSONArray("text") ?: throw MailTranslationException("Яндекс не вернул текст перевода")
            if (values.length() != batch.size) throw MailTranslationException("Получен неполный перевод. Оригинал сохранён.")
            for (position in 0 until values.length()) {
                val value = values.opt(position) as? String
                if (value.isNullOrBlank()) throw MailTranslationException("Получен пустой фрагмент перевода. Оригинал сохранён.")
                translated.add(value)
            }
        }
        return MailTranslation(plan.finish(translated), detected, target)
    }
    private fun sessionId(): String {
        session?.takeIf { now() < it.expires }?.let { return it.id }
        val reply = transport.post(SESSION, "")
        if (reply.status !in 200..299) throw MailTranslationException("Не удалось подключиться к переводчику Яндекса (HTTP ${reply.status})")
        val data = reply.json.optJSONObject("session") ?: throw MailTranslationException("Яндекс не вернул сессию перевода")
        val id = data.optString("id"); val maxAge = data.optLong("maxAge")
        if (id.isBlank() || id.length > 4096 || id.any(Char::isISOControl) || maxAge <= 0)
            throw MailTranslationException("Яндекс не вернул действующую сессию перевода")
        session = Session(id, now() + (minOf(maxAge, 24 * 60 * 60L) - 60).coerceAtLeast(0) * 1000)
        return id
    }
    private fun translateBatch(text: List<String>, source: String, target: String): JSONObject {
        repeat(2) { attempt ->
            try {
                val query = mutableListOf("id" to "${sessionId()}-${requestCounter++}-0", "srv" to "tr-text", "target_lang" to target,
                    "reason" to "paste", "format" to "text", "strategy" to "0", "ajax" to "1")
                if (source != "auto") query.add("source_lang" to source)
                val reply = transport.post("$API?${form(query)}", form(text.map { "text" to it } + ("options" to "4")))
                val code = reply.json.optInt("code", reply.status)
                if (reply.status == 403 || code in listOf(405, 406)) throw SessionRejected()
                if (reply.status == 429 || code == 429) throw MailTranslationException("Слишком много запросов перевода. Повторите позже.")
                if (reply.status !in 200..299 || code != 200)
                    throw MailTranslationException("Не удалось перевести письмо (HTTP ${reply.status}, код $code)")
                return reply.json
            } catch (_: SessionRejected) {
                session = null
                if (attempt == 1) throw MailTranslationException("Яндекс отклонил сессию перевода. Повторите позже.")
            }
        }
        throw MailTranslationException("Не удалось перевести письмо")
    }
}
