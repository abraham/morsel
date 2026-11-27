package fyi.morsel.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import fyi.morsel.R
import fyi.morsel.data.SavedPlace
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselSectionHeader
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.common.openAppSettings
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.location.PlaceSearchFailure
import fyi.morsel.ui.location.PlaceSearchState
import fyi.morsel.ui.theme.MorselTheme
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
            if (!uiState.isLoading) {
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SavedPlaceEditorSheet(
    editor: SavedPlaceEditorState,
    canSearchOnline: Boolean,
    canUseCurrentLocation: Boolean,
    callbacks: LocationsSettingsCallbacks
) {
    val sheetState = rememberBottomSheetState(
        SheetValue.Hidden,
        setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    val context = LocalContext.current
    val activity = LocalActivity.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            callbacks.onUseCurrentLocationForEditor()
        } else {
            val canAskAgain = activity != null && (
                ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) ||
                    ActivityCompat.shouldShowRequestPermissionRationale(
                        activity,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            callbacks.onEditorLocationPermissionDenied(!canAskAgain)
        }
    }

    ModalBottomSheet(
        onDismissRequest = callbacks.onDismissEditor,
        sheetState = sheetState,
        dragHandle = null
    ) {
        ExcludeModalWindowFromAutofill()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = stringResource(
                    if (editor.isEditMode) {
                        R.string.locations_editor_title_edit
                    } else {
                        R.string.locations_editor_title_new
                    }
                ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() }
            )

            if (editor.duplicateError) {
                MorselErrorBanner(message = stringResource(R.string.locations_editor_duplicate_error))
            } else if (editor.saveError) {
                MorselErrorBanner(message = stringResource(R.string.locations_editor_save_error))
            }

            val labelState = rememberSyncedTextFieldState(
                text = editor.label,
                onTextChange = callbacks.onEditorLabelChange
            )
            IncognitoTextInput {
                OutlinedTextField(
                    state = labelState,
                    shape = MaterialTheme.shapes.medium,
                    label = { Text(text = stringResource(R.string.locations_editor_label_field)) },
                    placeholder = { Text(text = stringResource(R.string.locations_editor_label_placeholder)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Words,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val addressState = rememberSyncedTextFieldState(
                text = editor.address,
                onTextChange = callbacks.onEditorAddressChange
            )
            IncognitoTextInput {
                OutlinedTextField(
                    state = addressState,
                    shape = MaterialTheme.shapes.medium,
                    label = { Text(text = stringResource(R.string.locations_editor_address_field)) },
                    placeholder = { Text(text = stringResource(R.string.locations_editor_address_placeholder)) },
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 2),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (editor.hasAttachedAddressOrCoords) {
                TextButton(
                    onClick = callbacks.onEditorClearAddressAndCoords,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.locations_editor_clear_address))
                }
            }

            if (canSearchOnline || canUseCurrentLocation) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                Text(
                    text = stringResource(R.string.locations_editor_attach_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (canSearchOnline) {
                    val searchQueryState = rememberSyncedTextFieldState(
                        text = editor.searchQuery,
                        onTextChange = callbacks.onEditorSearchQueryChange
                    )
                    IncognitoTextInput {
                        OutlinedTextField(
                            state = searchQueryState,
                            shape = MaterialTheme.shapes.medium,
                            placeholder = {
                                Text(text = stringResource(R.string.locations_editor_search_placeholder))
                            },
                            lineLimits = TextFieldLineLimits.SingleLine,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = { callbacks.onSearchOsmForEditor() },
                            trailingIcon = {
                                IconButton(
                                    onClick = callbacks.onSearchOsmForEditor,
                                    enabled = editor.searchQuery.isNotBlank() &&
                                        editor.searchState !is PlaceSearchState.Searching
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Search,
                                        contentDescription = stringResource(R.string.location_picker_search_cd)
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    EditorSearchResults(
                        searchState = editor.searchState,
                        onSelectPlace = callbacks.onSelectSearchPlace
                    )
                }

                if (canUseCurrentLocation) {
                    OutlinedButton(
                        onClick = {
                            if (context.hasAnyLocationPermission()) {
                                callbacks.onUseCurrentLocationForEditor()
                            } else {
                                permissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                        Manifest.permission.ACCESS_FINE_LOCATION
                                    )
                                )
                            }
                        },
                        enabled = editor.currentLocationState !is CurrentLocationState.Locating,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 48.dp)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_my_location),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.location_picker_current_location))
                    }
                    EditorCurrentLocationFeedback(
                        state = editor.currentLocationState,
                        onApply = callbacks.onApplyCurrentLocation,
                        onOpenAppSettings = { context.openAppSettings() }
                    )
                }
            }

            if (editor.isEditMode) {
                Text(
                    text = stringResource(R.string.locations_editor_snapshot_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val editingId = editor.editingPlaceId
                if (editingId != null) {
                    TextButton(
                        onClick = { callbacks.onDeletePlace(editingId) },
                        enabled = !editor.isSaving,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.locations_editor_delete_action),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = callbacks.onDismissEditor,
                    enabled = !editor.isSaving,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
                FilledTonalButton(
                    onClick = callbacks.onSaveEditor,
                    enabled = editor.canSave,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_save))
                }
            }
        }
    }
}

@Composable
private fun EditorSearchResults(searchState: PlaceSearchState, onSelectPlace: (OsmPlace) -> Unit) {
    when (searchState) {
        PlaceSearchState.Idle -> Unit

        PlaceSearchState.Searching -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(vertical = 4.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
                text = stringResource(R.string.location_picker_searching),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        is PlaceSearchState.Failed -> {
            val messageRes = when (searchState.reason) {
                PlaceSearchFailure.OFFLINE_ONLY -> R.string.location_picker_error_offline_only
                PlaceSearchFailure.RATE_LIMITED -> R.string.location_picker_error_rate_limited
                PlaceSearchFailure.NETWORK -> R.string.location_picker_error_network
                PlaceSearchFailure.INVALID_RESPONSE -> R.string.location_picker_error_invalid
            }
            Text(
                text = stringResource(messageRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        is PlaceSearchState.Results -> {
            if (searchState.places.isEmpty()) {
                Text(
                    text = stringResource(R.string.location_picker_no_results),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            } else {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        searchState.places.take(MAX_INLINE_RESULTS).forEachIndexed { index, place ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .clickable { onSelectPlace(place) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = place.label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                place.address?.let { address ->
                                    Text(
                                        text = address,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        Text(
                            text = OsmPolicy.ATTRIBUTION,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorCurrentLocationFeedback(
    state: CurrentLocationState,
    onApply: (CurrentLocationState.Found) -> Unit,
    onOpenAppSettings: () -> Unit
) {
    when (state) {
        CurrentLocationState.Idle -> Unit

        CurrentLocationState.Locating -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
                text = stringResource(R.string.location_picker_current_location_locating),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        is CurrentLocationState.Found -> {
            val label = state.nearbyPlace?.label ?: state.coordinate.displayLabel()
            val subtitle = when {
                state.isLookingUp -> stringResource(R.string.location_picker_current_location_looking_up)
                state.nearbyPlace?.address != null -> state.nearbyPlace.address
                else -> state.coordinate.displayLabel()
            }
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onApply(state) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        is CurrentLocationState.PermissionDenied -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(
                    if (state.permanently) {
                        R.string.location_picker_current_location_denied_permanently
                    } else {
                        R.string.location_picker_current_location_denied
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (state.permanently) {
                TextButton(
                    onClick = onOpenAppSettings,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_open_settings))
                }
            }
        }

        CurrentLocationState.LocationDisabled -> Text(
            text = stringResource(R.string.location_picker_current_location_disabled),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        CurrentLocationState.Unavailable -> Text(
            text = stringResource(R.string.location_picker_current_location_unavailable),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun GeocodingServerDialog(
    urlInput: String,
    hasError: Boolean,
    onUrlInputChange: (String) -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(R.string.locations_server_dialog_title)) },
        text = {
            ExcludeModalWindowFromAutofill()
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = stringResource(R.string.locations_server_dialog_body),
                    style = MaterialTheme.typography.bodyMedium
                )
                val urlState = rememberSyncedTextFieldState(
                    text = urlInput,
                    onTextChange = onUrlInputChange
                )
                IncognitoTextInput {
                    OutlinedTextField(
                        state = urlState,
                        shape = MaterialTheme.shapes.medium,
                        label = { Text(text = stringResource(R.string.locations_server_url_label)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        isError = hasError,
                        supportingText = if (hasError) {
                            { Text(text = stringResource(R.string.locations_server_url_error)) }
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                TextButton(
                    onClick = onReset,
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.locations_server_reset))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSave,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            ) {
                Text(text = stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun ExcludeModalWindowFromAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.rootView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose {}
    }
}

private fun Context.hasAnyLocationPermission(): Boolean = ContextCompat.checkSelfPermission(
    this,
    Manifest.permission.ACCESS_FINE_LOCATION
) == PackageManager.PERMISSION_GRANTED ||
    ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

private const val MAX_INLINE_RESULTS = 5

@PreviewLightDark
@Composable
private fun LocationsSettingsScreenPreview() {
    val now = Instant.parse("2026-11-23T12:00:00Z")
    MorselTheme(dynamicColor = false) {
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
}
