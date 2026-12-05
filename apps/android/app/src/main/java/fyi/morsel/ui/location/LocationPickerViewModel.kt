package fyi.morsel.ui.location

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.LocationSource
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.location.DeviceLocationResult
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.location.LocationPreferencesStore
import fyi.morsel.data.osm.LocationPrecision
import fyi.morsel.data.osm.OsmBoundingBox
import fyi.morsel.data.osm.OsmCoordinate
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmReverseRequest
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.data.placeKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PlaceSearchFailure {
    OFFLINE_ONLY,
    RATE_LIMITED,
    NETWORK,
    INVALID_RESPONSE
}

sealed interface PlaceSearchState {
    data object Idle : PlaceSearchState

    data object Searching : PlaceSearchState

    data class Results(val places: List<OsmPlace>) : PlaceSearchState

    data class Failed(val reason: PlaceSearchFailure) : PlaceSearchState
}

sealed interface CurrentLocationState {
    data object Idle : CurrentLocationState

    data object Locating : CurrentLocationState

    /** [nearbyPlace] is the reverse-geocoded place at the fix, when lookups are possible and one was found. */
    data class Found(
        val coordinate: OsmCoordinate,
        val precision: LocationPrecision,
        val nearbyPlace: OsmPlace?,
        val isLookingUp: Boolean
    ) : CurrentLocationState {
        fun toEntryLocation(): EntryLocation = nearbyPlace?.toEntryLocation(LocationSource.CURRENT_LOCATION)
            ?: EntryLocation(
                label = coordinate.displayLabel(),
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                source = LocationSource.CURRENT_LOCATION
            )
    }

    /** [permanently] means Android won't ask again, so only Settings can grant it. */
    data class PermissionDenied(val permanently: Boolean) : CurrentLocationState

    data object LocationDisabled : CurrentLocationState

    data object Unavailable : CurrentLocationState
}

data class LocationPickerUiState(
    val isLoading: Boolean = false,
    val query: String = "",
    val canSearch: Boolean = false,
    val canUseCurrentLocation: Boolean = false,
    val search: PlaceSearchState = PlaceSearchState.Idle,
    val currentLocation: CurrentLocationState = CurrentLocationState.Idle,
    val savedPlaces: List<SavedPlace> = emptyList(),
    /** Recently used locations that aren't already saved places. */
    val recentLocations: List<EntryLocation> = emptyList(),
    val savedKeys: Set<PlaceKey> = emptySet(),
    val savedByKey: Map<PlaceKey, SavedPlace> = emptyMap()
) {
    fun isSaved(location: EntryLocation): Boolean = location.placeKey() in savedKeys

    /**
     * When [location] matches an existing [SavedPlace] by [PlaceKey], surfaces the user's custom
     * label and saved address while keeping [location]'s source (e.g. `CURRENT_LOCATION`).
     */
    fun resolveDisplayLocation(location: EntryLocation): EntryLocation {
        val matched = savedByKey[location.placeKey()] ?: return location
        return location.copy(
            label = matched.label,
            address = matched.address ?: location.address
        )
    }
}

/**
 * Backs the location picker. The search query and any device fix only live in memory: nothing here is
 * written to disk until the user picks a place for an entry or saves one.
 */
class LocationPickerViewModel(
    private val savedPlaceRepository: SavedPlaceRepository?,
    private val geocodingClient: OsmGeocodingClient?,
    private val deviceLocationProvider: DeviceLocationProvider?,
    private val locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore()
) : ViewModel() {
    private val query = MutableStateFlow("")
    private val recentLocations = MutableStateFlow<List<EntryLocation>>(emptyList())
    private val initialLoadDone = MutableStateFlow(false)
    private val search = MutableStateFlow<PlaceSearchState>(PlaceSearchState.Idle)
    private val currentLocation = MutableStateFlow<CurrentLocationState>(CurrentLocationState.Idle)
    private var searchJob: Job? = null
    private var locationJob: Job? = null

    private val initialState = LocationPickerUiState(
        isLoading = true,
        canSearch = geocodingClient != null && !locationPreferencesStore.settings.value.offlineOnly,
        canUseCurrentLocation = deviceLocationProvider != null
    )

    val uiState: StateFlow<LocationPickerUiState> = combine(
        query,
        search,
        currentLocation,
        combine(
            savedPlaceRepository?.observeSavedPlaces()?.catch { e ->
                if (e is CancellationException) throw e
                emit(emptyList())
            } ?: flowOf(emptyList()),
            recentLocations,
            initialLoadDone
        ) { saved, recent, loaded -> Triple(saved, recent, loaded) },
        locationPreferencesStore.settings
    ) { query, search, current, (saved, recent, loaded), osmSettings ->
        val savedByKey = saved.associateBy { it.placeKey() }
        val savedKeys = savedByKey.keys
        initialState.copy(
            isLoading = !loaded,
            query = query,
            canSearch = geocodingClient != null && !osmSettings.offlineOnly,
            search = search,
            currentLocation = current,
            savedPlaces = saved,
            recentLocations = recent.filterNot { it.placeKey() in savedKeys },
            savedKeys = savedKeys,
            savedByKey = savedByKey
        )
    }
        .catch { e ->
            if (e is CancellationException) throw e
            emit(initialState.copy(isLoading = false))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), initialState)

    init {
        viewModelScope.launch {
            try {
                locationPreferencesStore.getSettings()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep cached/default settings if preferences read fails.
            }
            recentLocations.value = try {
                savedPlaceRepository?.getRecentLocations().orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Recents are a convenience; manual entry and search still work without them.
                emptyList()
            }
            initialLoadDone.value = true
        }
    }

    fun onQueryChange(text: String) {
        query.value = text.take(OsmSearchRequest.MAX_QUERY_LENGTH)
    }

    /** Runs only on an explicit Search action, never per keystroke. A new search cancels the previous one. */
    fun search() {
        val client = geocodingClient ?: return
        val text = query.value.trim()
        if (text.isEmpty()) return
        searchJob?.cancel()
        search.value = PlaceSearchState.Searching
        val bias = (currentLocation.value as? CurrentLocationState.Found)?.coordinate?.let(::viewboxAround)
        searchJob = viewModelScope.launch {
            search.value = try {
                when (val result = client.search(OsmSearchRequest(text, viewbox = bias))) {
                    is OsmGeocodingResult.Success -> PlaceSearchState.Results(result.places)
                    OsmGeocodingResult.Disabled -> PlaceSearchState.Failed(PlaceSearchFailure.OFFLINE_ONLY)
                    is OsmGeocodingResult.RateLimited -> PlaceSearchState.Failed(PlaceSearchFailure.RATE_LIMITED)
                    OsmGeocodingResult.NetworkError -> PlaceSearchState.Failed(PlaceSearchFailure.NETWORK)
                    OsmGeocodingResult.InvalidResponse -> PlaceSearchState.Failed(PlaceSearchFailure.INVALID_RESPONSE)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PlaceSearchState.Failed(PlaceSearchFailure.NETWORK)
            }
        }
    }

    /** Call once location permission is granted; reads one fix and looks up the place there. */
    fun useCurrentLocation() {
        val provider = deviceLocationProvider ?: return
        locationJob?.cancel()
        currentLocation.value = CurrentLocationState.Locating
        locationJob = viewModelScope.launch {
            currentLocation.value = try {
                when (val fix = provider.currentLocation()) {
                    is DeviceLocationResult.Found -> {
                        // Never keep more precision than the fix (or the permission) supports.
                        val coordinate = fix.coordinate.rounded(fix.precision)
                        val offlineOnly = try {
                            locationPreferencesStore.getSettings().offlineOnly
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            locationPreferencesStore.settings.value.offlineOnly
                        }
                        val client = geocodingClient?.takeUnless { offlineOnly }
                        currentLocation.value = CurrentLocationState.Found(
                            coordinate = coordinate,
                            precision = fix.precision,
                            nearbyPlace = null,
                            isLookingUp = client != null
                        )
                        val nearby = try {
                            client?.reverse(OsmReverseRequest(coordinate, fix.precision))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        CurrentLocationState.Found(
                            coordinate = coordinate,
                            precision = fix.precision,
                            nearbyPlace = (nearby as? OsmGeocodingResult.Success)?.places?.firstOrNull(),
                            isLookingUp = false
                        )
                    }

                    DeviceLocationResult.PermissionDenied -> CurrentLocationState.PermissionDenied(permanently = false)

                    DeviceLocationResult.LocationDisabled -> CurrentLocationState.LocationDisabled

                    DeviceLocationResult.Unavailable -> CurrentLocationState.Unavailable
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CurrentLocationState.Unavailable
            }
        }
    }

    fun onLocationPermissionDenied(permanently: Boolean) {
        locationJob?.cancel()
        currentLocation.value = CurrentLocationState.PermissionDenied(permanently)
    }

    /** Saves [location] as a reusable place, or removes the saved place it matches. */
    fun toggleSaved(location: EntryLocation) {
        val repo = savedPlaceRepository ?: return
        viewModelScope.launch {
            try {
                val key = location.placeKey()
                val match = repo.observeSavedPlaces().first().firstOrNull { it.placeKey() == key }
                if (match != null) {
                    repo.deleteSavedPlace(match.id)
                } else {
                    repo.savePlace(
                        label = location.label,
                        address = location.address,
                        latitude = location.latitude,
                        longitude = location.longitude,
                        osmType = location.osmType,
                        osmId = location.osmId
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best effort: the star simply doesn't change, and the place can still be picked.
            }
        }
    }

    private fun viewboxAround(center: OsmCoordinate): OsmBoundingBox? {
        val west = center.longitude - SEARCH_BIAS_DEGREES
        val east = center.longitude + SEARCH_BIAS_DEGREES
        val south = center.latitude - SEARCH_BIAS_DEGREES
        val north = center.latitude + SEARCH_BIAS_DEGREES
        // Near the poles or the antimeridian, search unbiased rather than with a wrapped box.
        if (west < -180.0 || east > 180.0 || south < -90.0 || north > 90.0) return null
        return OsmBoundingBox(west = west, south = south, east = east, north = north)
    }

    companion object {
        /** ~11 km around the device fix; only biases results, it doesn't exclude farther places. */
        private const val SEARCH_BIAS_DEGREES = 0.1
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            savedPlaceRepository: SavedPlaceRepository?,
            geocodingClient: OsmGeocodingClient?,
            deviceLocationProvider: DeviceLocationProvider?,
            locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LocationPickerViewModel(
                    savedPlaceRepository = savedPlaceRepository,
                    geocodingClient = geocodingClient,
                    deviceLocationProvider = deviceLocationProvider,
                    locationPreferencesStore = locationPreferencesStore
                )
            }
        }
    }
}
