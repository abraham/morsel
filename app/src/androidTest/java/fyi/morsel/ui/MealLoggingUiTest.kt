package fyi.morsel.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryDraftRepository
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.Preparation
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.osm.OsmCoordinate
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmReverseRequest
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.ui.log.CALENDAR_VIEWPORT_TEST_TAG
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealLoggingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: MorselDatabase
    private lateinit var repository: EntryRepository
    private lateinit var draftRepository: EntryDraftRepository
    private lateinit var savedPlaceRepository: SavedPlaceRepository
    private val fixedClock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)

    @Before
    fun setUp() {
        // Runs Google's Accessibility Test Framework on every interaction (labels, touch targets, contrast).
        composeRule.enableAccessibilityChecks()
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MorselDatabase::class.java
        ).build()
        val txRunner = RoomTransactionRunner(database)
        repository = EntryRepository(
            entryDao = database.entryDao(),
            transactionRunner = txRunner,
            clock = fixedClock,
            entryDraftDao = database.entryDraftDao()
        )
        draftRepository = EntryDraftRepository(
            entryDraftDao = database.entryDraftDao(),
            transactionRunner = txRunner,
            clock = fixedClock
        )
        savedPlaceRepository = SavedPlaceRepository(
            savedPlaceDao = database.savedPlaceDao(),
            transactionRunner = txRunner,
            clock = fixedClock
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun createEditDeleteAndUndoMealFlow() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        // Empty state is shown initially.
        awaitDisplayed("Nothing logged yet")

        // Create a meal via the FAB menu.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Avocado toast")
        composeRule.onNodeWithText("Save").assertIsEnabled().performClick()

        // Row appears under Today header.
        composeRule.onNodeWithText("Today").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()

        // Edit the meal.
        composeRule.onNodeWithText("Avocado toast").performClick()
        composeRule.onNodeWithText("Edit meal").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").performTextClearance()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Avocado toast with egg")
        composeRule.onNodeWithText("Save").performClick()

        composeRule.onNodeWithText("Avocado toast with egg").assertIsDisplayed()

        // Delete from editor and undo from snackbar.
        composeRule.onNodeWithText("Avocado toast with egg").performClick()
        composeRule.onNodeWithContentDescription("Delete meal").performClick()

        composeRule.onNodeWithText("Meal deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()

        composeRule.onNodeWithText("Avocado toast with egg").assertIsDisplayed()
    }

    @Test
    fun createFilterSwitchAndDeleteDrinkFlow() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Nothing logged yet")

        // Log a drink directly into the editor.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log drink", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("Log drink").assertIsDisplayed()
        composeRule.onNodeWithText("What did you drink?").performTextInput("Oat milk latte")
        composeRule.onNodeWithText("Save").assertIsEnabled().performClick()

        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()

        // Log a meal so both types exist and the type filter appears.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Sourdough toast")
        composeRule.onNodeWithText("Save").performClick()

        composeRule.onNodeWithText("Sourdough toast").assertIsDisplayed()
        composeRule.onNodeWithText("Drinks").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()
        composeRule.onNodeWithText("Sourdough toast").assertDoesNotExist()

        // Edit the drink, switch types and back, delete, and undo.
        composeRule.onNodeWithText("Oat milk latte").performClick()
        composeRule.onNodeWithText("Edit drink").assertIsDisplayed()
        composeRule.onNodeWithText("Food").performClick()
        composeRule.onNodeWithText("Edit meal").assertIsDisplayed()
        composeRule.onNodeWithText("Drink").performClick()
        composeRule.onNodeWithText("Edit drink").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Delete drink").performClick()

        composeRule.onNodeWithText("Drink deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.onNodeWithText("Oat milk latte").assertIsDisplayed()
    }

    @Test
    fun mealWithMultiplePhotos_displaysPlusCountBadge() {
        kotlinx.coroutines.runBlocking {
            repository.createEntry(
                items = listOf(
                    NewItemInput(
                        description = "Dim sum spread",
                        photoFileNames = listOf("a.enc", "b.enc", "c.enc")
                    )
                )
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Dim sum spread")
        composeRule.onNodeWithContentDescription("Meal photo, plus 2 more").assertIsDisplayed()
    }

    /**
     * The first screen can be composed before the test activity's window is visible, so asserting
     * immediately is flaky; wait for it to actually be on screen.
     */
    private fun awaitDisplayed(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onNodeWithText(text).isDisplayed()
        }
    }

    /** Waits for a screen or sheet to finish animating away, e.g. the editor after Save or the picker after a pick. */
    private fun awaitGone(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun searchPickAndChangeAMealLocation() {
        val cafe = OsmPlace(
            label = "Ritual Coffee Roasters",
            address = "Valencia Street, San Francisco",
            coordinate = OsmCoordinate(37.75645, -122.42142),
            osmType = OsmElementType.NODE,
            osmId = 123L
        )
        val geocoder = object : OsmGeocodingClient {
            override suspend fun search(request: OsmSearchRequest) = OsmGeocodingResult.Success(listOf(cafe))

            override suspend fun reverse(request: OsmReverseRequest) = OsmGeocodingResult.Success(emptyList())
        }
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        entryDraftRepository = draftRepository,
                        savedPlaceRepository = savedPlaceRepository,
                        geocodingClient = geocoder,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }
        awaitDisplayed("Nothing logged yet")

        // Log a meal at a place found through OpenStreetMap search.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Cortado")
        composeRule.onNodeWithContentDescription("Add location").performScrollTo().performClick()
        awaitDisplayed("Search places or type a name")
        composeRule.onNodeWithText("Search places or type a name").performTextInput("ritual")
        composeRule.onNodeWithContentDescription("Search OpenStreetMap").performClick()
        composeRule.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
        composeRule.onNodeWithText("Ritual Coffee Roasters").performClick()
        awaitGone("Search places or type a name")
        composeRule.onNodeWithText("Ritual Coffee Roasters").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Save").performClick()

        awaitGone("What did you eat?")
        composeRule.onNodeWithText("Ritual Coffee Roasters", substring = true).assertIsDisplayed()
        val saved = runBlocking { repository.observeEntries().first().single().location!! }
        assertEquals(cafe.toEntryLocation(), saved)

        // Change it to a typed place name, then remove it from the location bottom sheet.
        composeRule.onNodeWithText("Cortado").performClick()
        composeRule.onNodeWithText("Ritual Coffee Roasters").performScrollTo().performClick()
        awaitDisplayed("Change location")
        composeRule.onNodeWithText("Search places or type a name").performTextInput("Home")
        composeRule.onNodeWithText("Use “Home”").performClick()
        awaitGone("Search places or type a name")
        composeRule.onNodeWithText("Home").performScrollTo().performClick()
        awaitDisplayed("Change location")
        composeRule.onNodeWithText("Remove location").performClick()
        awaitGone("Change location")
        composeRule.onNodeWithContentDescription("Add location").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Save").performClick()

        awaitGone("What did you eat?")
        assertNull(runBlocking { repository.observeEntries().first().single().location })
    }

    @Test
    fun multiItemSlottedEntryWithMixedOrigins_displaysAndSupportsAddItemFromHome() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }
        awaitDisplayed("Nothing logged yet")

        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log food", useUnmergedTree = true).performClick()
        composeRule.onNodeWithText("What did you eat?").performTextInput("Granola and yogurt")
        composeRule.onNodeWithText("Preparation").performScrollTo().performClick()
        composeRule.onNodeWithText("Homemade").performClick()
        composeRule.onNodeWithText("Entry slot").performScrollTo().performClick()
        composeRule.onNodeWithText("Breakfast").performClick()
        composeRule.onNodeWithText("Save").performClick()

        awaitGone("What did you eat?")
        composeRule.onNodeWithText("Breakfast", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Granola and yogurt").assertIsDisplayed()
        composeRule.onNodeWithText("Homemade").assertIsDisplayed()

        // Tap "Add item" on the Breakfast card to append a takeout drink into the same entry.
        composeRule.onNodeWithText("Add item").performClick()
        composeRule.onNodeWithText("Item 2").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Drink")[1].performScrollTo().performClick()
        composeRule.onNodeWithText("What did you drink?").performScrollTo().performTextInput("Cold brew")
        composeRule.onNodeWithContentDescription("Select preparation:", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.onAllNodesWithText("Takeout")[1].performClick()
        composeRule.onNodeWithText("Done").performClick()
        composeRule.onNodeWithText("Save").performClick()

        awaitGone("Item 2")
        composeRule.onNodeWithText("Granola and yogurt").assertIsDisplayed()
        composeRule.onNodeWithText("Cold brew").assertIsDisplayed()
        composeRule.onNodeWithText("Takeout").assertIsDisplayed()

        val savedEntry = runBlocking { repository.observeEntries().first().single() }
        assertEquals(EntrySlot.BREAKFAST, savedEntry.slot)
        assertEquals(listOf(Preparation.HOMEMADE, Preparation.TAKEOUT), savedEntry.items.map { it.preparation })
    }

    @Test
    fun pinchZoomTransitionsBetweenDayWeekAndMonthAndDoesNotDeleteItems() {
        runBlocking {
            repository.createEntry(
                consumedAt = Instant.parse("2026-11-21T10:00:00Z"),
                items = listOf(NewItemInput(type = ItemType.FOOD, description = "Avocado toast"))
            )
            repository.createEntry(
                consumedAt = Instant.parse("2026-11-21T11:00:00Z"),
                items = listOf(NewItemInput(type = ItemType.DRINK, description = "Oat milk latte"))
            )
            repository.createEntry(
                consumedAt = Instant.parse("2026-10-15T18:00:00Z"),
                items = listOf(NewItemInput(type = ItemType.FOOD, description = "October ramen"))
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Avocado toast")
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").assertIsDisplayed()

        // Single-step two-finger pinch together zooms out from Day -> Week without triggering swipe-to-delete.
        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 100f, centerY),
                end0 = Offset(center.x - 70f, centerY),
                start1 = Offset(center.x + 100f, centerY),
                end1 = Offset(center.x + 70f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()
        composeRule.onNodeWithText("Meal deleted").assertDoesNotExist()

        // Second single-step pinch together zooms out from Week -> Month.
        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 100f, centerY),
                end0 = Offset(center.x - 70f, centerY),
                start1 = Offset(center.x + 100f, centerY),
                end1 = Offset(center.x + 70f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Month. Change view").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("November 21, 2026, Today, 1 meal, 1 drink").assertIsDisplayed()

        // Single-step two-finger spread apart zooms back in from Month -> Week -> Day.
        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 70f, centerY),
                end0 = Offset(center.x - 100f, centerY),
                start1 = Offset(center.x + 70f, centerY),
                end1 = Offset(center.x + 100f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").assertIsDisplayed()

        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 70f, centerY),
                end0 = Offset(center.x - 100f, centerY),
                start1 = Offset(center.x + 70f, centerY),
                end1 = Offset(center.x + 100f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()

        // A long continuous pinch still moves only one zoom level (Day -> Week), never skipping to Month.
        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 180f, centerY),
                end0 = Offset(center.x - 40f, centerY),
                start1 = Offset(center.x + 180f, centerY),
                end1 = Offset(center.x + 40f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").assertIsDisplayed()

        // A second pinch moves from Week -> Month, and a long continuous spread moves only one level (Month -> Week).
        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 100f, centerY),
                end0 = Offset(center.x - 70f, centerY),
                start1 = Offset(center.x + 100f, centerY),
                end1 = Offset(center.x + 70f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Month. Change view").assertIsDisplayed()

        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).performTouchInput {
            val centerY = center.y
            pinch(
                start0 = Offset(center.x - 40f, centerY),
                end0 = Offset(center.x - 180f, centerY),
                start1 = Offset(center.x + 40f, centerY),
                end1 = Offset(center.x + 180f, centerY)
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").assertIsDisplayed()
    }

    @Test
    fun topBarZoomSelectorMonthDayTapAndWeekChipEditFlow() {
        runBlocking {
            repository.createEntry(
                consumedAt = Instant.parse("2026-11-21T11:30:00Z"),
                items = listOf(NewItemInput(type = ItemType.FOOD, description = "Today salad"))
            )
            repository.createEntry(
                consumedAt = Instant.parse("2026-11-18T09:00:00Z"),
                items = listOf(NewItemInput(type = ItemType.DRINK, description = "Earlier matcha"))
            )
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Today salad")

        // Switch via top-bar selector to Month view and tap Nov 18 to jump straight into Day view.
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").performClick()
        composeRule.onNodeWithText("Month").performClick()
        composeRule.onNodeWithContentDescription("Calendar view: Month. Change view").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("November 18, 2026, 1 drink").performClick()
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").assertIsDisplayed()
        composeRule.onNodeWithText("Earlier matcha").assertIsDisplayed()

        // Switch to Week view, tap a compact chip to open Editor, then navigate back and Jump to today.
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").performClick()
        composeRule.onNodeWithText("Week").performClick()
        composeRule.onNodeWithContentDescription("Calendar view: Week. Change view").assertIsDisplayed()
        composeRule.onNodeWithText("Earlier matcha").performClick()
        composeRule.onNodeWithText("Edit drink").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithContentDescription("Jump to today").performClick()
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").assertIsDisplayed()
        composeRule.onNodeWithText("Today salad").assertIsDisplayed()
    }

    @Test
    fun settingsButton_opensEmptySettingsScreenAndNavigatesBack() {
        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = repository,
                        clock = fixedClock
                    ),
                    fixedZoneId = ZoneOffset.UTC
                )
            }
        }

        awaitDisplayed("Nothing logged yet")

        composeRule.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Settings").assertIsDisplayed()
        composeRule.onNodeWithText("Nothing logged yet").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Back").performClick()
        awaitDisplayed("Nothing logged yet")
    }
}
