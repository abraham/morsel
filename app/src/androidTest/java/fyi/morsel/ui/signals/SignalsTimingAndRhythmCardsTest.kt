package fyi.morsel.ui.signals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.signals.ConsistencyBand
import fyi.morsel.data.signals.DailyEatingWindowSignal
import fyi.morsel.data.signals.DrinkTimeOfDayDistribution
import fyi.morsel.data.signals.FoodDrinkCadenceSignal
import fyi.morsel.data.signals.LoggingRhythmSignal
import fyi.morsel.data.signals.MealSlotTimingSignal
import fyi.morsel.data.signals.MealTimingConsistencySignal
import fyi.morsel.data.signals.WeekdayWeekendDrift
import fyi.morsel.ui.theme.MorselTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignalsTimingAndRhythmCardsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun mealTimingAndEatingWindowCards_renderEmptyAndPopulatedStatesAndInfoActions() {
        var infoClicks = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column {
                    MealTimingConsistencyCard(
                        signal = MealTimingConsistencySignal(
                            overallScore = 88,
                            band = ConsistencyBand.VERY_CONSISTENT,
                            slots = listOf(
                                MealSlotTimingSignal(
                                    slot = EntrySlot.BREAKFAST,
                                    sampleDays = 6,
                                    medianMinuteOfDay = 8 * 60,
                                    madMinutes = 15,
                                    q1MinuteOfDay = 7 * 60 + 45,
                                    q3MinuteOfDay = 8 * 60 + 20,
                                    slotScore = 90
                                )
                            ),
                            weekdayWeekendDrift = WeekdayWeekendDrift(driftMinutes = 35, isSignificant = true)
                        ),
                        is24Hour = true,
                        locale = Locale.US,
                        onInfoClick = { infoClicks += 1 }
                    )
                    DailyEatingWindowCard(
                        signal = DailyEatingWindowSignal(
                            qualifyingDays = 10,
                            foodActiveDays = 12,
                            medianFirstFoodMinute = 8 * 60,
                            medianLastFoodMinute = 20 * 60,
                            medianWindowMinutes = 12 * 60,
                            medianOvernightGapMinutes = 12 * 60,
                            lateNightFoodDays = 2,
                            lateNightHour = 21
                        ),
                        is24Hour = true,
                        locale = Locale.US,
                        onInfoClick = { infoClicks += 1 }
                    )
                }
            }
        }

        val activity = composeRule.activity
        val timingTitle = activity.getString(R.string.signals_meal_timing_title)
        composeRule.onNodeWithText(timingTitle).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_meal_timing_drift_later, 35)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(activity.getString(R.string.signals_card_info_cd, timingTitle))
            .performClick()

        val windowTitle = activity.getString(R.string.signals_eating_window_title)
        composeRule.onNodeWithText(windowTitle).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(activity.getString(R.string.signals_card_info_cd, windowTitle))
            .performClick()

        assertEquals(2, infoClicks)
    }

    @Test
    fun rhythmAndCadenceCards_renderInsufficientAndPopulatedStates() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column {
                    LoggingRhythmCard(
                        signal = LoggingRhythmSignal(
                            activeDays = 12,
                            windowDays = 14,
                            activeDayPercent = 86,
                            currentRunDays = 5,
                            longestRunInWindowDays = 7,
                            longestGapDays = 2,
                            totalEntries = 36,
                            totalItems = 48,
                            avgEntriesPerActiveDay = 3.0f,
                            avgItemsPerActiveDay = 4.0f,
                            photoRatePercent = 65
                        ),
                        locale = Locale.US,
                        onInfoClick = {}
                    )
                    FoodDrinkCadenceCard(
                        signal = FoodDrinkCadenceSignal(
                            foodCount = 24,
                            drinkCount = 14,
                            daysWithDrinks = 10,
                            avgDrinksPerActiveDay = 1.4f,
                            medianDrinkSpacingMinutes = 180,
                            drinkTimeOfDay = DrinkTimeOfDayDistribution(
                                morningPercent = 50,
                                afternoonPercent = 30,
                                eveningPercent = 20
                            )
                        ),
                        locale = Locale.US,
                        onInfoClick = {}
                    )
                }
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.signals_rhythm_title)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_cadence_title)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_cadence_tod_legend, 50, 30, 20))
            .assertIsDisplayed()
    }
}
