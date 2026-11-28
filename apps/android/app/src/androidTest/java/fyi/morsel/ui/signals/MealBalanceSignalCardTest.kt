package fyi.morsel.ui.signals

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.balance.PlateSection
import fyi.morsel.data.signals.MealBalanceSignal
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.MorselTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealBalanceSignalCardTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun mealBalanceCard_rendersEmptyStateAndPopulatedPatternNotes() {
        var infoClicks = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column {
                    MealBalanceCard(
                        signal = null,
                        locale = Locale.US,
                        onInfoClick = { infoClicks += 1 }
                    )
                    MealBalanceCard(
                        signal = MealBalanceSignal(
                            activeFoodDays = 7,
                            balancedDays = 5,
                            mainMealsEvaluated = 18,
                            balancedMainMeals = 12,
                            balancedMealsPercent = 67,
                            avgVegShare = 0.35f,
                            avgFruitShare = 0.15f,
                            avgWholeGrainShare = 0.25f,
                            avgProteinShare = 0.25f,
                            mostOftenMissingSection = PlateSection.WHOLE_GRAINS,
                            mostOftenMissingSlot = EntrySlot.LUNCH,
                            strongestSlot = EntrySlot.DINNER,
                            strongestSlotPercent = 85
                        ),
                        locale = Locale.US,
                        onInfoClick = { infoClicks += 1 }
                    )
                }
            }
        }

        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(R.string.signals_meal_balance_empty)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_meal_balance_meals_share, 67, 12, 18))
            .assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(R.string.signals_meal_balance_mix_legend, 35, 15, 25, 25))
            .assertIsDisplayed()
        composeRule.onNodeWithText(
            activity.getString(
                R.string.signals_meal_balance_missing_at_slot,
                activity.getString(R.string.meal_balance_sheet_section_whole_grains),
                activity.getString(EntrySlot.LUNCH.labelRes()).lowercase(Locale.US)
            )
        ).assertIsDisplayed()

        val title = activity.getString(R.string.signals_meal_balance_title)
        composeRule.onAllNodesWithContentDescription(activity.getString(R.string.signals_card_info_cd, title))
            .assertCountEquals(2)
        assertEquals(0, infoClicks)
    }

    @Test
    fun mealBalanceCard_triggersInfoCallbackAndShowsStrongestSlot() {
        var infoClicks = 0
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MealBalanceCard(
                    signal = MealBalanceSignal(
                        activeFoodDays = 5,
                        balancedDays = 4,
                        mainMealsEvaluated = 12,
                        balancedMainMeals = 10,
                        balancedMealsPercent = 83,
                        avgVegShare = 0.30f,
                        avgFruitShare = 0.20f,
                        avgWholeGrainShare = 0.25f,
                        avgProteinShare = 0.25f,
                        mostOftenMissingSection = null,
                        mostOftenMissingSlot = null,
                        strongestSlot = EntrySlot.DINNER,
                        strongestSlotPercent = 90
                    ),
                    locale = Locale.US,
                    onInfoClick = { infoClicks += 1 }
                )
            }
        }

        val activity = composeRule.activity
        val title = activity.getString(R.string.signals_meal_balance_title)
        composeRule.onNodeWithText(
            activity.getString(
                R.string.signals_meal_balance_strongest_slot,
                activity.getString(EntrySlot.DINNER.labelRes()),
                90
            )
        ).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(activity.getString(R.string.signals_card_info_cd, title))
            .performClick()
        assertEquals(1, infoClicks)
    }
}
