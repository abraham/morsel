package fyi.morsel.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies

@Composable
internal fun LocationsSettingsDestination(dependencies: AppDependencies, onNavigateBack: () -> Unit) {
    val savedPlaceRepository = dependencies.savedPlaceRepository
    if (savedPlaceRepository == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }

    val viewModel: LocationsSettingsViewModel = viewModel(
        factory = LocationsSettingsViewModel.factory(
            savedPlaceRepository = savedPlaceRepository,
            locationPreferencesStore = dependencies.locationPreferencesStore,
            geocodingClient = dependencies.geocodingClient,
            deviceLocationProvider = dependencies.deviceLocationProvider
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LocationsSettingsScreen(
        uiState = uiState,
        callbacks = LocationsSettingsCallbacks(
            onOpenCreatePlace = viewModel::openCreateEditor,
            onOpenEditPlace = viewModel::openEditEditor,
            onDismissEditor = viewModel::dismissEditor,
            onEditorLabelChange = viewModel::onEditorLabelChange,
            onEditorAddressChange = viewModel::onEditorAddressChange,
            onEditorClearAddressAndCoords = viewModel::onEditorClearAddressAndCoords,
            onEditorSearchQueryChange = viewModel::onEditorSearchQueryChange,
            onSearchOsmForEditor = viewModel::searchOsmForEditor,
            onSelectSearchPlace = viewModel::onSelectSearchPlace,
            onUseCurrentLocationForEditor = viewModel::useCurrentLocationForEditor,
            onEditorLocationPermissionDenied = viewModel::onEditorLocationPermissionDenied,
            onApplyCurrentLocation = viewModel::onApplyCurrentLocation,
            onSaveEditor = viewModel::saveEditor,
            onDeletePlace = viewModel::deletePlace,
            onUndoDelete = viewModel::undoDelete,
            onDismissUndo = viewModel::dismissUndo,
            onOfflineOnlyChange = viewModel::setOfflineOnly,
            onOpenServerDialog = viewModel::openServerDialog,
            onDismissServerDialog = viewModel::dismissServerDialog,
            onServerUrlInputChange = viewModel::onServerUrlInputChange,
            onSaveServerUrl = viewModel::saveServerUrl,
            onResetServerUrl = viewModel::resetServerUrl,
            onDismissActionError = viewModel::dismissActionError,
            onRetryLoad = viewModel::retryLoad,
            onNavigateBack = onNavigateBack
        )
    )
}
