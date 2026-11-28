package fyi.morsel.ui.location

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.LocationSource
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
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
import fyi.morsel.data.toEntryLocation
import fyi.morsel.ui.MainDispatcherRule
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocationPickerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var entryRepository: EntryRepository
    private lateinit var savedPlaceRepository: SavedPlaceRepository
    private val geocoder = FakeGeocoder()
    private var nextFix: DeviceLocationResult = DeviceLocationResult.Unavailable

    private val cafe = OsmPlace(
        label = "Ritual Coffee Roasters",
        address = "Valencia Street, San Francisco",
        coordinate = OsmCoordinate(37.75645, -122.42142),
        osmType = OsmElementType.NODE,
        osmId = 123L
    )

    @Before
    fun setUp() {
        val entryDao = FakeEntryDao()
        val txRunner = RecordingTransactionRunner()
        val clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        entryRepository = EntryRepository(entryDao, txRunner, clock)
        savedPlaceRepository = SavedPlaceRepository(FakeSavedPlaceDao(entryDao), txRunner, clock)
    }

    @Test
    fun savedAndRecentPlaces_listEachPlaceOnceAndStarTogglesSaving() = runTest {
        val home = EntryLocation(label = "Home", source = LocationSource.MANUAL)
        entryRepository.createEntry(location = home, items = listOf(NewItemInput(description = "Toast")))
        entryRepository.createEntry(
            location = cafe.toEntryLocation(),
            items = listOf(NewItemInput(description = "Latte"))
        )
        savedPlaceRepository.savePlace(label = "home")
        val viewModel = viewModel()
        collect(viewModel)

        assertEquals(listOf("home"), viewModel.uiState.value.savedPlaces.map { it.label })
        // "Home" matches the saved "home" case-insensitively, so it only appears once, as a saved place.
        assertEquals(listOf("Ritual Coffee Roasters"), viewModel.uiState.value.recentLocations.map { it.label })

        viewModel.toggleSaved(cafe.toEntryLocation())
        assertTrue(viewModel.uiState.value.isSaved(cafe.toEntryLocation()))
        assertTrue(viewModel.uiState.value.recentLocations.isEmpty())

        viewModel.toggleSaved(viewModel.uiState.value.savedPlaces.first { it.label == "home" }.toEntryLocation())
        assertEquals(listOf("Ritual Coffee Roasters"), viewModel.uiState.value.savedPlaces.map { it.label })
        assertEquals(listOf("Home"), viewModel.uiState.value.recentLocations.map { it.label })
    }

    @Test
    fun search_runsOnlyOnExplicitSearchAndMapsEveryOutcome() = runTest {
        val viewModel = viewModel()
        collect(viewModel)

        viewModel.onQueryChange("  ritual  ")
        assertTrue("Typing must not hit the network", geocoder.searches.isEmpty())

        geocoder.searchResult = { OsmGeocodingResult.Success(listOf(cafe)) }
        viewModel.search()
        assertEquals("ritual", geocoder.searches.single().query)
        assertEquals(PlaceSearchState.Results(listOf(cafe)), viewModel.uiState.value.search)

        mapOf(
            OsmGeocodingResult.Disabled to PlaceSearchFailure.OFFLINE_ONLY,
            OsmGeocodingResult.RateLimited(Duration.ofSeconds(5)) to PlaceSearchFailure.RATE_LIMITED,
            OsmGeocodingResult.NetworkError to PlaceSearchFailure.NETWORK,
            OsmGeocodingResult.InvalidResponse to PlaceSearchFailure.INVALID_RESPONSE
        ).forEach { (result, failure) ->
            geocoder.searchResult = { result }
            viewModel.search()
            assertEquals(PlaceSearchState.Failed(failure), viewModel.uiState.value.search)
        }

        viewModel.onQueryChange("   ")
        viewModel.search()
        assertEquals(5, geocoder.searches.size)
    }

    @Test
    fun search_withoutGeocoderIsUnavailable() = runTest {
        val viewModel = LocationPickerViewModel(
            savedPlaceRepository,
            geocodingClient = null,
            deviceLocationProvider = null
        )
        collect(viewModel)

        viewModel.onQueryChange("Home")
        viewModel.search()

        assertFalse(viewModel.uiState.value.canSearch)
        assertFalse(viewModel.uiState.value.canUseCurrentLocation)
        assertEquals(PlaceSearchState.Idle, viewModel.uiState.value.search)
    }

    @Test
    fun newSearch_cancelsTheSupersededOne() = runTest {
        var firstCancelled = false
        val viewModel = viewModel()
        collect(viewModel)
        geocoder.searchResult = {
            try {
                awaitCancellation()
            } finally {
                firstCancelled = true
            }
        }
        viewModel.onQueryChange("rit")
        viewModel.search()
        assertEquals(PlaceSearchState.Searching, viewModel.uiState.value.search)

        geocoder.searchResult = { OsmGeocodingResult.Success(listOf(cafe)) }
        viewModel.onQueryChange("ritual")
        viewModel.search()

        assertTrue(firstCancelled)
        assertEquals(PlaceSearchState.Results(listOf(cafe)), viewModel.uiState.value.search)
    }

    @Test
    fun currentLocation_roundsToFixPrecisionNamesThePlaceAndBiasesSearch() = runTest {
        nextFix = DeviceLocationResult.Found(OsmCoordinate(37.7564512, -122.4214289), LocationPrecision.COARSE)
        geocoder.reverseResult = OsmGeocodingResult.Success(listOf(cafe))
        val viewModel = viewModel()
        collect(viewModel)

        viewModel.useCurrentLocation()

        val found = viewModel.uiState.value.currentLocation as CurrentLocationState.Found
        assertEquals(OsmCoordinate(37.7565, -122.4214), found.coordinate)
        assertEquals(LocationPrecision.COARSE, geocoder.reverses.single().precision)
        assertEquals(cafe, found.nearbyPlace)
        assertFalse(found.isLookingUp)
        assertEquals(cafe.toEntryLocation(LocationSource.CURRENT_LOCATION), found.toEntryLocation())

        viewModel.onQueryChange("coffee")
        viewModel.search()
        assertNotNull("Search near the fix", geocoder.searches.single().viewbox)

        // Without a nearby place (e.g. offline), the rounded coordinates become the location.
        geocoder.reverseResult = OsmGeocodingResult.NetworkError
        viewModel.useCurrentLocation()
        val unnamed = (viewModel.uiState.value.currentLocation as CurrentLocationState.Found).toEntryLocation()
        assertEquals("37.7565, -122.4214", unnamed.label)
        assertEquals(LocationSource.CURRENT_LOCATION, unnamed.source)
    }

    @Test
    fun currentLocation_reportsEachFailure() = runTest {
        val viewModel = viewModel()
        collect(viewModel)

        mapOf(
            DeviceLocationResult.PermissionDenied to CurrentLocationState.PermissionDenied(permanently = false),
            DeviceLocationResult.LocationDisabled to CurrentLocationState.LocationDisabled,
            DeviceLocationResult.Unavailable to CurrentLocationState.Unavailable
        ).forEach { (fix, state) ->
            nextFix = fix
            viewModel.useCurrentLocation()
            assertEquals(state, viewModel.uiState.value.currentLocation)
        }

        viewModel.onLocationPermissionDenied(permanently = true)
        assertEquals(CurrentLocationState.PermissionDenied(permanently = true), viewModel.uiState.value.currentLocation)
        assertTrue("No fix, so nothing to look up", geocoder.reverses.isEmpty())
    }

    @Test
    fun savedPlaceCustomLabel_overridesMatchedOsmLookupAndOfflineOnlyDisablesOnlineSearch() = runTest {
        val prefs = InMemoryLocationPreferencesStore()
        savedPlaceRepository.savePlace(
            label = "Work",
            address = "Valencia Street, San Francisco",
            latitude = cafe.coordinate.latitude,
            longitude = cafe.coordinate.longitude,
            osmType = cafe.osmType,
            osmId = cafe.osmId
        )
        val viewModel = LocationPickerViewModel(
            savedPlaceRepository = savedPlaceRepository,
            geocodingClient = geocoder,
            deviceLocationProvider = { nextFix },
            locationPreferencesStore = prefs
        )
        collect(viewModel)

        assertTrue(viewModel.uiState.value.canSearch)
        val resolvedSearch = viewModel.uiState.value.resolveDisplayLocation(cafe.toEntryLocation())
        assertEquals("Work", resolvedSearch.label)
        assertEquals(LocationSource.OSM_SEARCH, resolvedSearch.source)

        val resolvedCurrent = viewModel.uiState.value.resolveDisplayLocation(
            cafe.toEntryLocation(LocationSource.CURRENT_LOCATION)
        )
        assertEquals("Work", resolvedCurrent.label)
        assertEquals(LocationSource.CURRENT_LOCATION, resolvedCurrent.source)

        // Enabling offline-only mode hides search and skips reverse geocoding on current location.
        prefs.setOfflineOnly(true)
        assertFalse(viewModel.uiState.value.canSearch)

        nextFix = DeviceLocationResult.Found(cafe.coordinate, LocationPrecision.FINE)
        viewModel.useCurrentLocation()
        assertTrue("Offline-only mode must not call reverse geocode", geocoder.reverses.isEmpty())
        val found = viewModel.uiState.value.currentLocation as CurrentLocationState.Found
        assertFalse(found.isLookingUp)
        assertEquals(OsmSettings(offlineOnly = true), prefs.getSettings())
    }

    private fun viewModel() = LocationPickerViewModel(
        savedPlaceRepository = savedPlaceRepository,
        geocodingClient = geocoder,
        deviceLocationProvider = { nextFix }
    )

    private fun TestScope.collect(viewModel: LocationPickerViewModel) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
    }

    private class FakeGeocoder : OsmGeocodingClient {
        val searches = ArrayList<OsmSearchRequest>()
        val reverses = ArrayList<OsmReverseRequest>()
        var searchResult: suspend () -> OsmGeocodingResult = { OsmGeocodingResult.Success(emptyList()) }
        var reverseResult: OsmGeocodingResult = OsmGeocodingResult.Success(emptyList())

        override suspend fun search(request: OsmSearchRequest): OsmGeocodingResult {
            searches += request
            return searchResult()
        }

        override suspend fun reverse(request: OsmReverseRequest): OsmGeocodingResult {
            reverses += request
            return reverseResult
        }
    }
}
