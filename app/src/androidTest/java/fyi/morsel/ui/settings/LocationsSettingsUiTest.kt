package fyi.morsel.ui.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.AppDependencies
import fyi.morsel.MorselApp
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.osm.OsmCoordinate
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmReverseRequest
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocationsSettingsUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var context: Context
    private lateinit var database: MorselDatabase
    private lateinit var entryRepository: EntryRepository
    private lateinit var savedPlaceRepository: SavedPlaceRepository
    private lateinit var locationPreferencesStore: InMemoryLocationPreferencesStore

    private val utc = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 11, 23)
    private val fixedClock = Clock.fixed(today.atTime(12, 0).atZone(utc).toInstant(), utc)

    private val ritualCafe = OsmPlace(
        label = "Ritual Coffee Roasters",
        address = "Valencia Street, San Francisco",
        coordinate = OsmCoordinate(37.75645, -122.42142),
        osmType = OsmElementType.NODE,
        osmId = 4242L
    )

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MorselDatabase::class.java).build()
        val txRunner = RoomTransactionRunner(database)
        entryRepository = EntryRepository(database.entryDao(), txRunner, fixedClock)
        savedPlaceRepository = SavedPlaceRepository(database.savedPlaceDao(), txRunner, fixedClock)
        locationPreferencesStore = InMemoryLocationPreferencesStore()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun manageSavedPlacesLabelsOsmAttachmentDeleteUndoAndOfflineOnlyMode() {
        val fakeGeocoder = object : OsmGeocodingClient {
            override suspend fun search(request: OsmSearchRequest): OsmGeocodingResult =
                if (locationPreferencesStore.getSettings().offlineOnly) {
                    OsmGeocodingResult.Disabled
                } else {
                    OsmGeocodingResult.Success(listOf(ritualCafe))
                }

            override suspend fun reverse(request: OsmReverseRequest): OsmGeocodingResult =
                OsmGeocodingResult.Success(listOf(ritualCafe))
        }

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                MorselApp(
                    dependencies = AppDependencies(
                        entryRepository = entryRepository,
                        savedPlaceRepository = savedPlaceRepository,
                        geocodingClient = fakeGeocoder,
                        locationPreferencesStore = locationPreferencesStore,
                        clock = fixedClock
                    ),
                    fixedZoneId = utc
                )
            }
        }

        // Log -> Settings -> Locations -> empty state + starter chips.
        composeRule.onNodeWithContentDescription("Settings").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Locations").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Locations").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("No saved places yet").fetchSemanticsNodes().isNotEmpty()
        }

        // Quick-add label-only "Home" via starter chip.
        composeRule.onNodeWithText("Home").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Add saved place").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Save").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Label only").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Home").assertIsDisplayed()

        // Create "Work" with an attached OSM place preserving custom label.
        composeRule.onNodeWithText("Work").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Add saved place").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Search OpenStreetMap").performScrollTo().performTextInput("ritual")
        composeRule.onNodeWithContentDescription("Search OpenStreetMap").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Ritual Coffee Roasters").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Ritual Coffee Roasters").performClick()
        composeRule.onNodeWithText("Save").performScrollTo().performClick()

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Ritual Coffee Roasters, Valencia Street, San Francisco")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Edit "Work" -> rename to "Office" (verify snapshot note appears).
        composeRule.onNodeWithText("Work").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Edit saved place").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Changes apply to future entries. Past entries keep their saved location.")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Label").performScrollTo().performTextClearance()
        composeRule.onNodeWithText("Label").performScrollTo().performTextInput("Office")
        composeRule.onNodeWithText("Save").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty()
        }

        // Delete "Office" and Undo.
        composeRule.onNodeWithContentDescription("Delete Office").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Saved place removed").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty()
        }

        // Enable Offline-only locations -> Settings summary reflects it and LocationPicker hides OSM search.
        composeRule.onNodeWithContentDescription("Offline-only locations").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("2 saved places · Offline only").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithContentDescription("Log food or drink").performClick()
        composeRule.onNodeWithText("Log drink", useUnmergedTree = true).performClick()
        composeRule.onNodeWithContentDescription("Add location").performScrollTo().performClick()
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithText("Office").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Home").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Search OpenStreetMap").assertDoesNotExist()
    }

    @Test
    fun locationsSettingsScreen_darkThemeAt200PercentFontScale_passesAtf() {
        val now = Instant.parse("2026-11-23T12:00:00Z")
        composeRule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                MorselTheme(darkTheme = true, dynamicColor = false) {
                    LocationsSettingsScreen(
                        uiState = LocationsSettingsUiState(
                            isLoading = false,
                            savedPlaces = listOf(
                                SavedPlace(
                                    id = 1L,
                                    label = "Home",
                                    address = "123 Maple St, Austin",
                                    createdAt = now,
                                    updatedAt = now
                                ),
                                SavedPlace(
                                    id = 2L,
                                    label = "Work",
                                    address = null,
                                    createdAt = now,
                                    updatedAt = now
                                )
                            ),
                            canSearchOnline = true,
                            canUseCurrentLocation = true
                        ),
                        callbacks = LocationsSettingsCallbacks()
                    )
                }
            }
        }

        composeRule.onNodeWithText("Home").assertIsDisplayed().performClick()
    }
}
