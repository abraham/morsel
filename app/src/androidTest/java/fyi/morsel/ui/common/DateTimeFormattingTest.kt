package fyi.morsel.ui.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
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
}
