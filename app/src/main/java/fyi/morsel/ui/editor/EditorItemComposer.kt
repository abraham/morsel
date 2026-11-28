package fyi.morsel.ui.editor

import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.ui.balance.rememberMealBalanceOutputTransformation
import fyi.morsel.ui.common.FoodAutocompleteChipStrip
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.log.isReducedMotionEnabled

@Composable
internal fun EditorItemComposer(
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
    onPreparationChange: (Preparation?) -> Unit,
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
    onDismissSuggestedItemType: () -> Unit,
    modifier: Modifier = Modifier,
    parsedBalance: ParsedItemBalance? = null,
    onDownloadPendingPhoto: (String) -> Unit = {},
    onRemovePendingPhoto: (String) -> Unit = {}
) {
    val isDrink = item.itemType == ItemType.DRINK

    MorselCard(
        modifier = modifier,
        verticalSpacing = 10.dp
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

        val suggested = item.suggestedItemType
        val reducedMotion = LocalContext.current.isReducedMotionEnabled()
        CapturedAnimatedVisibility(
            visible = suggested != null,
            enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
            exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically()
        ) {
            if (suggested != null) {
                ItemTypeSuggestionBanner(
                    suggestedType = suggested,
                    enabled = !isSaving,
                    onAccept = onAcceptSuggestedItemType,
                    onDismiss = onDismissSuggestedItemType
                )
            }
        }

        if (item.photoFileNames.isNotEmpty() || item.pendingPhotos.isNotEmpty()) {
            EditorPhotoCarousel(
                itemType = item.itemType,
                photoFileNames = item.photoFileNames,
                pendingPhotos = item.pendingPhotos,
                imageLoader = imageLoader,
                onViewPhoto = onViewPhoto,
                onRemovePhoto = onRemovePhoto,
                onDownloadPendingPhoto = onDownloadPendingPhoto,
                onRemovePendingPhoto = onRemovePendingPhoto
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

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val descriptionState = rememberSyncedTextFieldState(
                text = item.description,
                onTextChange = onDescriptionChange
            )
            val balanceOutputTransformation = rememberMealBalanceOutputTransformation(parsedBalance)
            IncognitoTextInput {
                OutlinedTextField(
                    state = descriptionState,
                    outputTransformation = balanceOutputTransformation,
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
                    lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 2),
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

        PreparationSelector(
            selectedPreparation = item.preparation,
            enabled = !isSaving,
            onSelectPreparation = onPreparationChange
        )
    }
}

@Composable
private fun PreparationSelector(
    selectedPreparation: Preparation?,
    enabled: Boolean,
    onSelectPreparation: (Preparation?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.editor_preparation_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Preparation.entries, key = { it.name }) { preparation ->
                val selected = selectedPreparation == preparation
                FilterChip(
                    selected = selected,
                    onClick = { onSelectPreparation(if (selected) null else preparation) },
                    enabled = enabled,
                    label = { Text(text = stringResource(preparation.labelRes())) },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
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
