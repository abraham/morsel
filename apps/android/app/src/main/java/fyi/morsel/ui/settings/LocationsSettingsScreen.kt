package fyi.morsel.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.MorselSectionHeader
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.util.Locale

@Immutable
data class LocationsSettingsCallbacks(
    val onOpenCreatePlace: (prefillLabel: String) -> Unit = {},
    val onOpenEditPlace: (SavedPlace) -> Unit = {},
    val onDismissEditor: () -> Unit = {},
    val onEditorLabelChange: (String) -> Unit = {},
    val onEditorAddressChange: (String) -> Unit = {},
    val onEditorClearAddressAndCoords: () -> Unit = {},
    val onEditorSearchQueryChange: (String) -> Unit = {},
    val onSearchOsmForEditor: () -> Unit = {},
    val onSelectSearchPlace: (OsmPlace) -> Unit = {},
    val onUseCurrentLocationForEditor: () -> Unit = {},
    val onEditorLocationPermissionDenied: (permanently: Boolean) -> Unit = {},
    val onApplyCurrentLocation: (CurrentLocationState.Found) -> Unit = {},
    val onSaveEditor: () -> Unit = {},
    val onDeletePlace: (Long) -> Unit = {},
    val onUndoDelete: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onOfflineOnlyChange: (Boolean) -> Unit = {},
    val onOpenServerDialog: () -> Unit = {},
    val onDismissServerDialog: () -> Unit = {},
    val onServerUrlInputChange: (String) -> Unit = {},
    val onSaveServerUrl: () -> Unit = {},
    val onResetServerUrl: () -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onNavigateBack: () -> Unit = {}
)

@Composable
fun LocationsSettingsScreen(
    uiState: LocationsSettingsUiState,
    callbacks: LocationsSettingsCallbacks,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val deletedMessage = stringResource(R.string.locations_deleted_snackbar)
    val undoLabel = stringResource(R.string.action_undo)
    val actionErrorMessage = stringResource(R.string.action_error_generic)

    val starterLabels = listOf(
        stringResource(R.string.locations_starter_home),
        stringResource(R.string.locations_starter_work),
        stringResource(R.string.locations_starter_gym),
        stringResource(R.string.locations_starter_school)
    )
    val availableStarters = remember(starterLabels, uiState.savedPlaces) {
        val existing = uiState.savedNormalizedLabels
        starterLabels.filterNot { it.trim().lowercase(Locale.ROOT) in existing }
    }

    LaunchedEffect(uiState.pendingUndoDelete?.eventId) {
        val pending = uiState.pendingUndoDelete ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = deletedMessage,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoDelete()
            SnackbarResult.Dismissed -> callbacks.onDismissUndo(pending.eventId)
        }
    }

    LaunchedEffect(uiState.actionError) {
        if (!uiState.actionError) return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = actionErrorMessage,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissActionError()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_locations_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = callbacks.onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        floatingActionButton = {
            if (!uiState.isLoading && !uiState.loadError) {
                ExtendedFloatingActionButton(
                    onClick = { callbacks.onOpenCreatePlace("") },
                    icon = { Icon(imageVector = Icons.Filled.Add, contentDescription = null) },
                    text = { Text(text = stringResource(R.string.locations_add_place)) }
                )
            }
        }
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }
        if (uiState.loadError) {
            MorselLoadErrorState(
                onRetry = callbacks.onRetryLoad,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
            return@Scaffold
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = MaxContentWidth),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item(key = "saved_header") {
                    MorselSectionHeader(
                        title = stringResource(R.string.locations_section_saved),
                        trailingContent = if (uiState.savedPlaces.isNotEmpty()) {
                            {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.locations_saved_count_badge,
                                        uiState.savedPlaces.size,
                                        uiState.savedPlaces.size
                                    ),
                                    style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            null
                        }
                    )
                }

                if (availableStarters.isNotEmpty()) {
                    item(key = "starter_labels") {
                        StarterLabelsStrip(
                            starters = availableStarters,
                            onSelectStarter = callbacks.onOpenCreatePlace
                        )
                    }
                }

                if (uiState.savedPlaces.isEmpty()) {
                    item(key = "empty_places") {
                        MorselCard {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.locations_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = stringResource(R.string.locations_empty_body),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FilledTonalButton(
                                    onClick = { callbacks.onOpenCreatePlace("") },
                                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                                ) {
                                    Text(text = stringResource(R.string.locations_add_place))
                                }
                            }
                        }
                    }
                } else {
                    items(uiState.savedPlaces, key = { "place_${it.id}" }) { place ->
                        SavedPlaceCard(
                            place = place,
                            onEdit = { callbacks.onOpenEditPlace(place) },
                            onDelete = { callbacks.onDeletePlace(place.id) }
                        )
                    }
                }

                item(key = "osm_section_header") {
                    Spacer(modifier = Modifier.height(8.dp))
                    MorselSectionHeader(title = stringResource(R.string.locations_section_osm))
                }

                item(key = "osm_settings_card") {
                    OsmLookupSettingsCard(
                        offlineOnly = uiState.offlineOnly,
                        geocodingBaseUrl = uiState.geocodingBaseUrl,
                        onOfflineOnlyChange = callbacks.onOfflineOnlyChange,
                        onOpenServerDialog = callbacks.onOpenServerDialog
                    )
                }

                item(key = "privacy_footer") {
                    Text(
                        text = stringResource(R.string.locations_privacy_footer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    uiState.editor?.let { editor ->
        SavedPlaceEditorSheet(
            editor = editor,
            canSearchOnline = uiState.canSearchOnline,
            canUseCurrentLocation = uiState.canUseCurrentLocation,
            callbacks = callbacks
        )
    }

    if (uiState.serverDialogOpen) {
        GeocodingServerDialog(
            urlInput = uiState.serverUrlInput,
            hasError = uiState.serverUrlError,
            onUrlInputChange = callbacks.onServerUrlInputChange,
            onSave = callbacks.onSaveServerUrl,
            onReset = callbacks.onResetServerUrl,
            onDismiss = callbacks.onDismissServerDialog
        )
    }
}

@Composable
private fun StarterLabelsStrip(starters: List<String>, onSelectStarter: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.locations_quick_labels_hint),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(starters, key = { it }) { label ->
                AssistChip(
                    onClick = { onSelectStarter(label) },
                    label = { Text(text = label) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun SavedPlaceCard(place: SavedPlace, onEdit: () -> Unit, onDelete: () -> Unit) {
    val dismissState = rememberSwipeToDismissBoxState()
    val deleteCd = stringResource(R.string.locations_delete_place_cd, place.label)
    val editCd = stringResource(R.string.locations_edit_place_cd, place.label)
    val isHome = place.label.trim().equals("home", ignoreCase = true)

    SwipeToDismissBox(
        state = dismissState,
        modifier = Modifier.clip(MaterialTheme.shapes.large),
        enableDismissFromStartToEnd = false,
        onDismiss = { direction ->
            if (direction == SwipeToDismissBoxValue.EndToStart) {
                onDelete()
            }
        },
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    ) {
        MorselCard(
            onClick = onEdit,
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            modifier = Modifier.semantics {
                customActions = listOf(
                    CustomAccessibilityAction(editCd) {
                        onEdit()
                        true
                    },
                    CustomAccessibilityAction(deleteCd) {
                        onDelete()
                        true
                    }
                )
            }
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isHome) Icons.Filled.Home else Icons.Filled.Place,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = place.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = place.address ?: stringResource(R.string.locations_label_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = deleteCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun OsmLookupSettingsCard(
    offlineOnly: Boolean,
    geocodingBaseUrl: String,
    onOfflineOnlyChange: (Boolean) -> Unit,
    onOpenServerDialog: () -> Unit
) {
    val toggleTitle = stringResource(R.string.locations_offline_only_title)
    MorselCard(
        contentPadding = PaddingValues(vertical = 6.dp),
        verticalSpacing = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 64.dp)
                .clickable(
                    role = Role.Switch,
                    onClick = { onOfflineOnlyChange(!offlineOnly) }
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = toggleTitle
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = toggleTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.locations_offline_only_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = offlineOnly,
                onCheckedChange = null
            )
        }

        if (!offlineOnly) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 64.dp)
                    .clickable(onClick = onOpenServerDialog)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.locations_server_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = geocodingBaseUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun LocationsSettingsScreenPreview() {
    val now = Instant.parse("2026-11-23T12:00:00Z")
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
                ),
                SavedPlace(
                    id = 3L,
                    label = "Ritual Coffee Roasters",
                    address = "Valencia Street, San Francisco",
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
