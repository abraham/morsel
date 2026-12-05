package fyi.morsel.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlaceKey
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.location.DeviceLocationProvider
import fyi.morsel.data.location.DeviceLocationResult
import fyi.morsel.data.location.InMemoryLocationPreferencesStore
import fyi.morsel.data.location.LocationPreferencesStore
import fyi.morsel.data.osm.OsmGeocodingClient
import fyi.morsel.data.osm.OsmGeocodingResult
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmReverseRequest
import fyi.morsel.data.osm.OsmSearchRequest
import fyi.morsel.data.osm.OsmSettings
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.location.PlaceSearchFailure
import fyi.morsel.ui.location.PlaceSearchState
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PendingSavedPlaceUndo(val eventId: Long, val place: SavedPlace)

/**
 * In-memory editor state for adding or editing a saved place/label. Never written to
 * `SavedStateHandle` or `SharedPreferences`.
 */
data class SavedPlaceEditorState(
    val editingPlaceId: Long? = null,
    val label: String = "",
    val address: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val osmType: OsmElementType? = null,
    val osmId: Long? = null,
    val searchQuery: String = "",
    val searchState: PlaceSearchState = PlaceSearchState.Idle,
    val currentLocationState: CurrentLocationState = CurrentLocationState.Idle,
    val duplicateError: Boolean = false,
    val saveError: Boolean = false,
    val isSaving: Boolean = false
) {
    val isEditMode: Boolean
        get() = editingPlaceId != null

    val hasAttachedAddressOrCoords: Boolean
        get() = address.isNotBlank() || latitude != null || longitude != null || osmType != null || osmId != null

    val canSave: Boolean
        get() = !isSaving && label.trim().isNotEmpty()
}

private data class LocationsTransientState(
    val editor: SavedPlaceEditorState? = null,
    val pendingUndoDelete: PendingSavedPlaceUndo? = null,
    val serverDialogOpen: Boolean = false,
    val serverUrlInput: String = OsmSettings.DEFAULT_GEOCODING_BASE_URL,
    val serverUrlError: Boolean = false,
    val isSavingServerUrl: Boolean = false,
    val actionError: Boolean = false
)

data class LocationsSettingsUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val actionError: Boolean = false,
    val savedPlaces: List<SavedPlace> = emptyList(),
    val offlineOnly: Boolean = false,
    val geocodingBaseUrl: String = OsmSettings.DEFAULT_GEOCODING_BASE_URL,
    val canSearchOnline: Boolean = false,
    val canUseCurrentLocation: Boolean = false,
    val editor: SavedPlaceEditorState? = null,
    val pendingUndoDelete: PendingSavedPlaceUndo? = null,
    val serverDialogOpen: Boolean = false,
    val serverUrlInput: String = OsmSettings.DEFAULT_GEOCODING_BASE_URL,
    val serverUrlError: Boolean = false
) {
    val savedNormalizedLabels: Set<String>
        get() = savedPlaces.mapTo(HashSet()) { it.label.trim().lowercase(Locale.ROOT) }
}

class LocationsSettingsViewModel(
    private val savedPlaceRepository: SavedPlaceRepository,
    private val locationPreferencesStore: LocationPreferencesStore = InMemoryLocationPreferencesStore(),
    private val geocodingClient: OsmGeocodingClient? = null,
    private val deviceLocationProvider: DeviceLocationProvider? = null
) : ViewModel() {
    private val transientState = MutableStateFlow(LocationsTransientState())
    private val retryTrigger = MutableStateFlow(0L)
    private var nextUndoEventId = 0L
    private var searchJob: Job? = null
    private var locationJob: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<LocationsSettingsUiState> = retryTrigger.flatMapLatest {
        combine(
            savedPlaceRepository.observeSavedPlaces(),
            locationPreferencesStore.settings,
            transientState
        ) { savedPlaces, osmSettings, transient ->
            LocationsSettingsUiState(
                isLoading = false,
                loadError = false,
                actionError = transient.actionError,
                savedPlaces = savedPlaces,
                offlineOnly = osmSettings.offlineOnly,
                geocodingBaseUrl = osmSettings.geocodingBaseUrl,
                canSearchOnline = geocodingClient != null && !osmSettings.offlineOnly,
                canUseCurrentLocation = deviceLocationProvider != null,
                editor = transient.editor,
                pendingUndoDelete = transient.pendingUndoDelete,
                serverDialogOpen = transient.serverDialogOpen,
                serverUrlInput = transient.serverUrlInput,
                serverUrlError = transient.serverUrlError
            )
        }.catch { e ->
            if (e is CancellationException) throw e
            emit(LocationsSettingsUiState(isLoading = false, loadError = true))
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = LocationsSettingsUiState(
            isLoading = true,
            offlineOnly = locationPreferencesStore.settings.value.offlineOnly,
            geocodingBaseUrl = locationPreferencesStore.settings.value.geocodingBaseUrl,
            canSearchOnline = geocodingClient != null && !locationPreferencesStore.settings.value.offlineOnly,
            canUseCurrentLocation = deviceLocationProvider != null
        )
    )

    init {
        loadSettings()
    }

    fun retryLoad() {
        retryTrigger.update { it + 1L }
        loadSettings()
    }

    fun dismissActionError() {
        transientState.update { it.copy(actionError = false) }
    }

    private fun loadSettings() {
        viewModelScope.launch {
            try {
                locationPreferencesStore.getSettings()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep cached/default geocoding settings if preferences read fails.
            }
        }
    }

    fun openCreateEditor(prefillLabel: String = "") {
        cancelLookups()
        transientState.update {
            it.copy(
                editor = SavedPlaceEditorState(
                    label = prefillLabel.take(OsmPlace.MAX_LABEL_LENGTH)
                )
            )
        }
    }

    fun openEditEditor(place: SavedPlace) {
        cancelLookups()
        transientState.update {
            it.copy(
                editor = SavedPlaceEditorState(
                    editingPlaceId = place.id,
                    label = place.label,
                    address = place.address.orEmpty(),
                    latitude = place.latitude,
                    longitude = place.longitude,
                    osmType = place.osmType,
                    osmId = place.osmId
                )
            )
        }
    }

    fun dismissEditor() {
        cancelLookups()
        transientState.update { it.copy(editor = null) }
    }

    fun onEditorLabelChange(text: String) {
        updateEditor {
            it.copy(
                label = text.take(OsmPlace.MAX_LABEL_LENGTH),
                duplicateError = false,
                saveError = false
            )
        }
    }

    fun onEditorAddressChange(text: String) {
        updateEditor {
            val trimmed = text.take(OsmPlace.MAX_ADDRESS_LENGTH)
            it.copy(
                address = trimmed,
                duplicateError = false,
                saveError = false
            )
        }
    }

    fun onEditorClearAddressAndCoords() {
        cancelLookups()
        updateEditor {
            it.copy(
                address = "",
                latitude = null,
                longitude = null,
                osmType = null,
                osmId = null,
                searchQuery = "",
                searchState = PlaceSearchState.Idle,
                currentLocationState = CurrentLocationState.Idle,
                duplicateError = false,
                saveError = false
            )
        }
    }

    fun onEditorSearchQueryChange(text: String) {
        updateEditor { it.copy(searchQuery = text.take(OsmSearchRequest.MAX_QUERY_LENGTH)) }
    }

    fun searchOsmForEditor() {
        val client = geocodingClient ?: return
        val query = transientState.value.editor?.searchQuery?.trim().orEmpty()
        if (query.isEmpty()) return

        searchJob?.cancel()
        updateEditor { it.copy(searchState = PlaceSearchState.Searching) }
        searchJob = viewModelScope.launch {
            val nextState = try {
                when (val result = client.search(OsmSearchRequest(query))) {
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
            updateEditor { it.copy(searchState = nextState) }
        }
    }

    fun onSelectSearchPlace(place: OsmPlace) {
        updateEditor { current ->
            val preservedLabel = current.label.trim()
            val nextLabel = preservedLabel.ifEmpty { place.label }
            val nextAddress = buildAttachedAddress(
                chosenLabel = nextLabel,
                placeLabel = place.label,
                placeAddress = place.address
            )
            current.copy(
                label = nextLabel.take(OsmPlace.MAX_LABEL_LENGTH),
                address = nextAddress,
                latitude = place.coordinate.latitude,
                longitude = place.coordinate.longitude,
                osmType = place.osmType,
                osmId = place.osmId,
                searchState = PlaceSearchState.Idle,
                searchQuery = "",
                duplicateError = false,
                saveError = false
            )
        }
    }

    fun useCurrentLocationForEditor() {
        val provider = deviceLocationProvider ?: return
        locationJob?.cancel()
        updateEditor { it.copy(currentLocationState = CurrentLocationState.Locating) }
        locationJob = viewModelScope.launch {
            val next = try {
                when (val fix = provider.currentLocation()) {
                    is DeviceLocationResult.Found -> {
                        val coordinate = fix.coordinate.rounded(fix.precision)
                        val offlineOnly = try {
                            locationPreferencesStore.getSettings().offlineOnly
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            locationPreferencesStore.settings.value.offlineOnly
                        }
                        val client = geocodingClient?.takeUnless { offlineOnly }
                        updateEditor {
                            it.copy(
                                currentLocationState = CurrentLocationState.Found(
                                    coordinate = coordinate,
                                    precision = fix.precision,
                                    nearbyPlace = null,
                                    isLookingUp = client != null
                                )
                            )
                        }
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
            updateEditor { it.copy(currentLocationState = next) }
        }
    }

    fun onEditorLocationPermissionDenied(permanently: Boolean) {
        locationJob?.cancel()
        updateEditor { it.copy(currentLocationState = CurrentLocationState.PermissionDenied(permanently)) }
    }

    fun onApplyCurrentLocation(found: CurrentLocationState.Found) {
        val nearby = found.nearbyPlace
        updateEditor { current ->
            val preservedLabel = current.label.trim()
            val fallbackLabel = nearby?.label ?: found.coordinate.displayLabel()
            val nextLabel = preservedLabel.ifEmpty { fallbackLabel }
            val nextAddress = if (nearby != null) {
                buildAttachedAddress(
                    chosenLabel = nextLabel,
                    placeLabel = nearby.label,
                    placeAddress = nearby.address
                )
            } else {
                current.address.ifBlank { found.coordinate.displayLabel() }
            }
            current.copy(
                label = nextLabel.take(OsmPlace.MAX_LABEL_LENGTH),
                address = nextAddress,
                latitude = nearby?.coordinate?.latitude ?: found.coordinate.latitude,
                longitude = nearby?.coordinate?.longitude ?: found.coordinate.longitude,
                osmType = nearby?.osmType,
                osmId = nearby?.osmId,
                currentLocationState = CurrentLocationState.Idle,
                duplicateError = false,
                saveError = false
            )
        }
    }

    fun saveEditor() {
        var editorSnapshot: SavedPlaceEditorState? = null
        updateEditor { current ->
            if (!current.canSave) {
                current
            } else {
                editorSnapshot = current
                current.copy(isSaving = true, duplicateError = false, saveError = false)
            }
        }
        val editor = editorSnapshot ?: return
        val trimmedLabel = editor.label.trim()
        val trimmedAddress = editor.address.trim().takeIf { it.isNotEmpty() }

        viewModelScope.launch {
            var completed = false
            try {
                val candidateKey = PlaceKey.of(
                    label = trimmedLabel,
                    latitude = editor.latitude,
                    longitude = editor.longitude,
                    osmType = editor.osmType,
                    osmId = editor.osmId
                )
                val duplicate = savedPlaceRepository.findDuplicate(
                    placeKey = candidateKey,
                    excludePlaceId = editor.editingPlaceId
                )
                if (duplicate != null) {
                    updateEditor { it.copy(isSaving = false, duplicateError = true) }
                    completed = true
                    return@launch
                }

                val editingId = editor.editingPlaceId
                if (editingId == null) {
                    savedPlaceRepository.savePlace(
                        label = trimmedLabel,
                        address = trimmedAddress,
                        latitude = editor.latitude,
                        longitude = editor.longitude,
                        osmType = editor.osmType,
                        osmId = editor.osmId
                    )
                } else {
                    savedPlaceRepository.updateSavedPlace(
                        placeId = editingId,
                        label = trimmedLabel,
                        address = trimmedAddress,
                        latitude = editor.latitude,
                        longitude = editor.longitude,
                        osmType = editor.osmType,
                        osmId = editor.osmId
                    )
                }
                cancelLookups()
                transientState.update { it.copy(editor = null) }
                completed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                updateEditor { it.copy(isSaving = false, saveError = true) }
                completed = true
            } finally {
                if (!completed) {
                    updateEditor { it.copy(isSaving = false) }
                }
            }
        }
    }

    fun deletePlace(placeId: Long) {
        viewModelScope.launch {
            try {
                val deleted = savedPlaceRepository.deleteSavedPlaceReturning(placeId) ?: return@launch
                nextUndoEventId += 1L
                transientState.update { state ->
                    val nextEditor = if (state.editor?.editingPlaceId == placeId) null else state.editor
                    state.copy(
                        editor = nextEditor,
                        pendingUndoDelete = PendingSavedPlaceUndo(nextUndoEventId, deleted),
                        actionError = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun undoDelete() {
        val pending = transientState.value.pendingUndoDelete ?: return
        transientState.update { it.copy(pendingUndoDelete = null) }
        viewModelScope.launch {
            try {
                savedPlaceRepository.restoreSavedPlace(pending.place)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun dismissUndo(eventId: Long) {
        transientState.update { state ->
            if (state.pendingUndoDelete?.eventId == eventId) state.copy(pendingUndoDelete = null) else state
        }
    }

    fun setOfflineOnly(offlineOnly: Boolean) {
        viewModelScope.launch {
            try {
                locationPreferencesStore.setOfflineOnly(offlineOnly)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun openServerDialog() {
        val currentUrl = locationPreferencesStore.settings.value.geocodingBaseUrl
        transientState.update {
            it.copy(
                serverDialogOpen = true,
                serverUrlInput = currentUrl,
                serverUrlError = false,
                isSavingServerUrl = false
            )
        }
    }

    fun dismissServerDialog() {
        transientState.update { it.copy(serverDialogOpen = false, serverUrlError = false, isSavingServerUrl = false) }
    }

    fun onServerUrlInputChange(text: String) {
        transientState.update { it.copy(serverUrlInput = text, serverUrlError = false) }
    }

    fun saveServerUrl() {
        var input: String? = null
        transientState.update { state ->
            if (state.isSavingServerUrl) {
                state
            } else {
                input = state.serverUrlInput.trim()
                state.copy(isSavingServerUrl = true, serverUrlError = false)
            }
        }
        val urlToSave = input ?: return
        viewModelScope.launch {
            try {
                locationPreferencesStore.setGeocodingBaseUrl(urlToSave)
                transientState.update {
                    it.copy(serverDialogOpen = false, serverUrlError = false, isSavingServerUrl = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                transientState.update { it.copy(serverUrlError = true, isSavingServerUrl = false) }
            } catch (_: Exception) {
                transientState.update { it.copy(serverUrlError = true, isSavingServerUrl = false) }
            }
        }
    }

    fun resetServerUrl() {
        viewModelScope.launch {
            try {
                val reset = locationPreferencesStore.resetGeocodingBaseUrl()
                transientState.update {
                    it.copy(
                        serverDialogOpen = false,
                        serverUrlInput = reset.geocodingBaseUrl,
                        serverUrlError = false,
                        isSavingServerUrl = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true, isSavingServerUrl = false) }
            }
        }
    }

    private fun updateEditor(transform: (SavedPlaceEditorState) -> SavedPlaceEditorState) {
        transientState.update { state ->
            val current = state.editor ?: return@update state
            state.copy(editor = transform(current))
        }
    }

    private fun cancelLookups() {
        searchJob?.cancel()
        searchJob = null
        locationJob?.cancel()
        locationJob = null
    }

    private fun buildAttachedAddress(chosenLabel: String, placeLabel: String, placeAddress: String?): String =
        listOfNotNull(
            placeLabel.takeIf { !it.equals(chosenLabel, ignoreCase = true) },
            placeAddress?.takeIf { it.isNotBlank() && !it.equals(chosenLabel, ignoreCase = true) }
        )
            .distinctBy { it.lowercase(Locale.ROOT) }
            .joinToString(separator = ", ")
            .take(OsmPlace.MAX_ADDRESS_LENGTH)

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            savedPlaceRepository: SavedPlaceRepository,
            locationPreferencesStore: LocationPreferencesStore,
            geocodingClient: OsmGeocodingClient?,
            deviceLocationProvider: DeviceLocationProvider?
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LocationsSettingsViewModel(
                    savedPlaceRepository = savedPlaceRepository,
                    locationPreferencesStore = locationPreferencesStore,
                    geocodingClient = geocodingClient,
                    deviceLocationProvider = deviceLocationProvider
                )
            }
        }
    }
}
