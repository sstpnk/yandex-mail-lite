package tech.stpnk.yamail

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object MailPresentation {
    private val locale = Locale("ru")
    private val months = listOf("янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")

    fun dayQuery(date: java.time.LocalDate) = "date-begin:$date date-end:$date"

    fun folderName(symbol: String, serverName: String): String = when (symbol.lowercase()) {
        "inbox" -> "Входящие"
        "sent" -> "Отправленные"
        "trash" -> "Удалённые"
        "spam" -> "Спам"
        "draft", "drafts" -> "Черновики"
        "outbox" -> "Исходящие"
        "template", "templates" -> "Шаблоны"
        "archive" -> "Архив"
        else -> serverName
    }

    fun group(time: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        if (time <= 0) return "Без даты"
        val date = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (date == today) return "Сегодня"
        if (date == today.minusDays(1)) return "Вчера"
        val month = date.format(DateTimeFormatter.ofPattern("LLLL", locale)).replaceFirstChar { it.titlecase(locale) }
        return month + if (date.year == today.year) "" else " ${date.year}"
    }

    fun date(time: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
        if (time <= 0) return ""
        val date = Instant.ofEpochMilli(time).atZone(zone)
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return if (date.toLocalDate() == today) date.format(DateTimeFormatter.ofPattern("HH:mm", locale))
        else "${date.dayOfMonth} ${months[date.monthValue - 1]}"
    }
}
