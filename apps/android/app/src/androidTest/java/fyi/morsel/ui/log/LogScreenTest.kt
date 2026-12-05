package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.Preparation
import fyi.morsel.ui.theme.MorselTheme
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val today = LocalDate.of(2026, 11, 21)
    private val now = Instant.parse("2026-11-21T12:30:00Z")

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun firstRunEmptyState_displaysAppNameEmptyCopyAndFabMenu() {
        var openedSettings = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogScreen(
                    uiState = LogUiState(
                        isLoading = false,
                        today = today,
                        hasAnyItems = false
                    ),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    callbacks = LogCallbacks(onOpenSettings = { openedSettings = true })
                )
            }
        }

        composeRule.onNodeWithText("Morsel").assertIsDisplayed()
        composeRule.onNodeWithText("Nothing logged yet").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
        assertTrue(openedSettings)
    }

    @Test
    fun populatedDayView_switchesZoomLevelAndHidesToolbarWhileFabMenuIsOpen() {
        val sampleEntry = sampleFoodEntry(id = 1L, description = "Avocado toast")
        val daySections = CalendarProjector.buildDaySections(
            entries = listOf(sampleEntry),
            today = today,
            zoneId = ZoneOffset.UTC,
            includeEmptyTodayAnchor = true
        )
        val weekSections = CalendarProjector.buildWeekSections(
            entries = listOf(sampleEntry),
            today = today,
            zoneId = ZoneOffset.UTC,
            firstDayOfWeek = DayOfWeek.SUNDAY,
            includeEmptyCurrentWeek = true
        )

        var zoomLevel by mutableStateOf(CalendarZoomLevel.DAY)
        var requestedAnchorDate: LocalDate? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogScreen(
                    uiState = LogUiState(
                        isLoading = false,
                        today = today,
                        zoomLevel = zoomLevel,
                        anchorDate = today,
                        showTypeFilter = true,
                        hasAnyItems = true,
                        daySections = daySections,
                        weekSections = weekSections
                    ),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    callbacks = LogCallbacks(
                        onOpenShoppingList = {},
                        onZoomLevelChange = { level, anchorDate, _ ->
                            zoomLevel = level
                            requestedAnchorDate = anchorDate
                        }
                    )
                )
            }
        }

        composeRule.onNodeWithTag(CALENDAR_VIEWPORT_TEST_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Avocado toast").assertIsDisplayed()
        composeRule.onNodeWithText("Shopping").assertIsDisplayed()

        // Expanding the FAB menu hides the bottom floating toolbar.
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Shopping").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Close log menu").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Shopping").assertIsDisplayed()

        // Switching zoom level passes the resolved anchor date from LogCalendarViewport.
        composeRule.onNodeWithContentDescription("Calendar view: Day. Change view").performClick()
        composeRule.onNodeWithText("Week").performClick()
        composeRule.waitForIdle()

        assertEquals(CalendarZoomLevel.WEEK, zoomLevel)
        assertEquals(today, requestedAnchorDate)
    }

    @Test
    fun pendingDeleteUndoSnackbar_invokesUndoCallback() {
        val deletedEntry = sampleFoodEntry(id = 2L, description = "Ramen", slot = null)
        var undoCalled = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogScreen(
                    uiState = LogUiState(
                        isLoading = false,
                        today = today,
                        hasAnyItems = true,
                        selectedFilter = ItemType.FOOD,
                        showTypeFilter = true,
                        pendingUndo = PendingUndoDelete(eventId = 1L, entry = deletedEntry)
                    ),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    callbacks = LogCallbacks(onUndoDelete = { undoCalled = true })
                )
            }
        }

        composeRule.onNodeWithText("Meal deleted").assertIsDisplayed()
        composeRule.onNodeWithText("Undo").assertIsDisplayed().performClick()
        assertTrue(undoCalled)
    }

    @Test
    fun pendingPhotoDownloadError_showsRetrySnackbarAndInvokesCallbacks() {
        var retriedUuid: String? = null
        var dismissedEventId: Long? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                LogScreen(
                    uiState = LogUiState(
                        isLoading = false,
                        today = today,
                        hasAnyItems = false,
                        pendingPhotoDownloadError = PendingPhotoDownloadError(
                            eventId = 42L,
                            photoUuid = "photo-uuid-1"
                        )
                    ),
                    zoneId = ZoneOffset.UTC,
                    imageLoader = null,
                    callbacks = LogCallbacks(
                        onDownloadPendingPhoto = { retriedUuid = it },
                        onDismissPendingPhotoError = { dismissedEventId = it }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Couldn’t download photo. Please try again.").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").assertIsDisplayed().performClick()
        assertEquals(42L, dismissedEventId)
        assertEquals("photo-uuid-1", retriedUuid)
    }

    private fun sampleFoodEntry(id: Long, description: String, slot: EntrySlot? = EntrySlot.BREAKFAST) = LogEntry(
        id = id,
        uuid = "entry-$id",
        slot = slot,
        consumedAt = now,
        createdAt = now,
        updatedAt = now,
        items = listOf(
            LogItem(
                id = id * 10,
                uuid = "item-$id",
                entryId = id,
                position = 0,
                type = ItemType.FOOD,
                preparation = Preparation.HOMEMADE,
                description = description,
                createdAt = now,
                updatedAt = now,
                photos = emptyList()
            )
        )
    )
}
