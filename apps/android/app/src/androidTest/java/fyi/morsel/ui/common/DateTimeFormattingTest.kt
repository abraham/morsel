package fyi.morsel.ui.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DateTimeFormattingTest {
    private val nov17 = LocalDate.of(2026, 11, 17)

    @Test
    fun formatDay_usesLocalePreferredFieldOrder() {
        assertEquals("Tue, Nov 17", DateTimeFormatting.formatDay(nov17, includeYear = false, locale = Locale.US))
        assertEquals("Tue, Nov 17, 2026", DateTimeFormatting.formatDay(nov17, includeYear = true, locale = Locale.US))

        // German puts the day before the month ("Di., 17. Nov."), unlike the old hardcoded US pattern.
        val german = DateTimeFormatting.formatDay(nov17, includeYear = false, locale = Locale.GERMANY)
        assertTrue(german, german.indexOf("17") < german.indexOf("Nov"))
    }

    @Test
    fun formatMonthYearAndWeekRange_respectLocaleAndYearInclusion() {
        val nov2026 = YearMonth.of(2026, 11)
        assertEquals("November", DateTimeFormatting.formatMonthYear(nov2026, includeYear = false, locale = Locale.US))
        assertEquals(
            "November 2026",
            DateTimeFormatting.formatMonthYear(nov2026, includeYear = true, locale = Locale.US)
        )

        assertEquals(
            "Nov 15 – Nov 21",
            DateTimeFormatting.formatWeekRange(
                weekStart = LocalDate.of(2026, 11, 15),
                weekEnd = LocalDate.of(2026, 11, 21),
                currentYear = 2026,
                locale = Locale.US
            )
        )
        val crossYear = DateTimeFormatting.formatWeekRange(
            weekStart = LocalDate.of(2025, 12, 28),
            weekEnd = LocalDate.of(2026, 1, 3),
            currentYear = 2026,
            locale = Locale.US
        )
        assertTrue(crossYear, crossYear.contains("2025") && crossYear.contains("2026"))

        assertEquals(
            listOf(
                DayOfWeek.MONDAY,
                DayOfWeek.TUESDAY,
                DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY,
                DayOfWeek.FRIDAY,
                DayOfWeek.SATURDAY,
                DayOfWeek.SUNDAY
            ),
            DateTimeFormatting.orderedDaysOfWeek(DayOfWeek.MONDAY)
        )
    }
}
