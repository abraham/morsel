package fyi.morsel.ui.plan

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.ui.theme.MorselTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanMealScheduleSectionTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun whenScheduleSection_spanStepperBoundsAndPresetsWork() {
        var uiState by mutableStateOf(
            PlanMealUiState(
                today = today,
                scheduleMode = PlanScheduleMode.SPAN,
                startDate = today,
                dayCount = 1
            )
        )
        var nextDaysRequested: Int? = null
        var datePickerOpened = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    WhenScheduleSection(
                        uiState = uiState,
                        locale = Locale.US,
                        onModeChange = { uiState = uiState.copy(scheduleMode = it) },
                        onOpenDatePicker = { datePickerOpened = true },
                        onDayCountChange = { uiState = uiState.copy(dayCount = it) },
                        onSelectTodayPreset = { uiState = uiState.copy(startDate = today, dayCount = 1) },
                        onSelectTomorrowPreset = {
                            uiState = uiState.copy(startDate = today.plusDays(1), dayCount = 1)
                        },
                        onSelectNextDaysPreset = {
                            nextDaysRequested = it
                            uiState = uiState.copy(dayCount = it)
                        },
                        onToggleWeekday = {},
                        onSelectMonFriPreset = {},
                        onWeekCountChange = {}
                    )
                }
            }
        }

        // At dayCount == 1, decrement is disabled and increment increases to 2.
        composeRule.onNodeWithContentDescription("Decrease number of days").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Increase number of days").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(2, uiState.dayCount)

        // At MAX_BATCH_DATES, increment is disabled.
        composeRule.runOnIdle {
            uiState = uiState.copy(dayCount = PlannedEntryScheduleCalculator.MAX_BATCH_DATES)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Increase number of days").assertIsNotEnabled()

        composeRule.onNodeWithText("Next 3 days").performClick()
        assertEquals(3, nextDaysRequested)

        composeRule.onNodeWithContentDescription("Change date:", substring = true).performClick()
        assertTrue(datePickerOpened)
    }

    @Test
    fun whenScheduleSection_weekdaysSingleDayAndEditDateInvokeCallbacks() {
        var uiState by mutableStateOf(
            PlanMealUiState(
                today = today,
                scheduleMode = PlanScheduleMode.WEEKDAYS,
                startDate = today,
                selectedWeekdays = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY),
                weekCount = 1
            )
        )
        var toggledDay: DayOfWeek? = null
        var monFriPressed = false
        var selectedWeeks: Int? = null
        var editDatePickerOpened = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        WhenScheduleSection(
                            uiState = uiState,
                            locale = Locale.US,
                            onModeChange = { uiState = uiState.copy(scheduleMode = it) },
                            onOpenDatePicker = {},
                            onDayCountChange = {},
                            onSelectTodayPreset = {},
                            onSelectTomorrowPreset = {},
                            onSelectNextDaysPreset = {},
                            onToggleWeekday = { toggledDay = it },
                            onSelectMonFriPreset = { monFriPressed = true },
                            onWeekCountChange = {
                                selectedWeeks = it
                                uiState = uiState.copy(weekCount = it)
                            }
                        )
                        EditSingleDateSection(
                            date = today.plusDays(2),
                            today = today,
                            locale = Locale.US,
                            enabled = true,
                            onOpenDatePicker = { editDatePickerOpened = true }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Friday").performScrollTo().performClick()
        assertEquals(DayOfWeek.FRIDAY, toggledDay)

        composeRule.onNodeWithText("Mon–Fri").performScrollTo().performClick()
        assertTrue(monFriPressed)

        composeRule.onNodeWithText("2 weeks").performScrollTo().performClick()
        assertEquals(2, selectedWeeks)

        composeRule.onNodeWithText("Single day").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(PlanScheduleMode.SINGLE_DAY, uiState.scheduleMode)

        composeRule.onNodeWithText("Date").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            "Change date: ${formatPlanDateWithWeekday(today.plusDays(2), today, Locale.US)}"
        ).performScrollTo().performClick()
        assertTrue(editDatePickerOpened)
    }

    @Test
    fun schedulePreviewBannerAndDateFormatters_coverEmptySingleRangeAndCrossYear() {
        var resolvedDates by mutableStateOf<List<LocalDate>>(emptyList())

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    SchedulePreviewBanner(
                        slot = EntrySlot.BREAKFAST,
                        resolvedDates = resolvedDates,
                        today = today,
                        locale = Locale.US
                    )
                }
            }
        }

        composeRule.onNodeWithText("Select at least one day to schedule this meal.").assertIsDisplayed()

        composeRule.runOnIdle { resolvedDates = listOf(today) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("1 breakfast ·", substring = true).assertIsDisplayed()

        composeRule.runOnIdle { resolvedDates = listOf(today, today.plusDays(1), today.plusDays(2)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("3 breakfasts ·", substring = true).assertIsDisplayed()

        val sameYear = formatPlanShortDate(today, today, Locale.US)
        val nextYear = formatPlanShortDate(LocalDate.of(2027, 1, 5), today, Locale.US)
        assertFalse(sameYear.contains("2026"))
        assertTrue(nextYear.contains("2027"))
    }
}
