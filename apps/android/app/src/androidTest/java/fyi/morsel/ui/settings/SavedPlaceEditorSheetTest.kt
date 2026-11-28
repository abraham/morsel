package fyi.morsel.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.osm.LocationPrecision
import fyi.morsel.data.osm.OsmCoordinate
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.location.PlaceSearchFailure
import fyi.morsel.ui.location.PlaceSearchState
import fyi.morsel.ui.theme.MorselTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedPlaceEditorSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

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
    }

    @Test
    fun savedPlaceEditorSheet_coversEditModeErrorsClearDeleteAndSave() {
        var editor by mutableStateOf(
            SavedPlaceEditorState(
                editingPlaceId = 9L,
                label = "Home",
                address = "123 Maple St",
                duplicateError = true
            )
        )
        var cleared = false
        var deletedId: Long? = null
        var saved = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                SavedPlaceEditorSheet(
                    editor = editor,
                    canSearchOnline = false,
                    canUseCurrentLocation = false,
                    callbacks = LocationsSettingsCallbacks(
                        onEditorClearAddressAndCoords = {
                            cleared = true
                            editor = editor.copy(address = "")
                        },
                        onDeletePlace = { deletedId = it },
                        onSaveEditor = { saved = true }
                    )
                )
            }
        }

        composeRule.onNodeWithText("Edit saved place").assertIsDisplayed()
        composeRule.onNodeWithText("A saved place with this label or location already exists.").assertIsDisplayed()
        composeRule.onNodeWithText("Changes apply to future entries. Past entries keep their saved location.")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithText("Clear address & coordinates").performScrollTo().performClick()
        assertTrue(cleared)

        composeRule.onNodeWithText("Delete place").performScrollTo().performClick()
        assertEquals(9L, deletedId)

        composeRule.runOnIdle {
            editor = editor.copy(duplicateError = false, saveError = true)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Could not save place. Please try again.").assertIsDisplayed()

        composeRule.onNodeWithText("Save").performScrollTo().assertIsEnabled().performClick()
        assertTrue(saved)

        composeRule.runOnIdle { editor = editor.copy(label = "   ") }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun editorSearchResults_coversSearchingFailuresEmptyAndPlaceSelection() {
        var searchState by mutableStateOf<PlaceSearchState>(PlaceSearchState.Searching)
        var selectedPlace: OsmPlace? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    EditorSearchResults(
                        searchState = searchState,
                        onSelectPlace = { selectedPlace = it }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Searching OpenStreetMap…").assertIsDisplayed()

        composeRule.runOnIdle { searchState = PlaceSearchState.Failed(PlaceSearchFailure.RATE_LIMITED) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Too many searches. Try again in a moment.").assertIsDisplayed()

        composeRule.runOnIdle { searchState = PlaceSearchState.Results(emptyList()) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No places found. Try other words or use the name as typed.").assertIsDisplayed()

        composeRule.runOnIdle { searchState = PlaceSearchState.Results(listOf(ritualCafe)) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(OsmPolicy.ATTRIBUTION).assertIsDisplayed()
        composeRule.onNodeWithText("Ritual Coffee Roasters").assertIsDisplayed().performClick()
        assertEquals(ritualCafe, selectedPlace)
    }

    @Test
    fun editorCurrentLocationFeedback_coversLocatingFoundDeniedAndDisabledStates() {
        val found = CurrentLocationState.Found(
            coordinate = OsmCoordinate(37.75645, -122.42142),
            precision = LocationPrecision.FINE,
            nearbyPlace = ritualCafe,
            isLookingUp = false
        )
        var state by mutableStateOf<CurrentLocationState>(CurrentLocationState.Locating)
        var appliedFound: CurrentLocationState.Found? = null
        var openedSettings = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    EditorCurrentLocationFeedback(
                        state = state,
                        onApply = { appliedFound = it },
                        onOpenAppSettings = { openedSettings = true }
                    )
                }
            }
        }

        composeRule.onNodeWithText("Finding your location…").assertIsDisplayed()

        composeRule.runOnIdle { state = found }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Ritual Coffee Roasters").assertIsDisplayed().performClick()
        assertEquals(found, appliedFound)

        composeRule.runOnIdle { state = CurrentLocationState.PermissionDenied(permanently = true) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Location permission is off. Tap to open settings.").assertIsDisplayed()
        composeRule.onNodeWithText("Settings").assertIsDisplayed().performClick()
        assertTrue(openedSettings)

        composeRule.runOnIdle { state = CurrentLocationState.LocationDisabled }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Location services are off. Turn them on and tap to retry.").assertIsDisplayed()
    }
}
