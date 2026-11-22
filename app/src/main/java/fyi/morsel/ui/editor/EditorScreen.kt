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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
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
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DarkSystemBarsEffect
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.theme.MorselTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    uiState: EditorUiState,
    clock: Clock,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    canAddFromCamera: Boolean,
    onSlotChange: (EntrySlot?) -> Unit,
    onItemTypeChange: (Int, ItemType) -> Unit,
    onOriginChange: (Int, Origin?) -> Unit,
    onDescriptionChange: (Int, String) -> Unit,
    onConsumedAtChange: (Instant) -> Unit,
    onAddFromCamera: (Int, Int) -> Unit,
    onAddFromGallery: (Int, List<Uri>) -> Unit,
    onRemovePhoto: (Int, String) -> Unit,
    onAddItem: () -> Unit,
    onRemoveItem: (Int) -> Unit,
    onEditLocation: () -> Unit,
    onRemoveLocation: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onDiscardAndNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDescribePhotos: (Int) -> Unit = {},
    onCancelPhotoAnalysis: (Int) -> Unit = {},
    onAcceptSuggestedItemType: (Int) -> Unit = {},
    onDismissSuggestedItemType: (Int) -> Unit = {},
    onUndoDescriptionReplace: () -> Unit = {},
    onDismissDescriptionUndo: (Long) -> Unit = {},
    onLogPlannedNow: () -> Unit = {}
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
            SnackbarResult.ActionPerformed -> onUndoDescriptionReplace()
            SnackbarResult.Dismissed -> onDismissDescriptionUndo(pending.eventId)
        }
    }

    // Contracts are remembered because rememberLauncherForActivityResult re-registers the launcher
    // whenever the contract instance changes, which would otherwise happen on every recomposition.
    val singlePhotoPicker = rememberLauncherForActivityResult(
        contract = remember { ActivityResultContracts.PickVisualMedia() }
    ) { uri ->
        if (uri != null) onAddFromGallery(galleryTargetItemIndex, listOf(uri))
    }

    val maxPickerSlots = (uiState.items.getOrNull(galleryTargetItemIndex)?.remainingPhotoSlots ?: 1).coerceAtLeast(2)
    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = remember(maxPickerSlots) {
            ActivityResultContracts.PickMultipleVisualMedia(maxItems = maxPickerSlots)
        }
    ) { uris ->
        if (uris.isNotEmpty()) onAddFromGallery(galleryTargetItemIndex, uris)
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
            onDiscardAndNavigateBack()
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
                            onClick = onDelete,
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
                    TextButton(
                        onClick = onSave,
                        enabled = uiState.canSave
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
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                uiState.actionError?.let { error ->
                    Text(
                        text = stringResource(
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
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                uiState.plannedBanner?.let { banner ->
                    EditorPlannedBanner(
                        banner = banner,
                        enabled = !uiState.isSaving && !uiState.isImportingPhoto,
                        onLogNow = onLogPlannedNow
                    )
                }

                uiState.items.forEachIndexed { index, item ->
                    val content: @Composable () -> Unit = {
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
                            onItemTypeChange = { type -> onItemTypeChange(index, type) },
                            onOriginChange = { origin -> onOriginChange(index, origin) },
                            onDescriptionChange = { text -> onDescriptionChange(index, text) },
                            onAddFromCamera = { onAddFromCamera(index, item.remainingPhotoSlots) },
                            onAddFromGallery = { launchGalleryForItem(index) },
                            onViewPhoto = { fileName ->
                                fullScreenPhotoIsDrink = item.itemType == ItemType.DRINK
                                fullScreenPhotoFileName = fileName
                            },
                            onRemovePhoto = { fileName -> onRemovePhoto(index, fileName) },
                            onRemoveItem = { onRemoveItem(index) },
                            onDescribePhotos = { onDescribePhotos(index) },
                            onCancelPhotoAnalysis = { onCancelPhotoAnalysis(index) },
                            onAcceptSuggestedItemType = { onAcceptSuggestedItemType(index) },
                            onDismissSuggestedItemType = { onDismissSuggestedItemType(index) }
                        )
                    }
                    if (isSingleEntry) {
                        content()
                    } else {
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Box(modifier = Modifier.padding(12.dp)) {
                                content()
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = onAddItem,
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

                EntrySlotSelector(
                    selectedSlot = uiState.slot,
                    enabled = !uiState.isSaving,
                    onSelectSlot = onSlotChange
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(
                            when {
                                !isSingleEntry -> R.string.editor_time_label
                                isSingleDrink -> R.string.editor_drunk_at_label
                                else -> R.string.editor_eaten_at_label
                            }
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AssistChip(
                        onClick = { showDatePicker = true },
                        label = { Text(text = consumedAtLabel) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_schedule),
                                contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize)
                            )
                        },
                        modifier = Modifier.semantics {
                            contentDescription = consumedAtCd
                        }
                    )
                }

                EditorLocationSection(
                    location = uiState.location,
                    enabled = !uiState.isSaving,
                    onEditLocation = onEditLocation,
                    onRemoveLocation = onRemoveLocation
                )

                if (uiState.isEditMode && uiState.createdAt != null && uiState.updatedAt != null) {
                    Text(
                        text = stringResource(
                            R.string.editor_metadata_created_edited,
                            DateTimeFormatting.formatMetadataDateTime(uiState.createdAt, zoneId),
                            DateTimeFormatting.formatMetadataDateTime(uiState.updatedAt, zoneId)
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        onDiscardAndNavigateBack()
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
                        onConsumedAtChange(updated)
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
    onItemTypeChange: (ItemType) -> Unit,
    onOriginChange: (Origin?) -> Unit,
    onDescriptionChange: (String) -> Unit,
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

        EditorPhotoSection(
            itemType = item.itemType,
            photoFileNames = item.photoFileNames,
            imageLoader = imageLoader,
            canAddPhoto = canAddPhoto,
            canAddFromCamera = canAddFromCamera,
            hasImportError = hasImportError,
            onAddFromCamera = onAddFromCamera,
            onAddFromGallery = onAddFromGallery,
            onViewPhoto = onViewPhoto,
            onRemovePhoto = onRemovePhoto
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            IncognitoTextInput {
                OutlinedTextField(
                    value = item.description,
                    onValueChange = onDescriptionChange,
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
                    minLines = if (showHeader) 3 else 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    textStyle = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { base ->
                            if (descriptionFocusRequester != null) {
                                base.focusRequester(descriptionFocusRequester)
                            } else {
                                base
                            }
                        }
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
        }

        OriginSelector(
            selectedOrigin = item.origin,
            enabled = !isSaving,
            onSelectOrigin = onOriginChange
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntrySlotSelector(selectedSlot: EntrySlot?, enabled: Boolean, onSelectSlot: (EntrySlot?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.editor_slot_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            EntrySlot.entries.forEach { slot ->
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OriginSelector(selectedOrigin: Origin?, enabled: Boolean, onSelectOrigin: (Origin?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.editor_origin_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Origin.entries.forEach { origin ->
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorPhotoSection(
    itemType: ItemType,
    photoFileNames: List<String>,
    imageLoader: ImageLoader?,
    canAddPhoto: Boolean,
    canAddFromCamera: Boolean,
    hasImportError: Boolean,
    onAddFromCamera: () -> Unit,
    onAddFromGallery: () -> Unit,
    onViewPhoto: (String) -> Unit,
    onRemovePhoto: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(
                R.string.editor_photos_label,
                photoFileNames.size,
                EntryRepository.MAX_PHOTOS_PER_ITEM
            ),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (photoFileNames.isNotEmpty()) {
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
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable(onClick = { onViewPhoto(fileName) })
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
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
                        }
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
                    }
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
private fun EditorLocationSection(
    location: EntryLocation?,
    enabled: Boolean,
    onEditLocation: () -> Unit,
    onRemoveLocation: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.editor_location_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (location == null) {
            AssistChip(
                onClick = onEditLocation,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.editor_add_location)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                }
            )
        } else {
            val changeLabel = stringResource(R.string.editor_change_location)
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled, onClickLabel = changeLabel, onClick = onEditLocation)
                        .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp)
                    ) {
                        Text(
                            text = location.label,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        location.address?.let { address ->
                            Text(
                                text = address,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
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
            onSlotChange = {},
            onItemTypeChange = { _, _ -> },
            onOriginChange = { _, _ -> },
            onDescriptionChange = { _, _ -> },
            onConsumedAtChange = {},
            onAddFromCamera = { _, _ -> },
            onAddFromGallery = { _, _ -> },
            onRemovePhoto = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onEditLocation = {},
            onRemoveLocation = {},
            onSave = {},
            onDelete = {},
            onDiscardAndNavigateBack = {}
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
            onSlotChange = {},
            onItemTypeChange = { _, _ -> },
            onOriginChange = { _, _ -> },
            onDescriptionChange = { _, _ -> },
            onConsumedAtChange = {},
            onAddFromCamera = { _, _ -> },
            onAddFromGallery = { _, _ -> },
            onRemovePhoto = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onEditLocation = {},
            onRemoveLocation = {},
            onSave = {},
            onDelete = {},
            onDiscardAndNavigateBack = {}
        )
    }
}

@Preview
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
            onSlotChange = {},
            onItemTypeChange = { _, _ -> },
            onOriginChange = { _, _ -> },
            onDescriptionChange = { _, _ -> },
            onConsumedAtChange = {},
            onAddFromCamera = { _, _ -> },
            onAddFromGallery = { _, _ -> },
            onRemovePhoto = { _, _ -> },
            onAddItem = {},
            onRemoveItem = {},
            onEditLocation = {},
            onRemoveLocation = {},
            onSave = {},
            onDelete = {},
            onDiscardAndNavigateBack = {}
        )
    }
}
