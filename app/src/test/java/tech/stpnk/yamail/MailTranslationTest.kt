package tech.stpnk.yamail

import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import java.net.URI
import java.net.URLDecoder

class MailTranslationTest {
    private fun letter(html: String? = null, text: String = "Hello world", subject: String = "Subject") = MailBody(
        MailSummary(MailRef("in", "message", "account-a"), "Sender", subject, 1, false, false, false),
        "to@example.invalid", "cc@example.invalid", text, html, listOf(MailAttachment(0, "file.pdf", "application/pdf", 3, "1.1")), "message-id")
    private fun fields(value: String): List<Pair<String, String>> = if (value.isBlank()) emptyList() else value.split('&').map {
        val pair = it.split('=', limit = 2)
        URLDecoder.decode(pair[0], "UTF-8") to URLDecoder.decode(pair.getOrElse(1) { "" }, "UTF-8")
    }
    private class Transport : TranslationTransport {
        val calls = mutableListOf<Pair<String, String>>()
        var sessions = 0
        var rejected = 0
        var rejectAlways = false
        var code = 200
        var missingPart = false
        var blankPart = false
        override fun post(url: String, body: String): TranslationReply {
            calls.add(url to body)
            if (URI(url).host == "translate.yandex.ru") {
                sessions++
                return TranslationReply(200, JSONObject().put("session", JSONObject().put("id", "fresh-session-$sessions").put("maxAge", 3600)))
            }
            if (rejected > 0 || rejectAlways) {
                rejected--; return TranslationReply(403, JSONObject().put("code", 405))
            }
            if (code != 200) return TranslationReply(code, JSONObject().put("code", code))
            val texts = body.split('&').map { it.split('=', limit = 2) }.filter { it[0] == "text" }.map { URLDecoder.decode(it[1], "UTF-8") }
            return TranslationReply(200, JSONObject().put("code", 200).put("lang", "en-ru").put("text", JSONArray().apply {
                texts.forEachIndexed { index, text -> if (!missingPart || index != 0) put(if (blankPart) "" else "T:$text") }
            }))
        }
    }
    @Test fun htmlTranslationPreservesMarkupUrlsAndMessageMetadata() {
        val html = "<style>.notice{color:red}</style><p>Hello <b>world</b>!</p><a href='https://example.invalid/original?q=one'>Open</a>" +
            "<img src='https://images.example.invalid/photo' alt='Original alt'><script>private_script_value</script><pre>private_code_value</pre>"
        val original = letter(html)
        val plan = MailTranslationPlan(original)
        assertFalse(plan.texts.any { it.contains("color:red") || it.contains("private_") || it.contains("https://") })
        val translated = plan.finish(plan.texts.map { "T:$it" })
        val doc = Jsoup.parse(translated.html!!)
        assertEquals("T:world", doc.selectFirst("b")!!.text())
        assertTrue(doc.selectFirst("p")!!.wholeText().contains("T:Hello T:world"))
        assertEquals("https://example.invalid/original?q=one", doc.selectFirst("a")!!.attr("href"))
        assertEquals("https://images.example.invalid/photo", doc.selectFirst("img")!!.attr("src"))
        assertEquals("Original alt", doc.selectFirst("img")!!.attr("alt"))
        assertEquals(original.summary.ref, translated.summary.ref); assertEquals(original.attachments, translated.attachments)
        assertEquals(original.to, translated.to); assertEquals(original.cc, translated.cc); assertEquals(original.messageId, translated.messageId)
        assertEquals(html, original.html); assertEquals("Subject", original.summary.subject)
    }
    @Test fun translatedTextCannotIntroduceNewHtmlTags() {
        val plan = MailTranslationPlan(letter("<p>Text</p>", subject = ""))
        val result = plan.finish(listOf("<script>new_script</script> & text"))
        val doc = Jsoup.parse(result.html!!)
        assertEquals(0, doc.select("script").size)
        assertEquals("<script>new_script</script> & text", doc.selectFirst("p")!!.text())
    }
    @Test fun longUnicodeTextIsSplitWithoutLosingWhitespaceOrSurrogatePairs() {
        val source = "  " + "Hello 😀 world\n".repeat(900) + "\u00a0\n"
        val plan = MailTranslationPlan(letter(text = source, subject = ""))
        assertTrue(plan.texts.size > 1); assertTrue(plan.texts.all { it.length <= MailTranslationPlan.PART_LIMIT })
        assertTrue(plan.texts.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
        assertEquals(source, plan.finish(plan.texts).text)
    }
    @Test fun largeOrEmptyLettersAreNotTruncatedSilently() {
        for (body in listOf(letter(text = "x".repeat(60_001), subject = ""), letter(html = "x".repeat(1024 * 1024 + 1)), letter(text = "", subject = ""))) {
            try { MailTranslationPlan(body); fail() } catch (_: MailTranslationException) { }
        }
    }
    @Test fun partialResponseCannotReplaceTheOriginalLetter() {
        val original = letter("<p>Hello</p>")
        val plan = MailTranslationPlan(original)
        try { plan.finish(listOf("Incomplete")); fail() } catch (_: MailTranslationException) { }
        assertEquals("<p>Hello</p>", original.html)
    }
    @Test fun anonymousRequestsContainOnlyTextFragmentsAndNoMailMetadata() {
        val transport = Transport()
        val original = letter("<a href='https://private.example.invalid/link'>Hello</a><img src='https://private.example.invalid/image'>")
        val result = YandexMailTranslator(transport).translate(original, "auto", "ru")
        assertEquals("en", result.source); assertEquals("ru", result.target)
        val request = transport.calls.last()
        val query = fields(URI(request.first).rawQuery).toMap()
        assertEquals("text", query["format"]); assertEquals("tr-text", query["srv"]); assertEquals("ru", query["target_lang"])
        assertFalse(query.containsKey("source_lang")); assertFalse(query.containsKey("text"))
        val texts = fields(request.second).filter { it.first == "text" }.map { it.second }
        assertEquals(listOf("Subject", "Hello"), texts)
        assertFalse(request.second.contains("example.invalid")); assertFalse(request.second.contains("private"))
    }
    @Test fun explicitSourceLanguageAndSmallBatchesArePreserved() {
        val transport = Transport()
        val html = (1..45).joinToString("") { "<p>Paragraph $it</p>" }
        YandexMailTranslator(transport).translate(letter(html), "en", "ru")
        val requests = transport.calls.filter { URI(it.first).host == "translate.yandex.net" }
        assertEquals(3, requests.size)
        assertTrue(requests.all { fields(URI(it.first).rawQuery).toMap()["source_lang"] == "en" })
        assertTrue(requests.all { fields(it.second).count { field -> field.first == "text" } <= 20 })
    }
    @Test fun longBatchesStayWithinTheCharacterLimit() {
        val transport = Transport()
        YandexMailTranslator(transport).translate(letter(text = "word ".repeat(2000)), "en", "ru")
        assertTrue(transport.calls.filter { URI(it.first).host == "translate.yandex.net" }.all {
            fields(it.second).filter { field -> field.first == "text" }.sumOf { field -> field.second.length } <= 400
        })
    }
    @Test fun expiredAnonymousSessionIsRenewedOnce() {
        val transport = Transport().apply { rejected = 1 }
        YandexMailTranslator(transport).translate(letter(), "en", "ru")
        assertEquals(2, transport.sessions)
        assertEquals(2, transport.calls.count { URI(it.first).host == "translate.yandex.net" })
    }
    @Test fun repeatedSessionRefusalHasABoundedRetry() {
        val transport = Transport().apply { rejectAlways = true }
        try { YandexMailTranslator(transport).translate(letter(), "en", "ru"); fail() } catch (_: MailTranslationException) { }
        assertEquals(2, transport.sessions)
        assertEquals(2, transport.calls.count { URI(it.first).host == "translate.yandex.net" })
    }
    @Test fun sessionIsReusedUntilItsExpiry() {
        var now = 0L; val transport = Transport(); val client = YandexMailTranslator(transport) { now }
        client.translate(letter(), "en", "ru"); client.translate(letter(), "en", "ru"); assertEquals(1, transport.sessions)
        now = 4_000_000; client.translate(letter(), "en", "ru"); assertEquals(2, transport.sessions)
    }
    @Test fun malformedTranslationAndRateLimitsDoNotReturnPartialContent() {
        for (transport in listOf(Transport().apply { missingPart = true }, Transport().apply { blankPart = true }, Transport().apply { code = 429 })) {
            val original = letter()
            try { YandexMailTranslator(transport).translate(original, "en", "ru"); fail() } catch (_: MailTranslationException) { }
            assertEquals("Hello world", original.text)
            assertEquals(1, transport.calls.count { URI(it.first).host == "translate.yandex.net" })
        }
    }
    @Test fun invalidLanguagesDoNotMakeAnyRequests() {
        val transport = Transport(); val client = YandexMailTranslator(transport)
        for ((source, target) in listOf("auto" to "auto", "en&cookie=secret" to "ru", "en" to "")) {
            try { client.translate(letter(), source, target); fail() } catch (_: IllegalArgumentException) { }
        }
        assertTrue(transport.calls.isEmpty())
    }
    @Test fun languagesComeFromTheTranslatorWithoutMailCredentialsOrSession() {
        val transport = object : TranslationTransport {
            override fun post(url: String, body: String): TranslationReply = error("No session or translation request")
            override fun get(url: String): TranslationReply {
                assertEquals("https://translate.yandex.net/api/v1/tr.json/getLangs?ui=ru&srv=tr-text", url)
                return TranslationReply(200, JSONObject().put("langs", JSONObject().put("ru", "Русский").put("en", "Английский").put("bad&key", "Invalid")))
            }
        }
        assertEquals(listOf("en", "ru"), YandexMailTranslator(transport).languages().map { it.code })
    }
}
