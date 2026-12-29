package tech.stpnk.yamail

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.io.IOException

data class TranslationLanguage(val code: String, val name: String)
data class MailTranslation(val body: MailBody, val source: String, val target: String)
interface MailTranslator {
    fun translate(body: MailBody, source: String, target: String): MailTranslation
}
class MailTranslationException(message: String) : IOException(message)

/** Local DOM processing only: URLs, styles, scripts and attachments are not sent for translation. */
internal class MailTranslationPlan(private val original: MailBody) {
    companion object {
        // The anonymous endpoint rejects larger packets even for modest HTML letters.
        const val PART_LIMIT = 400
        const val TEXT_LIMIT = 60_000
        private val ignored = setOf("script", "style", "noscript", "template", "svg", "math", "code", "pre")
    }
    private data class Part(val index: Int, val prefix: String, val suffix: String)
    private data class Section(val parts: List<Part>, val apply: (String) -> Unit)
    private val sections = mutableListOf<Section>()
    val texts = mutableListOf<String>()
    private var subject = original.summary.subject
    private var text = original.text
    private val document = original.html?.let {
        if (it.length > 1024 * 1024) throw MailTranslationException("HTML-письмо слишком большое для перевода")
        Jsoup.parseBodyFragment(it).apply { outputSettings().prettyPrint(false) }
    }
    init {
        add(subject) { subject = it }
        if (document == null) add(text) { text = it } else {
            val pending = ArrayDeque<Node>(); pending.add(document.body())
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                if (node is Element && node.normalName() in ignored) continue
                if (node is TextNode) add(node.wholeText) { node.text(it) }
                else for (index in node.childNodeSize() - 1 downTo 0) pending.add(node.childNode(index))
            }
        }
        if (texts.isEmpty()) throw MailTranslationException("В письме нет текста для перевода")
        if (texts.size > 500 || texts.sumOf { it.length } > TEXT_LIMIT)
            throw MailTranslationException("Для перевода доступно до 60 тысяч знаков в одном письме")
    }
    private fun space(char: Char) = char.isWhitespace() || char == '\u00a0'
    private fun add(value: String, apply: (String) -> Unit) {
        if (value.isBlank()) return
        val parts = mutableListOf<Part>(); var start = 0
        while (start < value.length) {
            var end = minOf(start + PART_LIMIT, value.length)
            if (end < value.length) {
                if (value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
                val boundary = (end - 1 downTo start + PART_LIMIT / 2).firstOrNull { space(value[it]) }
                if (boundary != null) end = boundary + 1
            }
            val chunk = value.substring(start, end)
            val first = chunk.indexOfFirst { !space(it) }
            if (first < 0) {
                parts.add(Part(-1, chunk, ""))
            } else {
                val last = chunk.indexOfLast { !space(it) }
                parts.add(Part(texts.size, chunk.substring(0, first), chunk.substring(last + 1)))
                texts.add(chunk.substring(first, last + 1))
            }
            start = end
        }
        sections.add(Section(parts, apply))
    }
    fun finish(translated: List<String>): MailBody {
        if (translated.size != texts.size) throw MailTranslationException("Получен неполный перевод. Оригинал сохранён.")
        for (section in sections) section.apply(section.parts.joinToString("") {
            it.prefix + (if (it.index < 0) "" else translated[it.index]) + it.suffix
        })
        return original.copy(summary = original.summary.copy(subject = subject), html = document?.body()?.html(), text = document?.body()?.wholeText() ?: text)
    }
}
