package fyi.morsel.ui.editor

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.ui.balance.LiveMealBalancePreview
import fyi.morsel.ui.balance.findParsedItem
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreview
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@Immutable
data class EditorCallbacks(
    val onSlotChange: (EntrySlot?) -> Unit = {},
    val onItemTypeChange: (Int, ItemType) -> Unit = { _, _ -> },
    val onPreparationChange: (Int, Preparation?) -> Unit = { _, _ -> },
    val onDescriptionChange: (Int, String) -> Unit = { _, _ -> },
    val onItemFocusChanged: (Int, Boolean) -> Unit = { _, _ -> },
    val onSelectAutocompleteSuggestion: (Int, FoodAutocompleteSuggestion) -> Unit = { _, _ -> },
    val onSelectSavedMeal: (Int, SavedMeal) -> Unit = { _, _ -> },
    val onConsumedAtChange: (Instant) -> Unit = {},
    val onAddFromCamera: (Int, Int) -> Unit = { _, _ -> },
    val onAddFromGallery: (Int, List<Uri>) -> Unit = { _, _ -> },
    val onRemovePhoto: (Int, String) -> Unit = { _, _ -> },
    val onDownloadPendingPhoto: (Int, String) -> Unit = { _, _ -> },
    val onRemovePendingPhoto: (Int, String) -> Unit = { _, _ -> },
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
    val onLogPlannedNow: () -> Unit = {},
    val onRetryLoad: () -> Unit = {}
)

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
    var showPreparationSheet by rememberSaveable { mutableStateOf(false) }
    var showSlotSheet by rememberSaveable { mutableStateOf(false) }
    var showDateTimeSheet by rememberSaveable { mutableStateOf(false) }
    var fullScreenPhotoFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var fullScreenPhotoIsDrink by rememberSaveable { mutableStateOf(false) }
    var galleryTargetItemIndex by rememberSaveable { mutableIntStateOf(0) }
    var activeItemLocalId by rememberSaveable { mutableStateOf<Int?>(null) }
    var knownItemIds by remember { mutableStateOf<List<Int>>(emptyList()) }

    val effectiveActiveLocalId = if (uiState.isLoading || uiState.items.isEmpty()) {
        activeItemLocalId
    } else {
        resolveNextActiveItemLocalId(
            currentActiveId = activeItemLocalId,
            previousItemIds = knownItemIds,
            items = uiState.items
        )
    }
    val activeItemIndex = uiState.items
        .indexOfFirst { it.localId == effectiveActiveLocalId }
        .coerceAtLeast(0)
    val activeItem = uiState.items.getOrNull(activeItemIndex)

    SideEffect {
        if (!uiState.isLoading && uiState.items.isNotEmpty()) {
            if (activeItemLocalId != effectiveActiveLocalId) {
                activeItemLocalId = effectiveActiveLocalId
            }
            val currentIds = uiState.items.map { it.localId }
            if (knownItemIds != currentIds) {
                knownItemIds = currentIds
            }
        }
    }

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

    // Focus the description once for a new single-item entry or a newly added blank item;
    // not again after rotation, which would reopen a keyboard the user dismissed.
    var lastAutoFocusedLocalId by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(uiState.isEditMode, uiState.isLoading, uiState.plannedBanner, effectiveActiveLocalId) {
        val currentActive = uiState.items.firstOrNull { it.localId == effectiveActiveLocalId } ?: return@LaunchedEffect
        val isNewBlankAddedItem = !uiState.isSingleItem &&
            currentActive.existingItemId == null &&
            currentActive.description.isBlank()
        val isNewSingleItem = !uiState.isEditMode && uiState.isSingleItem && uiState.plannedBanner == null
        if (!uiState.isLoading &&
            lastAutoFocusedLocalId != currentActive.localId &&
            (isNewSingleItem || isNewBlankAddedItem)
        ) {
            focusRequester.requestFocus()
            lastAutoFocusedLocalId = currentActive.localId
        }
    }

    val isSingleDrink = uiState.isSingleItem && uiState.primaryItem.itemType == ItemType.DRINK
    val isSingleEntry = uiState.isSingleItem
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

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            EditorTopBar(
                isEditMode = uiState.isEditMode,
                isSingleEntry = isSingleEntry,
                isSingleDrink = isSingleDrink,
                hasSlot = uiState.slot != null,
                canDelete = !uiState.isSaving && !uiState.isLoading && !uiState.loadError,
                onBack = handleBack,
                onDelete = callbacks.onDelete
            )
        },
        bottomBar = {
            if (!uiState.isLoading && !uiState.loadError) {
                EditorBottomActionBar(
                    selectedSlot = uiState.slot,
                    consumedAtLabel = consumedAtLabel,
                    consumedAtCd = consumedAtCd,
                    location = uiState.location,
                    enabled = !uiState.isSaving,
                    canSave = uiState.canSave,
                    onEditSlot = { showSlotSheet = true },
                    onEditTime = { showDateTimeSheet = true },
                    onEditLocation = callbacks.onEditLocation,
                    onSave = callbacks.onSave
                )
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        if (uiState.isLoading) {
            MorselDelayedLoadingIndicator(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else if (uiState.loadError) {
            MorselLoadErrorState(
                onRetry = callbacks.onRetryLoad,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else {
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                uiState.actionError?.let { error ->
                    MorselErrorBanner(
                        message = stringResource(
                            editorActionErrorRes(
                                error = error,
                                isSingleEntry = isSingleEntry,
                                isSingleDrink = isSingleDrink
                            )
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

                var nonBlankItemIndex = 0
                uiState.items.forEachIndexed { index, item ->
                    val parsedBalance = if (item.description.isNotBlank()) {
                        val currentNonBlankIndex = nonBlankItemIndex
                        nonBlankItemIndex++
                        uiState.liveBalanceSummary.findParsedItem(currentNonBlankIndex, item.description)
                    } else {
                        null
                    }
                    if (index == activeItemIndex) {
                        EditorItemComposer(
                            item = item,
                            itemIndex = index,
                            showHeader = !isSingleEntry,
                            canRemove = !isSingleEntry && !uiState.isSaving,
                            isSaving = uiState.isSaving,
                            canAddPhoto = uiState.canAddPhotoFor(index),
                            canAddFromCamera = canAddFromCamera,
                            hasImportError = uiState.photoImportError && index == galleryTargetItemIndex,
                            imageLoader = imageLoader,
                            descriptionFocusRequester = focusRequester,
                            autocompleteSuggestions = if (uiState.autocompleteItemIndex == index) {
                                uiState.autocompleteSuggestions
                            } else {
                                emptyList()
                            },
                            quickPickSavedMeals = if (!uiState.isEditMode &&
                                item.itemType == ItemType.FOOD &&
                                item.description.isBlank()
                            ) {
                                uiState.quickPickSavedMeals
                            } else {
                                emptyList()
                            },
                            onItemTypeChange = { type -> callbacks.onItemTypeChange(index, type) },
                            onDescriptionChange = { text -> callbacks.onDescriptionChange(index, text) },
                            onFocusChanged = { focused -> callbacks.onItemFocusChanged(index, focused) },
                            onSelectAutocomplete = { suggestion ->
                                callbacks.onSelectAutocompleteSuggestion(index, suggestion)
                            },
                            onSelectSavedMeal = { meal -> callbacks.onSelectSavedMeal(index, meal) },
                            onAddFromCamera = { callbacks.onAddFromCamera(index, item.remainingPhotoSlots) },
                            onAddFromGallery = { launchGalleryForItem(index) },
                            onEditPreparation = { showPreparationSheet = true },
                            onViewPhoto = { fileName ->
                                fullScreenPhotoIsDrink = item.itemType == ItemType.DRINK
                                fullScreenPhotoFileName = fileName
                            },
                            onRemovePhoto = { fileName -> callbacks.onRemovePhoto(index, fileName) },
                            onDownloadPendingPhoto = { uuid -> callbacks.onDownloadPendingPhoto(index, uuid) },
                            onRemovePendingPhoto = { uuid -> callbacks.onRemovePendingPhoto(index, uuid) },
                            onRemoveItem = { callbacks.onRemoveItem(index) },
                            onDescribePhotos = { callbacks.onDescribePhotos(index) },
                            onCancelPhotoAnalysis = { callbacks.onCancelPhotoAnalysis(index) },
                            onAcceptSuggestedItemType = { callbacks.onAcceptSuggestedItemType(index) },
                            onDismissSuggestedItemType = { callbacks.onDismissSuggestedItemType(index) },
                            parsedBalance = parsedBalance
                        )
                    } else {
                        EditorCollapsedItemCard(
                            item = item,
                            itemIndex = index,
                            canRemove = !isSingleEntry && !uiState.isSaving,
                            isSaving = uiState.isSaving,
                            imageLoader = imageLoader,
                            parsedBalance = parsedBalance,
                            onSelect = {
                                callbacks.onItemFocusChanged(activeItemIndex, false)
                                activeItemLocalId = item.localId
                            },
                            onRemoveItem = { callbacks.onRemoveItem(index) }
                        )
                    }
                }

                TextButton(
                    onClick = callbacks.onAddItem,
                    enabled = !uiState.isSaving,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.action_add_another_item))
                }

                uiState.liveBalanceSummary?.let { summary ->
                    LiveMealBalancePreview(summary = summary)
                }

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
        EditorDiscardDialog(
            onDiscard = {
                showDiscardDialog = false
                callbacks.onDiscardAndNavigateBack()
            },
            onKeepEditing = { showDiscardDialog = false }
        )
    }

    if (showPreparationSheet) {
        EditorPreparationSheet(
            selectedPreparation = activeItem?.preparation,
            onSelectPreparation = { preparation ->
                callbacks.onPreparationChange(activeItemIndex, preparation)
            },
            onDismiss = { showPreparationSheet = false }
        )
    }

    if (showSlotSheet) {
        EditorSlotSheet(
            selectedSlot = uiState.slot,
            onSelectSlot = callbacks.onSlotChange,
            onDismiss = { showSlotSheet = false }
        )
    }

    if (showDateTimeSheet) {
        EditorDateTimeSheet(
            consumedAt = uiState.consumedAt,
            zoneId = zoneId,
            onConfirm = { updated ->
                callbacks.onConsumedAtChange(updated)
                showDateTimeSheet = false
            },
            onDismiss = { showDateTimeSheet = false }
        )
    }

    val previewFileName = fullScreenPhotoFileName
    if (previewFileName != null && imageLoader != null) {
        FullScreenPhotoDialog(
            fileName = previewFileName,
            isDrink = fullScreenPhotoIsDrink,
            imageLoader = imageLoader,
            onDismiss = { fullScreenPhotoFileName = null }
        )
    }
}

@Composable
private fun EditorTopBar(
    isEditMode: Boolean,
    isSingleEntry: Boolean,
    isSingleDrink: Boolean,
    hasSlot: Boolean,
    canDelete: Boolean,
    onBack: () -> Unit,
    onDelete: () -> Unit
) {
    TopAppBar(
        title = {
            Text(
                text = stringResource(
                    when {
                        !isSingleEntry && isEditMode -> R.string.editor_title_edit_entry
                        !isSingleEntry -> R.string.editor_title_new_entry
                        isEditMode && isSingleDrink -> R.string.editor_title_edit_drink
                        isEditMode -> R.string.editor_title_edit
                        isSingleDrink -> R.string.editor_title_new_drink
                        else -> R.string.editor_title_new
                    }
                ),
                style = MaterialTheme.typography.titleLarge
            )
        },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.action_navigate_back)
                )
            }
        },
        actions = {
            if (isEditMode) {
                IconButton(onClick = onDelete, enabled = canDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(
                            when {
                                !isSingleEntry || hasSlot -> R.string.action_delete_entry
                                isSingleDrink -> R.string.action_delete_drink
                                else -> R.string.action_delete
                            }
                        )
                    )
                }
            }
        }
    )
}

private fun editorActionErrorRes(error: EditorActionError, isSingleEntry: Boolean, isSingleDrink: Boolean): Int =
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

private val PreviewNow: Instant = Instant.parse("2026-11-21T18:30:00Z")

@MorselPreviewLightDark
@Composable
private fun EditorScreenNewItemPreview() {
    EditorScreen(
        uiState = EditorUiState(
            isEditMode = false,
            isLoading = false,
            slot = EntrySlot.DINNER,
            items = listOf(
                EditorItemUiState(
                    localId = 0,
                    itemType = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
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

@MorselPreview
@Composable
private fun EditorScreenNewDrinkPreview() {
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

@MorselPreviewLightDark
@Composable
private fun EditorScreenEditWithErrorPreview() {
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
                    preparation = Preparation.DINING_OUT,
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
