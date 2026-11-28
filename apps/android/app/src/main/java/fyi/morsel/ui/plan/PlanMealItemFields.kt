package fyi.morsel.ui.plan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.ui.balance.rememberMealBalanceOutputTransformation
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import java.time.LocalTime
import java.util.Locale

@Composable
internal fun PlannedItemFields(
    item: PlanMealItemUiState,
    itemIndex: Int,
    showHeader: Boolean,
    canRemove: Boolean,
    isSaving: Boolean,
    autocompleteSuggestions: List<FoodAutocompleteSuggestion>,
    onFocused: () -> Unit,
    onFocusLost: () -> Unit,
    onSelectAutocomplete: (FoodAutocompleteSuggestion) -> Unit,
    onItemTypeChange: (ItemType) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onRemoveItem: () -> Unit,
    parsedBalance: ParsedItemBalance? = null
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

        PlanItemTypeSelector(
            selectedType = item.itemType,
            enabled = !isSaving,
            onSelectType = onItemTypeChange
        )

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
                enabled = !isSaving,
                isError = item.isOverLimit,
                label = {
                    Text(
                        text = stringResource(
                            if (isDrink) {
                                R.string.plan_meal_description_label_drink
                            } else {
                                R.string.plan_meal_description_label
                            }
                        )
                    )
                },
                placeholder = {
                    Text(
                        text = stringResource(
                            if (isDrink) {
                                R.string.plan_meal_description_placeholder_drink
                            } else {
                                R.string.plan_meal_description_placeholder
                            }
                        )
                    )
                },
                supportingText = if (item.isOverLimit) {
                    {
                        Text(
                            text = pluralStringResource(
                                R.plurals.plan_meal_description_too_long,
                                PlannedEntryRepository.MAX_DESCRIPTION_LENGTH,
                                PlannedEntryRepository.MAX_DESCRIPTION_LENGTH
                            )
                        )
                    }
                } else {
                    null
                },
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = if (showHeader) 2 else 3),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                textStyle = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { focusState ->
                        if (focusState.isFocused) onFocused() else onFocusLost()
                    }
            )
        }

        if (autocompleteSuggestions.isNotEmpty() && !isSaving) {
            FoodAutocompletePanel(
                suggestions = autocompleteSuggestions,
                onSelect = onSelectAutocomplete,
                contextItemType = item.itemType
            )
        }
    }
}

@Composable
private fun PlanItemTypeSelector(selectedType: ItemType, enabled: Boolean, onSelectType: (ItemType) -> Unit) {
    Row(
        modifier = Modifier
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
                .defaultMinSize(minHeight = 48.dp)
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
                .defaultMinSize(minHeight = 48.dp)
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
internal fun RecentSuggestionsSection(
    suggestions: List<RecentMealSuggestion>,
    enabled: Boolean,
    onSelect: (RecentMealSuggestion) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_reuse_recent_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(suggestions, key = { "${it.type.name}:${it.description}" }) { suggestion ->
                val iconRes = when {
                    suggestion.isFavorite -> R.drawable.ic_star
                    suggestion.isSaved -> R.drawable.ic_meals
                    suggestion.type == ItemType.DRINK -> R.drawable.ic_drink
                    else -> R.drawable.ic_food
                }
                SuggestionChip(
                    onClick = { onSelect(suggestion) },
                    enabled = enabled,
                    label = {
                        Text(
                            text = suggestion.displayTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp)
                        )
                    },
                    icon = {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            tint = if (suggestion.isFavorite) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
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
internal fun PlannedSlotSelector(selectedSlot: EntrySlot, enabled: Boolean, onSelectSlot: (EntrySlot) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_slot_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                rowGap(4.dp)
                columnGap(8.dp)
            },
            modifier = Modifier.selectableGroup()
        ) {
            EntrySlot.entries.forEach { slot ->
                val selected = selectedSlot == slot
                FilterChip(
                    selected = selected,
                    onClick = { onSelectSlot(slot) },
                    enabled = enabled,
                    label = { Text(text = stringResource(slot.labelRes())) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { role = Role.RadioButton }
                )
            }
        }
    }
}

@Composable
internal fun PlannedTimeSection(
    effectiveTime: LocalTime,
    isCustom: Boolean,
    is24Hour: Boolean,
    locale: Locale,
    enabled: Boolean,
    onOpenTimePicker: () -> Unit,
    onResetTime: () -> Unit
) {
    val formatted = DateTimeFormatting.formatLocalTime(effectiveTime, is24Hour = is24Hour, locale = locale)
    val labelText = if (isCustom) {
        formatted
    } else {
        stringResource(R.string.plan_meal_time_default_value, formatted)
    }
    val timeCd = stringResource(R.string.plan_meal_time_cd, formatted)

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_time_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = onOpenTimePicker,
                enabled = enabled,
                label = { Text(text = labelText) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_schedule),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = timeCd }
            )
            if (isCustom) {
                IconButton(
                    onClick = onResetTime,
                    enabled = enabled
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.plan_meal_time_reset_cd)
                    )
                }
            }
        }
    }
}
