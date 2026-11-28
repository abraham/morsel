package fyi.morsel.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import fyi.morsel.R
import fyi.morsel.data.osm.OsmPlace
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.openAppSettings
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.location.CurrentLocationState
import fyi.morsel.ui.location.PlaceSearchFailure
import fyi.morsel.ui.location.PlaceSearchState

private const val MAX_INLINE_RESULTS = 5

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedPlaceEditorSheet(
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
internal fun EditorSearchResults(searchState: PlaceSearchState, onSelectPlace: (OsmPlace) -> Unit) {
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
internal fun EditorCurrentLocationFeedback(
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
internal fun ExcludeModalWindowFromAutofill() {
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
