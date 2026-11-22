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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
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
import fyi.morsel.data.ItemLocation
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.photo.EncryptedPhotoRequest
import fyi.morsel.ui.common.DarkSystemBarsEffect
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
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
    onItemTypeChange: (ItemType) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onConsumedAtChange: (Instant) -> Unit,
    onAddFromCamera: (Int) -> Unit,
    onAddFromGallery: (List<Uri>) -> Unit,
    onRemovePhoto: (String) -> Unit,
    onEditLocation: () -> Unit,
    onRemoveLocation: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onDiscardAndNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    onDescribePhotos: () -> Unit = {},
    onCancelPhotoAnalysis: () -> Unit = {},
    onAcceptSuggestedItemType: () -> Unit = {},
    onDismissSuggestedItemType: () -> Unit = {},
    onUndoDescriptionReplace: () -> Unit = {},
    onDismissDescriptionUndo: (Long) -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val descriptionUpdatedMessage = stringResource(R.string.editor_ai_description_updated)
    val undoLabel = stringResource(R.string.action_undo)
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var pickedUtcDateMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var fullScreenPhotoFileName by rememberSaveable { mutableStateOf<String?>(null) }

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
        if (uri != null) onAddFromGallery(listOf(uri))
    }

    val multiMax = uiState.remainingPhotoSlots.coerceAtLeast(2)
    val multiPhotoPicker = rememberLauncherForActivityResult(
        contract = remember(multiMax) { ActivityResultContracts.PickMultipleVisualMedia(maxItems = multiMax) }
    ) { uris ->
        if (uris.isNotEmpty()) onAddFromGallery(uris)
    }

    val launchGallery = {
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        if (uiState.remainingPhotoSlots <= 1) {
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

    // Focus the description once for a new meal; not again after rotation, which would reopen a
    // keyboard the user dismissed.
    var hasAutoFocused by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isEditMode, uiState.isLoading) {
        if (!hasAutoFocused && !uiState.isEditMode && !uiState.isLoading) {
            focusRequester.requestFocus()
            hasAutoFocused = true
        }
    }

    val isDrink = uiState.itemType == ItemType.DRINK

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
                                uiState.isEditMode && isDrink -> R.string.editor_title_edit_drink
                                uiState.isEditMode -> R.string.editor_title_edit
                                isDrink -> R.string.editor_title_new_drink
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
                                    if (isDrink) R.string.action_delete_drink else R.string.action_delete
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
                if (isDrink) R.string.editor_drunk_at_cd else R.string.editor_eaten_at_cd,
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
                                EditorActionError.SaveFailed ->
                                    if (isDrink) R.string.editor_save_error_drink else R.string.editor_save_error

                                EditorActionError.DeleteFailed ->
                                    if (isDrink) R.string.editor_delete_error_drink else R.string.editor_delete_error
                            }
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                ItemTypeSelector(
                    selectedType = uiState.itemType,
                    enabled = !uiState.isSaving,
                    onSelectType = onItemTypeChange
                )

                uiState.suggestedItemType?.let { suggested ->
                    ItemTypeSuggestionBanner(
                        suggestedType = suggested,
                        enabled = !uiState.isSaving,
                        onAccept = onAcceptSuggestedItemType,
                        onDismiss = onDismissSuggestedItemType
                    )
                }

                EditorPhotoSection(
                    itemType = uiState.itemType,
                    photoFileNames = uiState.photoFileNames,
                    imageLoader = imageLoader,
                    canAddPhoto = uiState.canAddPhoto,
                    canAddFromCamera = canAddFromCamera,
                    hasImportError = uiState.photoImportError,
                    onAddFromCamera = { onAddFromCamera(uiState.remainingPhotoSlots) },
                    onAddFromGallery = launchGallery,
                    onViewPhoto = { fileName -> fullScreenPhotoFileName = fileName },
                    onRemovePhoto = onRemovePhoto
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    IncognitoTextInput {
                        OutlinedTextField(
                            value = uiState.description,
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
                            minLines = 4,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                        )
                    }

                    if (uiState.isAnalyzingPhotos || uiState.canAnalyzePhotos || uiState.photoAnalysisError != null) {
                        PhotoAnalysisBar(
                            isAnalyzing = uiState.isAnalyzingPhotos,
                            canAnalyze = uiState.canAnalyzePhotos && !uiState.isSaving,
                            error = uiState.photoAnalysisError,
                            onDescribePhotos = onDescribePhotos,
                            onCancel = onCancelPhotoAnalysis
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(
                            if (isDrink) R.string.editor_drunk_at_label else R.string.editor_eaten_at_label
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
                        if (isDrink) R.string.drink_photo_cd else R.string.meal_photo_cd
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
                ItemRepository.MAX_PHOTOS_PER_ITEM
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
    location: ItemLocation?,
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
                itemType = ItemType.FOOD,
                description = "Pad thai with tofu",
                consumedAt = PreviewNow,
                hasUnsavedChanges = true
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            onItemTypeChange = {},
            onDescriptionChange = {},
            onConsumedAtChange = {},
            onAddFromCamera = {},
            onAddFromGallery = {},
            onRemovePhoto = {},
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
                itemType = ItemType.DRINK,
                description = "Oat milk cortado",
                consumedAt = PreviewNow,
                hasUnsavedChanges = true
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            onItemTypeChange = {},
            onDescriptionChange = {},
            onConsumedAtChange = {},
            onAddFromCamera = {},
            onAddFromGallery = {},
            onRemovePhoto = {},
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
                description = "Tonkotsu ramen",
                consumedAt = PreviewNow,
                createdAt = PreviewNow,
                updatedAt = PreviewNow.plusSeconds(600),
                photoFileNames = listOf("preview-1.enc", "preview-2.enc"),
                hasUnsavedChanges = true,
                actionError = EditorActionError.SaveFailed
            ),
            clock = Clock.fixed(PreviewNow, ZoneOffset.UTC),
            zoneId = ZoneOffset.UTC,
            imageLoader = null,
            canAddFromCamera = true,
            onItemTypeChange = {},
            onDescriptionChange = {},
            onConsumedAtChange = {},
            onAddFromCamera = {},
            onAddFromGallery = {},
            onRemovePhoto = {},
            onEditLocation = {},
            onRemoveLocation = {},
            onSave = {},
            onDelete = {},
            onDiscardAndNavigateBack = {}
        )
    }
}
