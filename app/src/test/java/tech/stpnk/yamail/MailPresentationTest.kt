package tech.stpnk.yamail

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class MailPresentationTest {
    private val zone = ZoneId.of("Europe/Moscow")
    private val now = Instant.parse("2026-12-26T09:40:00Z").toEpochMilli()
    @Test fun calendarUsesInclusiveDocumentedDayRange() {
        assertEquals("date-begin:2026-12-25 date-end:2026-12-25", MailPresentation.dayQuery(java.time.LocalDate.of(2026, 12, 25)))
        assertEquals("date-begin:2028-02-29 date-end:2028-02-29", MailPresentation.dayQuery(java.time.LocalDate.of(2028, 2, 29)))
    }
    @Test fun currentDatesUseTodayAndYesterday() {
        assertEquals("Сегодня", MailPresentation.group(now, now, zone))
        assertEquals("Вчера", MailPresentation.group(now - 86_400_000, now, zone))
        assertEquals("12:40", MailPresentation.date(now, now, zone))
    }
    @Test fun monthHeadingsOmitCurrentYearAndIncludeOlderYears() {
        assertEquals("Ноябрь", MailPresentation.group(Instant.parse("2026-11-06T09:00:00Z").toEpochMilli(), now, zone))
        assertEquals("Ноябрь 2025", MailPresentation.group(Instant.parse("2025-11-06T09:00:00Z").toEpochMilli(), now, zone))
        assertEquals("6 ноя", MailPresentation.date(Instant.parse("2026-11-06T09:00:00Z").toEpochMilli(), now, zone))
    }
    @Test fun groupingUsesLocalCalendarDays() {
        val earlyMorning = Instant.parse("2026-12-25T22:00:00Z").toEpochMilli()
        assertEquals("Сегодня", MailPresentation.group(earlyMorning, now, zone))
    }
    @Test fun standardFoldersAreRussianAndCustomNamesArePreserved() {
        assertEquals("Входящие", MailPresentation.folderName("inbox", "Inbox"))
        assertEquals("Отправленные", MailPresentation.folderName("sent", "Sent"))
        assertEquals("Черновики", MailPresentation.folderName("draft", "Drafts"))
        assertEquals("Inbox project", MailPresentation.folderName("", "Inbox project"))
    }
    @Test fun missingDateDoesNotBecomeJanuary1970() {
        assertEquals("Без даты", MailPresentation.group(0, now, zone))
        assertEquals("", MailPresentation.date(0, now, zone))
    }
    @Test fun remoteImagesCannotUseForeignOriginsOrCredentials() {
        val hosts = setOf("images.example.invalid")
        assertTrue(MailImages.allowed("https://images.example.invalid/photo", hosts))
        for (url in listOf("http://images.example.invalid/photo", "https://images.example.invalid.evil.invalid/photo", "https://person@images.example.invalid/photo", "https://images.example.invalid:444/photo", "file:///photo"))
            assertFalse(MailImages.allowed(url, hosts))
    }
}
