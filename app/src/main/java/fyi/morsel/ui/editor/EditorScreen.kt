package fyi.morsel.ui.editor

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.ImageLoader
import coil3.compose.AsyncImage
import fyi.morsel.R
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Origin
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.balance.LiveMealBalancePreview
import fyi.morsel.ui.common.DarkSystemBarsEffect
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.FoodAutocompleteChipStrip
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.common.rememberSyncedTextFieldValue
import fyi.morsel.ui.theme.MorselTheme
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@Immutable
data class EditorCallbacks(
    val onSlotChange: (EntrySlot?) -> Unit = {},
    val onItemTypeChange: (Int, ItemType) -> Unit = { _, _ -> },
    val onOriginChange: (Int, Origin?) -> Unit = { _, _ -> },
    val onDescriptionChange: (Int, String) -> Unit = { _, _ -> },
    val onItemFocusChanged: (Int, Boolean) -> Unit = { _, _ -> },
    val onSelectAutocompleteSuggestion: (Int, FoodAutocompleteSuggestion) -> Unit = { _, _ -> },
    val onConsumedAtChange: (Instant) -> Unit = {},
    val onAddFromCamera: (Int, Int) -> Unit = { _, _ -> },
    val onAddFromGallery: (Int, List<Uri>) -> Unit = { _, _ -> },
    val onRemovePhoto: (Int, String) -> Unit = { _, _ -> },
    val onAddItem: () -> Unit = {},
    val onRemoveItem: (Int) -> Unit = {},
    val onEditLocation: () -> Unit = {},
    val onRemoveLocation: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onDiscardAndNavigateBack: () -> Unit = {},
    val onDescribePhotos: (Int) -> Unit = {},
    val onCancelPhotoAnalysis: (Int) -> Unit = {},
    val onAcceptSuggestedItemType: (Int) -> Unit = {},
    val onDismissSuggestedItemType: (Int) -> Unit = {},
    val onUndoDescriptionReplace: () -> Unit = {},
    val onDismissDescriptionUndo: (Long) -> Unit = {},
    val onLogPlannedNow: () -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    uiState: EditorUiState,
    clock: Clock,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    canAddFromCamera: Boolean,
    callbacks: EditorCallbacks,
    modifier: Modifier = Modifier
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val descriptionUpdatedMessage = stringResource(R.string.editor_ai_description_updated)
    val undoLabel = stringResource(R.string.action_undo)
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var pickedUtcDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var fullScreenPhotoFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var fullScreenPhotoIsDrink by rememberSaveable { mutableStateOf(false) }
    var galleryTargetItemIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(uiState.pendingDescriptionUndo?.eventId) {
        val pending = uiState.pendingDescriptionUndo ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = descriptionUpdatedMessage,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoDescriptionReplace()
            SnackbarResult.Dismissed -> callbacks.onDismissDescriptionUndo(pending.eventId)
        }
    }

    // Contracts are remembered because rememberLauncherForActivityResult re-registers the launcher
    // whenever the contract instance changes, which would otherwise happen on every recomposition.
    val singlePhotoPicker = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.PickVisualMedia() }
    ) { uri ->
        if (uri != null) callbacks.onAddFromGallery(galleryTargetItemIndex, listOf(uri))
    }

    val maxPickerSlots = (uiState.items.getOrNull(galleryTargetItemIndex)?.remainingPhotoSlots ?: 1).coerceAtLeast(2)
    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = remember(maxPickerSlots) {
            ActivityResultContracts.PickMultipleVisualMedia(maxItems = maxPickerSlots)
        }
    ) { uris ->
        if (uris.isNotEmpty()) callbacks.onAddFromGallery(galleryTargetItemIndex, uris)
    }

    val launchGalleryForItem: (Int) -> Unit = { itemIndex ->
        galleryTargetItemIndex = itemIndex
        val remaining = uiState.items.getOrNull(itemIndex)?.remainingPhotoSlots ?: 0
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (remaining <= 1) {
            singlePhotoPicker.launch(request)
        } else {
            multiPhotoPicker.launch(request)
        }
    }

    val focusRequester = remember { FocusRequester() }
    val handleBack = {
        if (uiState.hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            callbacks.onDiscardAndNavigateBack()
        }
    }

    BackHandler(enabled = uiState.hasUnsavedChanges) {
        showDiscardDialog = true
    }

    // Focus the description once for a new single-item entry; not again after rotation, which would
    // reopen a keyboard the user dismissed, and not when prefilled from a planned meal.
    var hasAutoFocused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isEditMode, uiState.isLoading, uiState.plannedBanner) {
        if (!hasAutoFocused && !uiState.isEditMode && !uiState.isLoading &&
            uiState.isSingleItem && uiState.plannedBanner == null
        ) {
            focusRequester.requestFocus()
            hasAutoFocused = true
        }
    }

    val isSingleDrink = uiState.isSingleItem && uiState.primaryItem.itemType == ItemType.DRINK
    val isSingleEntry = uiState.isSingleItem

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(
                            when {
                                !isSingleEntry && uiState.isEditMode -> R.string.editor_title_edit_entry
                                !isSingleEntry -> R.string.editor_title_new_entry
                                uiState.isEditMode && isSingleDrink -> R.string.editor_title_edit_drink
                                uiState.isEditMode -> R.string.editor_title_edit
                                isSingleDrink -> R.string.editor_title_new_drink
                                else -> R.string.editor_title_new
                            }
                        ),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = handleBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                actions = {
                    if (uiState.isEditMode) {
                        IconButton(
                            onClick = callbacks.onDelete,
                            enabled = !uiState.isSaving && !uiState.isLoading
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = stringResource(
                                    when {
                                        !isSingleEntry || uiState.slot != null -> R.string.action_delete_entry
                                        isSingleDrink -> R.string.action_delete_drink
                                        else -> R.string.action_delete
                                    }
                                )
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = callbacks.onSave,
                        enabled = uiState.canSave,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.action_save))
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else {
            val today = clock.instant().atZone(zoneId).toLocalDate()
            val consumedAtLabel = formatConsumedAtChipLabel(uiState.consumedAt, today, zoneId)
            val consumedAtCd = stringResource(
                when {
                    !isSingleEntry -> R.string.editor_time_cd
                    isSingleDrink -> R.string.editor_drunk_at_cd
                    else -> R.string.editor_eaten_at_cd
                },
                consumedAtLabel
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    // Inside the scroll container, so the full width still scrolls on wide screens.
                    .wrapContentWidth()
                    .widthIn(max = MaxContentWidth)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                uiState.actionError?.let { error ->
                    MorselErrorBanner(
                        message = stringResource(
                            when (error) {
                                EditorActionError.SaveFailed -> when {
                                    !isSingleEntry -> R.string.editor_save_error_entry
                                    isSingleDrink -> R.string.editor_save_error_drink
                                    else -> R.string.editor_save_error
                                }

                                EditorActionError.DeleteFailed -> when {
                                    !isSingleEntry -> R.string.editor_delete_error_entry
                                    isSingleDrink -> R.string.editor_delete_error_drink
                                    else -> R.string.editor_delete_error
                                }
                            }
                        )
                    )
                }

                uiState.plannedBanner?.let { banner ->
                    EditorPlannedBanner(
                        banner = banner,
                        enabled = !uiState.isSaving && !uiState.isImportingPhoto,
                        onLogNow = callbacks.onLogPlannedNow
                    )
                }

                uiState.items.forEachIndexed { index, item ->
                    MorselCard(verticalSpacing = 12.dp) {
                        EditorItemFields(
                            item = item,
                            itemIndex = index,
                            showHeader = !isSingleEntry,
                            canRemove = !isSingleEntry && !uiState.isSaving,
                            isSaving = uiState.isSaving,
                            canAddPhoto = uiState.canAddPhotoFor(index),
                            canAddFromCamera = canAddFromCamera,
                            hasImportError = uiState.photoImportError && index == galleryTargetItemIndex,
                            imageLoader = imageLoader,
                            descriptionFocusRequester = if (index == 0) focusRequester else null,
                            autocompleteSuggestions = if (uiState.autocompleteItemIndex == index) {
                                uiState.autocompleteSuggestions
                            } else {
                                emptyList()
                            },
                            onItemTypeChange = { type -> callbacks.onItemTypeChange(index, type) },
                            onOriginChange = { origin -> callbacks.onOriginChange(index, origin) },
                            onDescriptionChange = { text -> callbacks.onDescriptionChange(index, text) },
                            onFocusChanged = { focused -> callbacks.onItemFocusChanged(index, focused) },
                            onSelectAutocomplete = { suggestion ->
                                callbacks.onSelectAutocompleteSuggestion(index, suggestion)
                            },
                            onAddFromCamera = { callbacks.onAddFromCamera(index, item.remainingPhotoSlots) },
                            onAddFromGallery = { launchGalleryForItem(index) },
                            onViewPhoto = { fileName ->
                                fullScreenPhotoIsDrink = item.itemType == ItemType.DRINK
                                fullScreenPhotoFileName = fileName
                            },
                            onRemovePhoto = { fileName -> callbacks.onRemovePhoto(index, fileName) },
                            onRemoveItem = { callbacks.onRemoveItem(index) },
                            onDescribePhotos = { callbacks.onDescribePhotos(index) },
                            onCancelPhotoAnalysis = { callbacks.onCancelPhotoAnalysis(index) },
                            onAcceptSuggestedItemType = { callbacks.onAcceptSuggestedItemType(index) },
                            onDismissSuggestedItemType = { callbacks.onDismissSuggestedItemType(index) }
                        )
                    }
                }

                OutlinedButton(
                    onClick = callbacks.onAddItem,
                    enabled = !uiState.isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.action_add_another_item))
                }

                uiState.liveBalanceSummary?.let { summary ->
                    LiveMealBalancePreview(summary = summary)
                }

                EditorOccasionDetailsCard(
                    selectedSlot = uiState.slot,
                    timeLabel = stringResource(
                        when {
                            !isSingleEntry -> R.string.editor_time_label
                            isSingleDrink -> R.string.editor_drunk_at_label
                            else -> R.string.editor_eaten_at_label
                        }
                    ),
                    consumedAtLabel = consumedAtLabel,
                    consumedAtCd = consumedAtCd,
                    location = uiState.location,
                    enabled = !uiState.isSaving,
                    onSelectSlot = callbacks.onSlotChange,
                    onEditTime = { showDatePicker = true },
                    onEditLocation = callbacks.onEditLocation,
                    onRemoveLocation = callbacks.onRemoveLocation
                )

                if (uiState.isEditMode && uiState.createdAt != null && uiState.updatedAt != null) {
                    Text(
                        text = stringResource(
                            R.string.editor_metadata_created_edited,
                            DateTimeFormatting.formatMetadataDateTime(uiState.createdAt, zoneId),
                            DateTimeFormatting.formatMetadataDateTime(uiState.updatedAt, zoneId)
                        ),
                        style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(text = stringResource(R.string.editor_discard_title)) },
            text = { Text(text = stringResource(R.string.editor_discard_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDiscardDialog = false
                        callbacks.onDiscardAndNavigateBack()
                    }
                ) {
                    Text(text = stringResource(R.string.action_discard))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text(text = stringResource(R.string.action_keep_editing))
                }
            }
        )
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = DateTimeFormatting.toDatePickerUtcMillis(uiState.consumedAt, zoneId)
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        pickedUtcDateMillis = datePickerState.selectedDateMillis
                        showDatePicker = false
                    },
                    enabled = datePickerState.selectedDateMillis != null
                ) {
                    Text(text = stringResource(R.string.action_next))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    val utcDateMillis = pickedUtcDateMillis
    if (utcDateMillis != null) {
        val currentZoned = uiState.consumedAt.atZone(zoneId)
        val context = LocalContext.current
        val timePickerState = rememberTimePickerState(
            initialHour = currentZoned.hour,
            initialMinute = currentZoned.minute,
            is24Hour = DateFormat.is24HourFormat(context)
        )
        AlertDialog(
            onDismissRequest = { pickedUtcDateMillis = null },
            title = { Text(text = stringResource(R.string.editor_time_picker_title)) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val updated = DateTimeFormatting.combinePickedDateAndTime(
                            utcDateMillis = utcDateMillis,
                            hour = timePickerState.hour,
                            minute = timePickerState.minute,
                            zoneId = zoneId
                        )
                        callbacks.onConsumedAtChange(updated)
                        pickedUtcDateMillis = null
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pickedUtcDateMillis = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }

    val previewFileName = fullScreenPhotoFileName
    if (previewFileName != null && imageLoader != null) {
        Dialog(
            onDismissRequest = { fullScreenPhotoFileName = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            DarkSystemBarsEffect()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AsyncImage(
                    model = EncryptedPhotoRequest(fileName = previewFileName, thumbnail = false),
                    imageLoader = imageLoader,
                    contentDescription = stringResource(
                        if (fullScreenPhotoIsDrink) R.string.drink_photo_cd else R.string.meal_photo_cd
                    ),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
                IconButton(
                    onClick = { fullScreenPhotoFileName = null },
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = Color.Black.copy(alpha = 0.55f),
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .padding(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.editor_close_photo_cd)
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorItemFields(
    item: EditorItemUiState,
    itemIndex: Int,
    showHeader: Boolean,
    canRemove: Boolean,
    isSaving: Boolean,
    canAddPhoto: Boolean,
    canAddFromCamera: Boolean,
    hasImportError: Boolean,
    imageLoader: ImageLoader?,
    descriptionFocusRequester: FocusRequester?,
    autocompleteSuggestions: List<FoodAutocompleteSuggestion>,
    onItemTypeChange: (ItemType) -> Unit,
    onOriginChange: (Origin?) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onSelectAutocomplete: (FoodAutocompleteSuggestion) -> Unit,
    onAddFromCamera: () -> Unit,
    onAddFromGallery: () -> Unit,
    onViewPhoto: (String) -> Unit,
    onRemovePhoto: (String) -> Unit,
    onRemoveItem: () -> Unit,
    onDescribePhotos: () -> Unit,
    onCancelPhotoAnalysis: () -> Unit,
    onAcceptSuggestedItemType: () -> Unit,
    onDismissSuggestedItemType: () -> Unit
) {
    val isDrink = item.itemType == ItemType.DRINK

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.editor_item_header, itemIndex + 1),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (canRemove) {
                    IconButton(onClick = onRemoveItem) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.action_remove_item_cd)
                        )
                    }
                }
            }
        }

        ItemTypeSelector(
            selectedType = item.itemType,
            enabled = !isSaving,
            onSelectType = onItemTypeChange
        )

        item.suggestedItemType?.let { suggested ->
            ItemTypeSuggestionBanner(
                suggestedType = suggested,
                enabled = !isSaving,
                onAccept = onAcceptSuggestedItemType,
                onDismiss = onDismissSuggestedItemType
            )
        }

        if (item.photoFileNames.isNotEmpty()) {
            EditorPhotoCarousel(
                itemType = item.itemType,
                photoFileNames = item.photoFileNames,
                imageLoader = imageLoader,
                onViewPhoto = onViewPhoto,
                onRemovePhoto = onRemovePhoto
            )
        }

        if (item.isAnalyzingPhotos || item.canAnalyzePhotos || item.photoAnalysisError != null) {
            PhotoAnalysisBar(
                isAnalyzing = item.isAnalyzingPhotos,
                canAnalyze = item.canAnalyzePhotos && !isSaving,
                error = item.photoAnalysisError,
                onDescribePhotos = onDescribePhotos,
                onCancel = onCancelPhotoAnalysis
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val (descriptionValue, onDescriptionValueChange) = rememberSyncedTextFieldValue(
                text = item.description,
                onTextChange = onDescriptionChange
            )
            IncognitoTextInput {
                OutlinedTextField(
                    value = descriptionValue,
                    onValueChange = onDescriptionValueChange,
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    ),
                    label = {
                        Text(
                            text = stringResource(
                                if (isDrink) {
                                    R.string.editor_description_label_drink
                                } else {
                                    R.string.editor_description_label
                                }
                            )
                        )
                    },
                    placeholder = {
                        Text(
                            text = stringResource(
                                if (isDrink) {
                                    R.string.editor_description_placeholder_drink
                                } else {
                                    R.string.editor_description_placeholder
                                }
                            )
                        )
                    },
                    minLines = if (showHeader) 2 else 3,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focusState -> onFocusChanged(focusState.isFocused) }
                        .let { base ->
                            if (descriptionFocusRequester != null) {
                                base.focusRequester(descriptionFocusRequester)
                            } else {
                                base
                            }
                        }
                )
            }

            if (autocompleteSuggestions.isNotEmpty() && !isSaving) {
                if (item.description.isBlank()) {
                    FoodAutocompleteChipStrip(
                        suggestions = autocompleteSuggestions,
                        onSelect = onSelectAutocomplete,
                        heading = stringResource(R.string.autocomplete_recent_label)
                    )
                } else {
                    FoodAutocompletePanel(
                        suggestions = autocompleteSuggestions,
                        onSelect = onSelectAutocomplete,
                        contextItemType = item.itemType
                    )
                }
            }
        }

        if (canAddPhoto || hasImportError) {
            EditorPhotoActions(
                canAddPhoto = canAddPhoto,
                canAddFromCamera = canAddFromCamera,
                hasImportError = hasImportError,
                onAddFromCamera = onAddFromCamera,
                onAddFromGallery = onAddFromGallery
            )
        }

        OriginSelector(
            selectedOrigin = item.origin,
            enabled = !isSaving,
            onSelectOrigin = onOriginChange
        )
    }
}

@Composable
private fun EntrySlotSelector(selectedSlot: EntrySlot?, enabled: Boolean, onSelectSlot: (EntrySlot?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.editor_slot_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp)
        ) {
            items(EntrySlot.entries, key = { it.name }) { slot ->
                val selected = selectedSlot == slot
                FilterChip(
                    selected = selected,
                    onClick = { onSelectSlot(if (selected) null else slot) },
                    enabled = enabled,
                    label = { Text(text = stringResource(slot.labelRes())) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun OriginSelector(selectedOrigin: Origin?, enabled: Boolean, onSelectOrigin: (Origin?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.editor_origin_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(Origin.entries, key = { it.name }) { origin ->
                val selected = selectedOrigin == origin
                FilterChip(
                    selected = selected,
                    onClick = { onSelectOrigin(if (selected) null else origin) },
                    enabled = enabled,
                    label = { Text(text = stringResource(origin.labelRes())) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun EditorPlannedBanner(banner: PlannedEntryBannerUiState, enabled: Boolean, onLogNow: () -> Unit) {
    val slotLabel = stringResource(banner.slot.labelRes())
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_calendar_plan),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(18.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.planned_banner_title, slotLabel),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = banner.itemSummaries.joinToString(separator = " · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = onLogNow,
                enabled = enabled,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.planned_banner_log_now),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun ItemTypeSuggestionBanner(
    suggestedType: ItemType,
    enabled: Boolean,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = stringResource(
        if (suggestedType == ItemType.DRINK) R.string.editor_ai_suggest_drink else R.string.editor_ai_suggest_food
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onAccept)
                    .semantics(mergeDescendants = true) {}
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_sparkle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDismiss,
                enabled = enabled
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.editor_ai_dismiss_suggestion_cd),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }
    }
}

@Composable
private fun PhotoAnalysisBar(
    isAnalyzing: Boolean,
    canAnalyze: Boolean,
    error: PhotoAnalysisError?,
    onDescribePhotos: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (isAnalyzing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
                Text(
                    text = stringResource(R.string.editor_ai_analyzing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        } else if (canAnalyze) {
            AssistChip(
                onClick = onDescribePhotos,
                label = { Text(text = stringResource(R.string.editor_ai_describe_photo)) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_sparkle),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        if (error != null) {
            Text(
                text = stringResource(
                    when (error) {
                        PhotoAnalysisError.NoFoodDetected -> R.string.editor_ai_no_food
                        PhotoAnalysisError.Failed -> R.string.editor_ai_failed
                    }
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ItemTypeSelector(
    selectedType: ItemType,
    enabled: Boolean,
    onSelectType: (ItemType) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        ToggleButton(
            checked = selectedType == ItemType.FOOD,
            onCheckedChange = { if (it) onSelectType(ItemType.FOOD) },
            enabled = enabled,
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.RadioButton }
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_food),
                contentDescription = null,
                modifier = Modifier.size(ToggleButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.size(ToggleButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.item_type_food))
        }
        ToggleButton(
            checked = selectedType == ItemType.DRINK,
            onCheckedChange = { if (it) onSelectType(ItemType.DRINK) },
            enabled = enabled,
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .semantics { role = Role.RadioButton }
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_drink),
                contentDescription = null,
                modifier = Modifier.size(ToggleButtonDefaults.IconSize)
            )
            Spacer(modifier = Modifier.size(ToggleButtonDefaults.IconSpacing))
            Text(text = stringResource(R.string.item_type_drink))
        }
    }
}

@Composable
private fun EditorPhotoCarousel(
    itemType: ItemType,
    photoFileNames: List<String>,
    imageLoader: ImageLoader?,
    onViewPhoto: (String) -> Unit,
    onRemovePhoto: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(
                R.string.editor_photos_label,
                photoFileNames.size,
                EntryRepository.MAX_PHOTOS_PER_ITEM
            ),
            style = MaterialTheme.typography.labelSmall.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(photoFileNames, key = { it }) { fileName ->
                val viewPhotoLabel = stringResource(
                    when (itemType) {
                        ItemType.FOOD -> R.string.editor_view_photo_cd
                        ItemType.DRINK -> R.string.editor_view_drink_photo_cd
                    }
                )
                Box(modifier = Modifier.size(96.dp)) {
                    if (imageLoader != null) {
                        AsyncImage(
                            model = EncryptedPhotoRequest(fileName = fileName, thumbnail = true),
                            imageLoader = imageLoader,
                            contentDescription = viewPhotoLabel,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable(onClick = { onViewPhoto(fileName) })
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        )
                    }

                    // Full 48dp accessible hit area wrapping a compact 24dp visual badge.
                    Box(
                        contentAlignment = Alignment.TopEnd,
                        modifier = Modifier
                            .size(48.dp)
                            .align(Alignment.TopEnd)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.capture_remove_photo_cd),
                                onClick = { onRemovePhoto(fileName) }
                            )
                            .padding(4.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.72f))
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = stringResource(R.string.capture_remove_photo_cd),
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorPhotoActions(
    canAddPhoto: Boolean,
    canAddFromCamera: Boolean,
    hasImportError: Boolean,
    onAddFromCamera: () -> Unit,
    onAddFromGallery: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (canAddPhoto) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (canAddFromCamera) {
                    AssistChip(
                        onClick = onAddFromCamera,
                        label = { Text(text = stringResource(R.string.editor_add_camera)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_camera),
                                contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize)
                            )
                        },
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    )
                }
                AssistChip(
                    onClick = onAddFromGallery,
                    label = { Text(text = stringResource(R.string.editor_add_gallery)) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_photo_library),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                )
            }
        }

        if (hasImportError) {
            Text(
                text = stringResource(R.string.photo_import_error),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun EditorOccasionDetailsCard(
    selectedSlot: EntrySlot?,
    timeLabel: String,
    consumedAtLabel: String,
    consumedAtCd: String,
    location: EntryLocation?,
    enabled: Boolean,
    onSelectSlot: (EntrySlot?) -> Unit,
    onEditTime: () -> Unit,
    onEditLocation: () -> Unit,
    onRemoveLocation: () -> Unit
) {
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val changeLocationLabel = stringResource(R.string.editor_change_location)

    MorselCard(
        contentPadding = PaddingValues(top = 14.dp, bottom = 6.dp),
        verticalSpacing = 0.dp
    ) {
        EntrySlotSelector(
            selectedSlot = selectedSlot,
            enabled = enabled,
            onSelectSlot = onSelectSlot
        )

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(enabled = enabled, onClick = onEditTime)
                .semantics(mergeDescendants = true) {
                    contentDescription = consumedAtCd
                }
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_schedule),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = timeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = consumedAtLabel,
                    style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider(
            color = dividerColor,
            modifier = Modifier.padding(horizontal = 16.dp)
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(
                    enabled = enabled,
                    onClickLabel = if (location != null) changeLocationLabel else null,
                    onClick = onEditLocation
                )
                .padding(
                    start = 16.dp,
                    top = 10.dp,
                    bottom = 10.dp,
                    end = if (location != null) 4.dp else 16.dp
                )
        ) {
            Icon(
                imageVector = Icons.Filled.Place,
                contentDescription = null,
                tint = if (location != null) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.editor_location_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (location == null) {
                    Text(
                        text = stringResource(R.string.editor_add_location),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = location.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    location.address?.let { address ->
                        Text(
                            text = address,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (location == null) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                IconButton(onClick = onRemoveLocation, enabled = enabled) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.editor_remove_location_cd)
                    )
                }
            }
        }
    }
}

@Composable
private fun formatConsumedAtChipLabel(instant: Instant, today: java.time.LocalDate, zoneId: ZoneId): String {
    val localDate = instant.atZone(zoneId).toLocalDate()
    val dayText = when (val header = DateTimeFormatting.dayHeader(date = localDate, today = today)) {
        DayHeaderLabel.Today -> stringResource(R.string.day_today)
        DayHeaderLabel.Yesterday -> stringResource(R.string.day_yesterday)
        is DayHeaderLabel.Date -> DateTimeFormatting.formatDay(header.date, header.includeYear)
    }
    val timeText = DateTimeFormatting.formatShortTime(instant, zoneId)
    return stringResource(R.string.date_time_joined, dayText, timeText)
}

private val PreviewNow: Instant = Instant.parse("2026-11-21T18:30:00Z")

@PreviewLightDark
@Composable
private fun EditorScreenNewItemPreview() {
    MorselTheme(dynamicColor = false) {
        EditorScreen(
            uiState = EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = EntrySlot.DINNER,
                items = listOf(
                    EditorItemUiState(
                        localId = 0,
                        itemType = ItemType.FOOD,
                        origin = Origin.HOMEMADE,
                        description = "Pad thai with tofu"
                    )
                ),
                consumedAt = PreviewNow,
                hasUnsavedChanges = true
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            callbacks = EditorCallbacks()
        )
    }
}

@Preview
@Composable
private fun EditorScreenNewDrinkPreview() {
    MorselTheme(dynamicColor = false) {
        EditorScreen(
            uiState = EditorUiState(
                isEditMode = false,
                isLoading = false,
                items = listOf(
                    EditorItemUiState(
                        localId = 0,
                        itemType = ItemType.DRINK,
                        description = "Oat milk cortado"
                    )
                ),
                consumedAt = PreviewNow,
                hasUnsavedChanges = true
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            callbacks = EditorCallbacks()
        )
    }
}

@PreviewLightDark
@Composable
private fun EditorScreenEditWithErrorPreview() {
    MorselTheme(dynamicColor = false) {
        EditorScreen(
            uiState = EditorUiState(
                isEditMode = true,
                isLoading = false,
                slot = EntrySlot.LUNCH,
                items = listOf(
                    EditorItemUiState(
                        localId = 0,
                        existingItemId = 1L,
                        description = "Tonkotsu ramen",
                        origin = Origin.DINING_OUT,
                        photoFileNames = listOf("preview-1.enc", "preview-2.enc")
                    ),
                    EditorItemUiState(
                        localId = 1,
                        existingItemId = 2L,
                        itemType = ItemType.DRINK,
                        description = "Green tea"
                    )
                ),
                consumedAt = PreviewNow,
                createdAt = PreviewNow,
                updatedAt = PreviewNow.plusSeconds(600),
                hasUnsavedChanges = true,
                actionError = EditorActionError.SaveFailed
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            callbacks = EditorCallbacks()
        )
    }
}
