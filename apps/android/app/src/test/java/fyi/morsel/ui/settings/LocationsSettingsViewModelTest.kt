package fyi.morsel.ui.settings

import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.MutableClock
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.location.DeviceLocationResult
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.osm.LocationPrecision
import fyi.morsel.data.osm.OsmCoordinate
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmReverseRequest
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.data.osm.OsmSettings
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.location.PlaceSearchState
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationsSettingsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var savedPlaceRepository: SavedPlaceRepository
    private lateinit var preferencesStore: InMemoryLocationPreferencesStore
    private lateinit var viewModel: LocationsSettingsViewModel

    private val ritualPlace = OsmPlace(
        label = "Ritual Coffee Roasters",
        address = "Valencia Street, San Francisco",
        coordinate = OsmCoordinate(37.75645, -122.42142),
        osmType = OsmElementType.NODE,
        osmId = 4242L
    )

    @Before
    fun setUp() {
        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao(entryDao)
        val clock = MutableClock(Instant.parse("2026-11-23T12:00:00Z"))
        savedPlaceRepository = SavedPlaceRepository(savedPlaceDao, RecordingTransactionRunner(), clock)
        preferencesStore = InMemoryLocationPreferencesStore()
        val fakeGeocoder = object : OsmGeocodingClient {
            override suspend fun search(request: OsmSearchRequest): OsmGeocodingResult =
                if (preferencesStore.getSettings().offlineOnly) {
                    OsmGeocodingResult.Disabled
                } else {
                    OsmGeocodingResult.Success(listOf(ritualPlace))
                }

            override suspend fun reverse(request: OsmReverseRequest): OsmGeocodingResult =
                OsmGeocodingResult.Success(listOf(ritualPlace))
        }
        val fakeLocationProvider = DeviceLocationProvider {
            DeviceLocationResult.Found(OsmCoordinate(37.7564512, -122.4214231), LocationPrecision.FINE)
        }
        viewModel = LocationsSettingsViewModel(
            savedPlaceRepository = savedPlaceRepository,
            locationPreferencesStore = preferencesStore,
            geocodingClient = fakeGeocoder,
            deviceLocationProvider = fakeLocationProvider
        )
    }

    @Test
    fun createLabelOnlyAndOsmBackedPlaces_preservesCustomLabelAndBlocksDuplicates() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        // Create label-only "Home" place.
        viewModel.openCreateEditor(prefillLabel = "Home")
        assertEquals("Home", viewModel.uiState.value.editor?.label)
        viewModel.saveEditor()
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.editor)
        assertEquals(1, viewModel.uiState.value.savedPlaces.size)
        val home = viewModel.uiState.value.savedPlaces.single()
        assertEquals("Home", home.label)
        assertNull(home.address)
        assertNull(home.latitude)

        // Duplicate case-insensitive label-only place is rejected inline.
        viewModel.openCreateEditor(prefillLabel = "home")
        viewModel.saveEditor()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.editor?.duplicateError == true)
        assertEquals(1, viewModel.uiState.value.savedPlaces.size)

        // Typing custom label "Work" then attaching an OSM search result keeps "Work" as the label.
        viewModel.onEditorLabelChange("Work")
        viewModel.onEditorSearchQueryChange("ritual")
        viewModel.searchOsmForEditor()
        advanceUntilIdle()
        val results = viewModel.uiState.value.editor?.searchState as PlaceSearchState.Results
        viewModel.onSelectSearchPlace(results.places.single())

        val editor = viewModel.uiState.value.editor!!
        assertEquals("Work", editor.label)
        assertEquals("Ritual Coffee Roasters, Valencia Street, San Francisco", editor.address)
        assertEquals(OsmElementType.NODE, editor.osmType)
        assertEquals(4242L, editor.osmId)

        viewModel.saveEditor()
        advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.savedPlaces.size)

        // Selecting an OSM place when label is blank auto-fills from the OSM place label.
        viewModel.openCreateEditor()
        viewModel.onSelectSearchPlace(ritualPlace)
        assertEquals("Ritual Coffee Roasters", viewModel.uiState.value.editor?.label)
        // Same OSM PlaceKey as "Work" is caught as a duplicate.
        viewModel.saveEditor()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.editor?.duplicateError == true)

        collector.cancel()
    }

    @Test
    fun editClearAddressDeleteAndUndo_roundTripsCleanly() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        val id = savedPlaceRepository.savePlace(
            label = "Office",
            address = "Market St",
            latitude = 37.78,
            longitude = -122.41
        )
        advanceUntilIdle()

        val saved = viewModel.uiState.value.savedPlaces.single { it.id == id }
        viewModel.openEditEditor(saved)
        viewModel.onEditorLabelChange("HQ")
        viewModel.onEditorClearAddressAndCoords()
        viewModel.saveEditor()
        advanceUntilIdle()

        val updated = viewModel.uiState.value.savedPlaces.single()
        assertEquals("HQ", updated.label)
        assertNull(updated.address)
        assertNull(updated.latitude)

        viewModel.deletePlace(updated.id)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.savedPlaces.isEmpty())
        assertNotNull(viewModel.uiState.value.pendingUndoDelete)

        viewModel.undoDelete()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.pendingUndoDelete)
        assertEquals(listOf("HQ"), viewModel.uiState.value.savedPlaces.map { it.label })

        collector.cancel()
    }

    @Test
    fun offlineOnlyAndCustomServerUrl_validateAndPersist() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.canSearchOnline)
        viewModel.setOfflineOnly(true)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.offlineOnly)
        assertFalse(viewModel.uiState.value.canSearchOnline)

        viewModel.setOfflineOnly(false)
        advanceUntilIdle()

        // Invalid HTTP URL sets error and keeps dialog open.
        viewModel.openServerDialog()
        viewModel.onServerUrlInputChange("http://insecure.local")
        viewModel.saveServerUrl()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.serverDialogOpen)
        assertTrue(viewModel.uiState.value.serverUrlError)

        // Valid HTTPS URL persists and closes dialog.
        viewModel.onServerUrlInputChange("https://osm.example.org/nominatim/")
        viewModel.saveServerUrl()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.serverDialogOpen)
        assertEquals("https://osm.example.org/nominatim", viewModel.uiState.value.geocodingBaseUrl)

        // Reset restores default Nominatim URL.
        viewModel.openServerDialog()
        viewModel.resetServerUrl()
        advanceUntilIdle()
        assertEquals(OsmSettings.DEFAULT_GEOCODING_BASE_URL, viewModel.uiState.value.geocodingBaseUrl)

        // Current location lookup attaches place while preserving custom label.
        viewModel.openCreateEditor(prefillLabel = "My Cafe")
        viewModel.useCurrentLocationForEditor()
        advanceUntilIdle()
        val found = viewModel.uiState.value.editor?.currentLocationState as CurrentLocationState.Found
        viewModel.onApplyCurrentLocation(found)
        assertEquals("My Cafe", viewModel.uiState.value.editor?.label)
        assertEquals(4242L, viewModel.uiState.value.editor?.osmId)

        collector.cancel()
    }
}
