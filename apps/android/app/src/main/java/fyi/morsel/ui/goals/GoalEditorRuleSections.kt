package fyi.morsel.ui.goals

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.ui.balance.labelRes
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import java.time.LocalTime

@Composable
internal fun GoalQuickInputSection(
    uiState: GoalEditorUiState,
    onQuickInputChange: (String) -> Unit,
    onApplyQuickInput: () -> Unit,
    onParseWithGemma: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val quickInputState = rememberSyncedTextFieldState(
            text = uiState.quickInput,
            onTextChange = onQuickInputChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = quickInputState,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_quick_input_label)) },
                placeholder = { Text(text = stringResource(R.string.goal_editor_quick_input_placeholder)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                onKeyboardAction = { onApplyQuickInput() },
                trailingIcon = {
                    if (uiState.quickInput.isNotBlank()) {
                        IconButton(onClick = onApplyQuickInput) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = stringResource(R.string.goal_editor_quick_input_apply_cd)
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (uiState.quickInputConfidence == ParseConfidence.LOW) {
            Text(
                text = stringResource(R.string.goal_editor_quick_input_low),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val showGemmaFallback = uiState.canParseWithAi &&
            uiState.quickInput.isNotBlank() &&
            (
                uiState.quickInputConfidence == ParseConfidence.LOW ||
                    uiState.quickInputConfidence == ParseConfidence.PARTIAL
                )
        if (showGemmaFallback) {
            OutlinedButton(
                onClick = onParseWithGemma,
                enabled = !uiState.isParsingWithAi,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                if (uiState.isParsingWithAi) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(text = stringResource(R.string.goal_editor_parsing_with_gemma))
                } else {
                    Text(text = stringResource(R.string.goal_editor_parse_with_gemma))
                }
            }
        }
        if (uiState.aiParseError) {
            Text(
                text = stringResource(R.string.goal_editor_gemma_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
internal fun SpecificCategorySection(uiState: GoalEditorUiState, callbacks: GoalEditorCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GoalSectionHeading(text = stringResource(R.string.goal_editor_section_specific))
        FlexBox(config = GoalChipGroupFlexConfig) {
            GoalCategory.entries.forEach { category ->
                FilterChip(
                    selected = uiState.category == category,
                    onClick = { callbacks.onCategoryChange(category) },
                    label = { Text(text = stringResource(category.labelRes())) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        when (uiState.category) {
            GoalCategory.PREPARATION -> {
                Text(
                    text = stringResource(R.string.goal_editor_preparations_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlexBox(config = GoalChipGroupFlexConfig) {
                    Preparation.entries.forEach { preparation ->
                        FilterChip(
                            selected = preparation in uiState.preparations,
                            onClick = { callbacks.onTogglePreparation(preparation) },
                            label = { Text(text = stringResource(preparation.labelRes())) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                ItemTypeFilterRow(
                    selected = uiState.itemTypeFilter,
                    onSelect = callbacks.onItemTypeFilterChange
                )
            }

            GoalCategory.MEAL_SLOT_CONSISTENCY -> {
                Text(
                    text = stringResource(R.string.goal_editor_slot_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlexBox(config = GoalChipGroupFlexConfig) {
                    EntrySlot.entries.forEach { slot ->
                        FilterChip(
                            selected = uiState.slot == slot,
                            onClick = { callbacks.onSlotChange(slot) },
                            label = { Text(text = stringResource(slot.labelRes())) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.goal_editor_drift_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlexBox(config = GoalChipGroupFlexConfig) {
                    val driftOptions: List<Int?> = listOf(null, 15, 30, 60)
                    driftOptions.forEach { drift ->
                        val label = if (drift == null) {
                            stringResource(R.string.goal_editor_drift_any)
                        } else {
                            pluralStringResource(R.plurals.goal_editor_drift_minutes, drift, drift)
                        }
                        FilterChip(
                            selected = uiState.maxDriftMinutes == drift,
                            onClick = { callbacks.onMaxDriftMinutesChange(drift) },
                            label = { Text(text = label) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }
            }

            GoalCategory.EATING_WINDOW -> {
                EatingWindowControls(
                    uiState = uiState,
                    onRuleTypeChange = callbacks.onEatingWindowRuleTypeChange,
                    onCutoffHourChange = callbacks.onCutoffHourChange,
                    onMaxWindowHoursChange = callbacks.onMaxWindowHoursChange
                )
            }

            GoalCategory.KEYWORD_FREQUENCY -> {
                val keywordState = rememberSyncedTextFieldState(
                    text = uiState.keyword,
                    onTextChange = callbacks.onKeywordChange
                )
                IncognitoTextInput {
                    OutlinedTextField(
                        state = keywordState,
                        shape = MaterialTheme.shapes.medium,
                        label = { Text(text = stringResource(R.string.goal_editor_keyword_label)) },
                        placeholder = { Text(text = stringResource(R.string.goal_editor_keyword_placeholder)) },
                        lineLimits = TextFieldLineLimits.SingleLine,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { callbacks.onKeywordFocusChanged(it.isFocused) }
                    )
                }
                if (uiState.keywordSuggestions.isNotEmpty() && !uiState.isSaving) {
                    FoodAutocompletePanel(
                        suggestions = uiState.keywordSuggestions,
                        onSelect = callbacks.onSelectKeywordSuggestion,
                        contextItemType = uiState.itemTypeFilter
                    )
                }
                ItemTypeFilterRow(
                    selected = uiState.itemTypeFilter,
                    onSelect = callbacks.onItemTypeFilterChange
                )
            }

            GoalCategory.LOGGING_HABIT -> {
                GoalSwitchRow(
                    label = stringResource(R.string.goal_editor_require_photo),
                    checked = uiState.requireFlag,
                    onCheckedChange = callbacks.onRequireFlagChange
                )
            }

            GoalCategory.PLAN_ADHERENCE -> {
                GoalSwitchRow(
                    label = stringResource(R.string.goal_editor_require_unchanged),
                    checked = uiState.requireFlag,
                    onCheckedChange = callbacks.onRequireFlagChange
                )
            }

            GoalCategory.PLATE_BALANCE -> {
                PlateBalanceRuleControls(
                    uiState = uiState,
                    onRuleTypeChange = callbacks.onPlateBalanceRuleTypeChange,
                    onCategoryChange = callbacks.onPlateBalanceCategoryChange,
                    onSlotChange = callbacks.onPlateBalanceSlotChange
                )
            }
        }
    }
}

@Composable
private fun PlateBalanceRuleControls(
    uiState: GoalEditorUiState,
    onRuleTypeChange: (PlateBalanceGoalRuleType) -> Unit,
    onCategoryChange: (PlateCategory) -> Unit,
    onSlotChange: (EntrySlot?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = stringResource(R.string.goal_editor_plate_rule_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(config = GoalChipGroupFlexConfig) {
            PlateBalanceGoalRuleType.entries.forEach { ruleType ->
                FilterChip(
                    selected = uiState.plateBalanceRuleType == ruleType,
                    onClick = { onRuleTypeChange(ruleType) },
                    label = {
                        Text(
                            text = stringResource(
                                when (ruleType) {
                                    PlateBalanceGoalRuleType.BALANCED_MEALS ->
                                        R.string.goal_editor_plate_rule_balanced_meals

                                    PlateBalanceGoalRuleType.BALANCED_DAYS ->
                                        R.string.goal_editor_plate_rule_balanced_days

                                    PlateBalanceGoalRuleType.INCLUDE_CATEGORY ->
                                        R.string.goal_editor_plate_rule_include_category

                                    PlateBalanceGoalRuleType.LIMIT_CATEGORY ->
                                        R.string.goal_editor_plate_rule_limit_category
                                }
                            )
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }

        if (uiState.plateBalanceRuleType.requiresCategory()) {
            val categoryOptions = if (uiState.plateBalanceRuleType == PlateBalanceGoalRuleType.INCLUDE_CATEGORY) {
                listOf(
                    PlateCategory.VEGETABLES,
                    PlateCategory.FRUITS,
                    PlateCategory.WHOLE_GRAINS,
                    PlateCategory.HEALTHY_PROTEIN,
                    PlateCategory.HEALTHY_OILS,
                    PlateCategory.HEALTHY_DRINK
                )
            } else {
                listOf(
                    PlateCategory.SUGARY_DRINK,
                    PlateCategory.RED_OR_PROCESSED_MEAT,
                    PlateCategory.REFINED_GRAINS,
                    PlateCategory.POTATOES,
                    PlateCategory.SWEETS_OR_TREATS,
                    PlateCategory.ALCOHOL,
                    PlateCategory.DAIRY,
                    PlateCategory.FRUIT_JUICE
                )
            }
            Text(
                text = stringResource(R.string.goal_editor_plate_category_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlexBox(config = GoalChipGroupFlexConfig) {
                categoryOptions.forEach { category ->
                    FilterChip(
                        selected = uiState.plateBalanceCategory == category,
                        onClick = { onCategoryChange(category) },
                        label = { Text(text = stringResource(category.labelRes())) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }

            Text(
                text = stringResource(R.string.goal_editor_plate_slot_optional_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlexBox(config = GoalChipGroupFlexConfig) {
                FilterChip(
                    selected = uiState.plateBalanceSlot == null,
                    onClick = { onSlotChange(null) },
                    label = { Text(text = stringResource(R.string.goal_editor_plate_slot_any)) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
                EntrySlot.entries.forEach { slot ->
                    FilterChip(
                        selected = uiState.plateBalanceSlot == slot,
                        onClick = { onSlotChange(slot) },
                        label = { Text(text = stringResource(slot.labelRes())) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EatingWindowControls(
    uiState: GoalEditorUiState,
    onRuleTypeChange: (EatingWindowRuleType) -> Unit,
    onCutoffHourChange: (Int) -> Unit,
    onMaxWindowHoursChange: (Int) -> Unit
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = DateFormat.is24HourFormat(context)
    val options = EatingWindowRuleType.entries
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        options.forEachIndexed { index, ruleType ->
            val selected = uiState.eatingWindowRuleType == ruleType
            ToggleButton(
                checked = selected,
                onCheckedChange = { if (it) onRuleTypeChange(ruleType) },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(
                        when (ruleType) {
                            EatingWindowRuleType.BEFORE_CUTOFF -> R.string.goal_editor_window_before_cutoff
                            EatingWindowRuleType.MAX_SPAN -> R.string.goal_editor_window_max_span
                        }
                    )
                )
            }
        }
    }

    when (uiState.eatingWindowRuleType) {
        EatingWindowRuleType.BEFORE_CUTOFF -> {
            val cutoffHour = (uiState.cutoffMinute / 60).coerceIn(18, 23)
            val formattedTime = DateTimeFormatting.formatLocalTime(
                time = LocalTime.of(cutoffHour, 0),
                is24Hour = is24Hour,
                locale = locale
            )
            GoalStepperRow(
                label = stringResource(R.string.goal_editor_cutoff_label),
                valueText = formattedTime,
                canDecrement = cutoffHour > 18,
                canIncrement = cutoffHour < 23,
                onDecrement = { onCutoffHourChange(cutoffHour - 1) },
                onIncrement = { onCutoffHourChange(cutoffHour + 1) }
            )
        }

        EatingWindowRuleType.MAX_SPAN -> {
            val spanHours = (uiState.maxWindowMinutes / 60).coerceIn(6, 16)
            GoalStepperRow(
                label = stringResource(R.string.goal_editor_max_span_label),
                valueText = stringResource(R.string.goal_editor_max_span_value, spanHours),
                canDecrement = spanHours > 6,
                canIncrement = spanHours < 16,
                onDecrement = { onMaxWindowHoursChange(spanHours - 1) },
                onIncrement = { onMaxWindowHoursChange(spanHours + 1) }
            )
        }
    }
}

@Composable
private fun ItemTypeFilterRow(selected: ItemType?, onSelect: (ItemType?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.goal_editor_item_type_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlexBox(config = GoalChipGroupFlexConfig) {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text(text = stringResource(R.string.filter_all)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = selected == ItemType.FOOD,
                onClick = { onSelect(ItemType.FOOD) },
                label = { Text(text = stringResource(R.string.filter_food)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
            FilterChip(
                selected = selected == ItemType.DRINK,
                onClick = { onSelect(ItemType.DRINK) },
                label = { Text(text = stringResource(R.string.filter_drinks)) },
                modifier = Modifier.heightIn(min = 48.dp)
            )
        }
    }
}

private fun GoalCategory.labelRes(): Int = when (this) {
    GoalCategory.PREPARATION -> R.string.goal_category_preparation
    GoalCategory.MEAL_SLOT_CONSISTENCY -> R.string.goal_category_meal_timing
    GoalCategory.EATING_WINDOW -> R.string.goal_category_eating_window
    GoalCategory.KEYWORD_FREQUENCY -> R.string.goal_category_keyword
    GoalCategory.LOGGING_HABIT -> R.string.goal_category_logging
    GoalCategory.PLAN_ADHERENCE -> R.string.goal_category_plans
    GoalCategory.PLATE_BALANCE -> R.string.goal_category_plate_balance
}
