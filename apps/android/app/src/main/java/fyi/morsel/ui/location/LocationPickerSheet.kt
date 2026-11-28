package fyi.morsel.ui.location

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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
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
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.LocationSource
import fyi.morsel.data.osm.OsmPolicy
import fyi.morsel.data.toEntryLocation
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.openAppSettings
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationPickerSheet(
    uiState: LocationPickerUiState,
    isChangingLocation: Boolean,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onUseCurrentLocation: () -> Unit,
    onLocationPermissionDenied: (permanently: Boolean) -> Unit,
    onToggleSaved: (EntryLocation) -> Unit,
    onSelect: (EntryLocation) -> Unit,
    onDismiss: () -> Unit,
    onRemove: (() -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        ExcludeWindowFromAutofill()
        LocationPickerContent(
            uiState = uiState,
            isChangingLocation = isChangingLocation,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onUseCurrentLocation = onUseCurrentLocation,
            onLocationPermissionDenied = onLocationPermissionDenied,
            onToggleSaved = onToggleSaved,
            onSelect = { location ->
                onSelect(location)
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            },
            onRemove = if (isChangingLocation && onRemove != null) {
                {
                    onRemove()
                    scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                }
            } else {
                null
            }
        )
    }
}

/** The sheet is its own window, outside the activity root that MainActivity excludes from autofill. */
@Composable
private fun ExcludeWindowFromAutofill() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.rootView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        onDispose {}
    }
}

@Composable
private fun LocationPickerContent(
    uiState: LocationPickerUiState,
    isChangingLocation: Boolean,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onUseCurrentLocation: () -> Unit,
    onLocationPermissionDenied: (Boolean) -> Unit,
    onToggleSaved: (EntryLocation) -> Unit,
    onSelect: (EntryLocation) -> Unit,
    onRemove: (() -> Unit)?
) {
    val typedName = uiState.query.trim()
    val manualLocation = if (typedName.isEmpty()) {
        null
    } else {
        EntryLocation(
            label = typedName,
            source = LocationSource.MANUAL
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(
                    if (isChangingLocation) {
                        R.string.location_picker_title_change
                    } else {
                        R.string.location_picker_title_add
                    }
                ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() }
            )
            if (onRemove != null) {
                TextButton(onClick = onRemove) {
                    Text(text = stringResource(R.string.editor_remove_location_cd))
                }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        val queryState = rememberSyncedTextFieldState(
            text = uiState.query,
            onTextChange = onQueryChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = queryState,
                label = { Text(text = stringResource(R.string.location_picker_search_label)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                leadingIcon = { Icon(imageVector = Icons.Filled.Place, contentDescription = null) },
                trailingIcon = if (uiState.canSearch) {
                    {
                        IconButton(onClick = onSearch, enabled = typedName.isNotEmpty()) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = stringResource(R.string.location_picker_search_cd)
                            )
                        }
                    }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Words,
                    imeAction = if (uiState.canSearch) ImeAction.Search else ImeAction.Done
                ),
                onKeyboardAction = {
                    if (uiState.canSearch) {
                        onSearch()
                    } else {
                        manualLocation?.let(onSelect)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)
        ) {
            if (manualLocation != null) {
                item(key = "manual") {
                    PlaceRow(
                        title = stringResource(R.string.location_picker_use_name, typedName),
                        subtitle = stringResource(R.string.location_picker_use_name_supporting),
                        leading = { Icon(imageVector = Icons.Filled.Edit, contentDescription = null) },
                        onClick = { onSelect(manualLocation) }
                    )
                }
            }

            if (uiState.canUseCurrentLocation) {
                item(key = "current") {
                    CurrentLocationRow(
                        state = uiState.currentLocation,
                        resolveDisplayLocation = uiState::resolveDisplayLocation,
                        onUseCurrentLocation = onUseCurrentLocation,
                        onLocationPermissionDenied = onLocationPermissionDenied,
                        onSelect = onSelect
                    )
                }
            }

            when (val search = uiState.search) {
                PlaceSearchState.Idle -> Unit

                PlaceSearchState.Searching -> item(key = "searching") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 16.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        StatusText(text = stringResource(R.string.location_picker_searching))
                    }
                }

                is PlaceSearchState.Results -> {
                    item(key = "results_header") {
                        SectionHeader(text = stringResource(R.string.location_picker_section_results))
                    }
                    if (search.places.isEmpty()) {
                        item(key = "no_results") {
                            StatusText(text = stringResource(R.string.location_picker_no_results))
                        }
                    }
                    items(search.places, key = { "result_${it.osmType}_${it.osmId}" }) { place ->
                        val location = uiState.resolveDisplayLocation(place.toEntryLocation())
                        PlaceRow(
                            title = location.label,
                            subtitle = location.address,
                            leading = { Icon(imageVector = Icons.Filled.Place, contentDescription = null) },
                            onClick = { onSelect(location) },
                            saved = uiState.isSaved(location),
                            onToggleSaved = { onToggleSaved(location) }
                        )
                    }
                    item(key = "attribution") { OsmAttribution() }
                }

                is PlaceSearchState.Failed -> item(key = "search_error") {
                    StatusText(text = stringResource(search.reason.messageRes()), isError = true)
                }
            }

            if (uiState.savedPlaces.isNotEmpty()) {
                item(key = "saved_header") {
                    SectionHeader(text = stringResource(R.string.location_picker_section_saved))
                }
                items(uiState.savedPlaces, key = { "saved_${it.id}" }) { place ->
                    val location = place.toEntryLocation()
                    PlaceRow(
                        title = place.label,
                        subtitle = place.address,
                        leading = { Icon(imageVector = Icons.Filled.Star, contentDescription = null) },
                        onClick = { onSelect(location) },
                        saved = true,
                        onToggleSaved = { onToggleSaved(location) }
                    )
                }
            }

            if (uiState.recentLocations.isNotEmpty()) {
                item(key = "recent_header") {
                    SectionHeader(text = stringResource(R.string.location_picker_section_recent))
                }
                itemsIndexed(uiState.recentLocations, key = { index, _ -> "recent_$index" }) { _, location ->
                    PlaceRow(
                        title = location.label,
                        subtitle = location.address,
                        leading = { Icon(imageVector = Icons.Filled.Place, contentDescription = null) },
                        onClick = { onSelect(location) },
                        saved = false,
                        onToggleSaved = { onToggleSaved(location) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CurrentLocationRow(
    state: CurrentLocationState,
    resolveDisplayLocation: (EntryLocation) -> EntryLocation,
    onUseCurrentLocation: () -> Unit,
    onLocationPermissionDenied: (Boolean) -> Unit,
    onSelect: (EntryLocation) -> Unit
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    // Remembered so the launcher isn't re-registered on every recomposition.
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.RequestMultiplePermissions() }
    ) { grants ->
        if (grants.values.any { it }) {
            onUseCurrentLocation()
        } else {
            // Without a rationale to show, Android won't ask again, so only Settings can grant it.
            val permanently = activity != null &&
                LOCATION_PERMISSIONS.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
            onLocationPermissionDenied(permanently)
        }
    }
    val requestLocation = {
        if (context.hasLocationPermission()) {
            onUseCurrentLocation()
        } else {
            permissionLauncher.launch(LOCATION_PERMISSIONS)
        }
    }
    val locationIcon: @Composable () -> Unit = {
        Icon(
            painter = painterResource(R.drawable.ic_my_location),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary
        )
    }

    if (state is CurrentLocationState.Found) {
        val resolved = resolveDisplayLocation(state.toEntryLocation())
        PlaceRow(
            title = resolved.label,
            subtitle = when {
                state.isLookingUp -> stringResource(R.string.location_picker_current_location_looking_up)
                resolved.address != null -> resolved.address
                else -> stringResource(R.string.location_picker_current_location_found)
            },
            leading = locationIcon,
            onClick = { onSelect(resolved) }
        )
        return
    }

    val supportingRes = when (state) {
        CurrentLocationState.Locating -> R.string.location_picker_current_location_locating

        is CurrentLocationState.PermissionDenied -> if (state.permanently) {
            R.string.location_picker_current_location_denied_permanently
        } else {
            R.string.location_picker_current_location_denied
        }

        CurrentLocationState.LocationDisabled -> R.string.location_picker_current_location_disabled

        CurrentLocationState.Unavailable -> R.string.location_picker_current_location_unavailable

        else -> R.string.location_picker_current_location_idle
    }
    val onClick: (() -> Unit)? = when {
        state == CurrentLocationState.Locating -> null

        state is CurrentLocationState.PermissionDenied && state.permanently -> {
            { if (context.hasLocationPermission()) onUseCurrentLocation() else context.openAppSettings() }
        }

        else -> requestLocation
    }

    ListItem(
        headlineContent = { Text(text = stringResource(R.string.location_picker_current_location)) },
        supportingContent = {
            Text(
                text = stringResource(supportingRes),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        },
        leadingContent = locationIcon,
        trailingContent = if (state == CurrentLocationState.Locating) {
            { CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp) }
        } else {
            null
        },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    )
}

@Composable
private fun PlaceRow(
    title: String,
    subtitle: String?,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    saved: Boolean? = null,
    onToggleSaved: (() -> Unit)? = null
) {
    ListItem(
        headlineContent = { Text(text = title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = subtitle?.let { { Text(text = it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
        leadingContent = leading,
        trailingContent = if (saved != null && onToggleSaved != null) {
            {
                val toggleLabel = if (saved) {
                    R.string.location_picker_unsave_place_cd
                } else {
                    R.string.location_picker_save_place_cd
                }
                IconToggleButton(checked = saved, onCheckedChange = { onToggleSaved() }) {
                    Icon(
                        painter = painterResource(if (saved) R.drawable.ic_star else R.drawable.ic_star_border),
                        contentDescription = stringResource(toggleLabel, title),
                        tint = if (saved) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        } else {
            null
        },
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
            .semantics { heading() }
    )
}

@Composable
private fun StatusText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}

/** OSM data is ODbL-licensed, so results always carry attribution, linking to the copyright page on tap. */
@Composable
private fun OsmAttribution() {
    val uriHandler = LocalUriHandler.current
    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = {
                try {
                    uriHandler.openUri(OsmPolicy.COPYRIGHT_URL)
                } catch (_: IllegalArgumentException) {
                    // No browser installed; the attribution text is still shown.
                }
            },
            modifier = Modifier.padding(horizontal = 8.dp)
        ) {
            Text(text = OsmPolicy.ATTRIBUTION, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun PlaceSearchFailure.messageRes(): Int = when (this) {
    PlaceSearchFailure.OFFLINE_ONLY -> R.string.location_picker_error_offline_only
    PlaceSearchFailure.RATE_LIMITED -> R.string.location_picker_error_rate_limited
    PlaceSearchFailure.NETWORK -> R.string.location_picker_error_network
    PlaceSearchFailure.INVALID_RESPONSE -> R.string.location_picker_error_invalid
}

private val LOCATION_PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION
)

private fun Context.hasLocationPermission(): Boolean = LOCATION_PERMISSIONS.any {
    ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
}
