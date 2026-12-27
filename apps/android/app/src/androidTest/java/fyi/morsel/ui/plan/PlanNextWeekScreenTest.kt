package fyi.morsel.ui.plan

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekPlanDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.ui.theme.MorselTheme
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanNextWeekScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun enableAccessibilityChecks() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun seededWeek_supportsInlineSlotEditRepeatSwapClearAndSaveWithAccessibilityChecks() {
        val mon = LocalDate.of(2026, 11, 30)
        val days = (0L..6L).map { offset ->
            val date = mon.plusDays(offset)
            val slots = EntrySlot.entries.associateWith { slot ->
                if (offset == 0L && slot == EntrySlot.BREAKFAST) {
                    WeekSlotDraft(
                        date = date,
                        slot = slot,
                        items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal")),
                        source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                    )
                } else {
                    WeekSlotDraft(date = date, slot = slot)
                }
            }
            WeekDayDraft(date = date, isEditable = true, slots = slots)
        }

        var uiState by mutableStateOf(
            PlanNextWeekUiState(
                isLoading = false,
                today = LocalDate.of(2026, 11, 26),
                firstDayOfWeek = DayOfWeek.MONDAY,
                currentWeekStart = LocalDate.of(2026, 11, 23),
                targetWeekStart = mon,
                draft = WeekPlanDraft(mon, 1, days),
                hasUnsavedChanges = true
            )
        )
        var savedTriggered = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                PlanNextWeekScreen(
                    uiState = uiState,
                    callbacks = PlanNextWeekCallbacks(
                        onSaveSlotEdits = { date, slot, items, time, repeatDates ->
                            val targets = repeatDates + date
                            val updatedDays = uiState.draft.days.map { day ->
                                if (day.date !in targets) {
                                    day
                                } else {
                                    day.copy(
                                        slots = day.slots + (
                                            slot to WeekSlotDraft(
                                                date = day.date,
                                                slot = slot,
                                                items = items,
                                                plannedTime = time,
                                                source = WeekSlotSeedSource.USER_EDITED
                                            )
                                            )
                                    )
                                }
                            }
                            uiState = uiState.copy(
                                draft = uiState.draft.copy(days = updatedDays),
                                hasManualEdits = true,
                                hasUnsavedChanges = true
                            )
                        },
                        onStartSwap = { date, slot ->
                            uiState = uiState.copy(swapOrigin = WeekSlotKey(date, slot))
                        },
                        onCompleteSwap = { targetDate, targetSlot ->
                            val origin = uiState.swapOrigin ?: return@PlanNextWeekCallbacks false
                            val originDraft = uiState.draft.days.first { it.date == origin.date }.slots[origin.slot]!!
                            val targetDraft = uiState.draft.days.first { it.date == targetDate }.slots[targetSlot]!!
                            val updatedDays = uiState.draft.days.map { day ->
                                var slots = day.slots
                                if (day.date == origin.date) {
                                    slots = slots + (origin.slot to originDraft.copy(items = targetDraft.items))
                                }
                                if (day.date == targetDate) {
                                    slots = slots + (targetSlot to targetDraft.copy(items = originDraft.items))
                                }
                                day.copy(slots = slots)
                            }
                            uiState = uiState.copy(
                                draft = uiState.draft.copy(days = updatedDays),
                                swapOrigin = null
                            )
                            true
                        },
                        onClearSlot = { date, slot ->
                            val updatedDays = uiState.draft.days.map { day ->
                                if (day.date != date) {
                                    day
                                } else {
                                    day.copy(slots = day.slots + (slot to WeekSlotDraft(date, slot)))
                                }
                            }
                            uiState = uiState.copy(draft = uiState.draft.copy(days = updatedDays))
                        },
                        onSave = { savedTriggered = true }
                    )
                )
            }
        }

        // Seeded meal renders cleanly.
        composeRule.onNodeWithText("Oatmeal").assertIsDisplayed()

        // Tap Monday Breakfast -> edit text -> apply to Weekdays -> Done.
        composeRule.onNodeWithText("Oatmeal").performClick()
        composeRule.onNodeWithText("Oatmeal").performTextClearance()
        composeRule.onNodeWithText("What are you planning to eat?").performTextInput("Overnight oats")
        composeRule.onNodeWithText("Weekdays").performScrollTo().performClick()
        composeRule.onNodeWithText("Done").performScrollTo().performClick()

        // 5 weekday breakfasts updated!
        assertEquals(5, uiState.plannedSlotCount)

        // Start swap on Monday Breakfast -> swap banner appears -> tap Monday Lunch to swap.
        composeRule.onNodeWithContentDescription("Swap Breakfast with another entry slot").performClick()
        composeRule.onNodeWithText("Tap another slot to swap with", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("Tap to swap here")[0].performClick()
        assertTrue(uiState.draft.days[0].slots[EntrySlot.BREAKFAST]!!.isEmpty)
        assertEquals("Overnight oats", uiState.draft.days[0].slots[EntrySlot.LUNCH]!!.items.single().description)

        // Tap Save.
        composeRule.onNodeWithText("Save (5)").performClick()
        assertTrue(savedTriggered)
    }

    @Test
    fun saveAndShopCta_triggersShoppingListHandoffWithAccessibilityChecks() {
        val mon = LocalDate.of(2026, 11, 30)
        val days = (0L..6L).map { offset ->
            val date = mon.plusDays(offset)
            val slots = EntrySlot.entries.associateWith { slot ->
                if (offset == 0L && slot == EntrySlot.BREAKFAST) {
                    WeekSlotDraft(
                        date = date,
                        slot = slot,
                        items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal")),
                        source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                    )
                } else {
                    WeekSlotDraft(date = date, slot = slot)
                }
            }
            WeekDayDraft(date = date, isEditable = true, slots = slots)
        }
        var openedShop = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                PlanNextWeekScreen(
                    uiState = PlanNextWeekUiState(
                        isLoading = false,
                        today = LocalDate.of(2026, 11, 26),
                        firstDayOfWeek = DayOfWeek.MONDAY,
                        currentWeekStart = LocalDate.of(2026, 11, 23),
                        targetWeekStart = mon,
                        draft = WeekPlanDraft(mon, 1, days),
                        hasUnsavedChanges = true
                    ),
                    showSaveAndShop = true,
                    callbacks = PlanNextWeekCallbacks(
                        onSave = { openShop -> openedShop = openShop }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Save & build shopping list").assertIsDisplayed().performClick()
        assertTrue(openedShop)
    }

    @Test
    fun pickingStartDate_showsNewFirstDayAndConfirmsBeforeReplacingEdits() {
        fun week(start: LocalDate) = WeekPlanDraft(
            targetWeekStart = start,
            sourceWeeksBack = 1,
            days = (0L..6L).map { WeekDayDraft(date = start.plusDays(it), isEditable = true, slots = emptyMap()) }
        )

        val mon = LocalDate.of(2026, 11, 30)
        var uiState by mutableStateOf(
            PlanNextWeekUiState(
                isLoading = false,
                today = LocalDate.of(2026, 11, 26),
                firstDayOfWeek = DayOfWeek.MONDAY,
                currentWeekStart = LocalDate.of(2026, 11, 23),
                targetWeekStart = mon,
                draft = week(mon)
            )
        )
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                PlanNextWeekScreen(
                    uiState = uiState,
                    callbacks = PlanNextWeekCallbacks(
                        onStartDateChange = { uiState = uiState.copy(targetWeekStart = it, draft = week(it)) }
                    )
                )
            }
        }

        composeRule.onNodeWithContentDescription("Nov 30 – Dec 6. Change start date").performClick()
        composeRule.onNode(hasText("November 25", substring = true)).assertIsNotEnabled()
        composeRule.onNode(hasText("November 28", substring = true)).performClick()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.waitForIdle()
        assertEquals(LocalDate.of(2026, 11, 28), uiState.targetWeekStart)
        composeRule.onNodeWithContentDescription("Nov 28 – Dec 4. Change start date").assertIsDisplayed()
        // The new first day comes into view in both the day strip and the list.
        composeRule.onNodeWithContentDescription("November 28, 2026", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Saturday, Nov 28").assertIsDisplayed()

        composeRule.runOnIdle { uiState = uiState.copy(hasManualEdits = true) }
        composeRule.onNodeWithContentDescription("Nov 28 – Dec 4. Change start date").performClick()
        composeRule.onNode(hasText("November 29", substring = true)).performClick()
        composeRule.onNodeWithText("OK").performClick()
        composeRule.onNodeWithText("Replace your current edits?").assertIsDisplayed()
        assertEquals(LocalDate.of(2026, 11, 28), uiState.targetWeekStart)
        composeRule.onNodeWithText("Replace").performClick()
        composeRule.waitForIdle()
        assertEquals(LocalDate.of(2026, 11, 29), uiState.targetWeekStart)
    }
}
