package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoggedDayEntryCardTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.parse("2026-11-22T14:15:00Z")

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun singleItemDrinkCard_showsTypePreparationLocationAndClick() {
        val entry = LogEntry(
            id = 1L,
            uuid = "entry-1",
            slot = null,
            consumedAt = now,
            location = EntryLocation(label = "Ritual Coffee Roasters", source = LocationSource.MANUAL),
            createdAt = now,
            updatedAt = now,
            items = listOf(
                LogItem(
                    id = 10L,
                    uuid = "item-10",
                    entryId = 1L,
                    position = 0,
                    type = ItemType.DRINK,
                    preparation = Preparation.TAKEOUT,
                    description = "Oat milk cortado",
                    createdAt = now,
                    updatedAt = now,
                    photos = emptyList()
                )
            )
        )
        var clicked = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    SwipeableDayEntryCard(
                        entry = entry,
                        isToday = true,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        swipeEnabled = false,
                        onClick = { clicked = true },
                        onAddItem = {},
                        onDelete = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Drink").assertIsDisplayed()
        composeRule.onNodeWithText("Oat milk cortado").assertIsDisplayed()
        composeRule.onNodeWithText("Takeout").assertIsDisplayed()
        composeRule.onNodeWithText("Ritual Coffee Roasters").assertIsDisplayed()
        composeRule.onNodeWithText("Add item").assertDoesNotExist()

        composeRule.onNodeWithText("Oat milk cortado").performClick()
        assertTrue(clicked)
    }

    @Test
    fun multiItemMealCard_combinesAllItemPhotosIntoSingleCarouselAndGatesAddItemByToday() {
        val entry = LogEntry(
            id = 2L,
            uuid = "entry-2",
            slot = EntrySlot.BREAKFAST,
            consumedAt = now,
            location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
            createdAt = now,
            updatedAt = now,
            items = listOf(
                LogItem(
                    id = 20L,
                    uuid = "item-20",
                    entryId = 2L,
                    position = 0,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Granola with berries",
                    createdAt = now,
                    updatedAt = now,
                    photos = listOf(
                        ItemPhoto(id = 1L, itemId = 20L, fileName = "p1.enc", position = 0, createdAt = now),
                        ItemPhoto(id = 2L, itemId = 20L, fileName = "p2.enc", position = 1, createdAt = now)
                    )
                ),
                LogItem(
                    id = 21L,
                    uuid = "item-21",
                    entryId = 2L,
                    position = 1,
                    type = ItemType.DRINK,
                    preparation = Preparation.HOMEMADE,
                    description = "Black coffee",
                    createdAt = now,
                    updatedAt = now,
                    photos = listOf(
                        ItemPhoto(id = 3L, itemId = 21L, fileName = "p3.enc", position = 0, createdAt = now)
                    )
                )
            )
        )
        var isToday by mutableStateOf(true)
        var addedItem = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    SwipeableDayEntryCard(
                        entry = entry,
                        isToday = isToday,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        swipeEnabled = false,
                        onClick = {},
                        onAddItem = { addedItem = true },
                        onDelete = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Breakfast").assertIsDisplayed()
        composeRule.onNodeWithText("Granola with berries").assertIsDisplayed()
        composeRule.onNodeWithText("Black coffee").assertIsDisplayed()
        // 2 food photos + 1 drink photo aggregated into one carousel => "plus 2 more".
        composeRule.onNodeWithContentDescription("Meal photo, plus 2 more").assertIsDisplayed()
        composeRule.onNodeWithText("Add item").assertIsDisplayed().performClick()
        assertTrue(addedItem)

        composeRule.runOnIdle { isToday = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Add item").assertDoesNotExist()
    }

    @Test
    fun slotBalanceHint_invokesInspectBalanceCallback() {
        val entry = LogEntry(
            id = 3L,
            uuid = "entry-3",
            slot = EntrySlot.DINNER,
            consumedAt = now,
            createdAt = now,
            updatedAt = now,
            items = listOf(
                LogItem(
                    id = 30L,
                    uuid = "item-30",
                    entryId = 3L,
                    position = 0,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Grilled salmon, brown rice, and broccoli",
                    createdAt = now,
                    updatedAt = now,
                    photos = emptyList()
                )
            )
        )
        val slotBalance = MealBalanceCalculator.evaluateSlot(
            slot = EntrySlot.DINNER,
            parsedItems = listOf(
                ParsedItemBalance(
                    itemId = 30L,
                    itemType = ItemType.FOOD,
                    description = "Grilled salmon, brown rice, and broccoli",
                    spans = listOf(
                        ParsedFoodSpan(
                            startIndex = 0,
                            endIndex = 14,
                            text = "Grilled salmon",
                            normalizedPhrase = "grilled salmon",
                            categories = listOf(PlateCategory.HEALTHY_PROTEIN),
                            source = ParseSource.CATALOG_MATCH
                        ),
                        ParsedFoodSpan(
                            startIndex = 16,
                            endIndex = 26,
                            text = "brown rice",
                            normalizedPhrase = "brown rice",
                            categories = listOf(PlateCategory.WHOLE_GRAINS),
                            source = ParseSource.CATALOG_MATCH
                        ),
                        ParsedFoodSpan(
                            startIndex = 32,
                            endIndex = 40,
                            text = "broccoli",
                            normalizedPhrase = "broccoli",
                            categories = listOf(PlateCategory.VEGETABLES),
                            source = ParseSource.CATALOG_MATCH
                        )
                    ),
                    unclassifiedClauses = emptyList()
                )
            )
        )
        var inspected = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    SwipeableDayEntryCard(
                        entry = entry,
                        isToday = true,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        swipeEnabled = false,
                        slotBalance = slotBalance,
                        onInspectBalance = { inspected = true },
                        onClick = {},
                        onAddItem = {},
                        onDelete = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Balanced plate · 3/3").assertIsDisplayed().performClick()
        assertTrue(inspected)
    }
}
