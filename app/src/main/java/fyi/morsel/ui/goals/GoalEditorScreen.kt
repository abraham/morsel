package fyi.morsel.ui.goals

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.ui.balance.labelRes
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselSectionHeader
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.common.rememberSyncedTextFieldValue
import fyi.morsel.ui.theme.MorselTheme
import fyi.morsel.ui.theme.tabularNumbers
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

@Immutable
data class GoalEditorCallbacks(
    val onQuickInputChange: (String) -> Unit = {},
    val onApplyQuickInput: () -> Unit = {},
    val onParseWithGemma: () -> Unit = {},
    val onCategoryChange: (GoalCategory) -> Unit = {},
    val onOperatorChange: (GoalOperator) -> Unit = {},
    val onTargetCountChange: (Int) -> Unit = {},
    val onTargetUnitChange: (GoalTargetUnit) -> Unit = {},
    val onPeriodChange: (GoalPeriod) -> Unit = {},
    val onTogglePreparation: (Preparation) -> Unit = {},
    val onSlotChange: (EntrySlot) -> Unit = {},
    val onMaxDriftMinutesChange: (Int?) -> Unit = {},
    val onEatingWindowRuleTypeChange: (EatingWindowRuleType) -> Unit = {},
    val onCutoffHourChange: (Int) -> Unit = {},
    val onMaxWindowHoursChange: (Int) -> Unit = {},
    val onKeywordChange: (String) -> Unit = {},
    val onKeywordFocusChanged: (Boolean) -> Unit = {},
    val onSelectKeywordSuggestion: (FoodAutocompleteSuggestion) -> Unit = {},
    val onItemTypeFilterChange: (ItemType?) -> Unit = {},
    val onRequireFlagChange: (Boolean) -> Unit = {},
    val onPlateBalanceRuleTypeChange: (PlateBalanceGoalRuleType) -> Unit = {},
    val onPlateBalanceCategoryChange: (PlateCategory) -> Unit = {},
    val onPlateBalanceSlotChange: (EntrySlot?) -> Unit = {},
    val onDurationPresetChange: (GoalDurationPreset) -> Unit = {},
    val onCustomEndDateSelected: (LocalDate) -> Unit = {},
    val onTitleChange: (String) -> Unit = {},
    val onMotivationNoteChange: (String) -> Unit = {},
    val onPinnedChange: (Boolean) -> Unit = {},
    val onSave: () -> Unit = {},
    val onTogglePauseResume: () -> Unit = {},
    val onArchive: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onNavigateBack: () -> Unit = {}
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalEditorScreen(uiState: GoalEditorUiState, callbacks: GoalEditorCallbacks, modifier: Modifier = Modifier) {
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showEndDatePicker by rememberSaveable { mutableStateOf(false) }

    val handleBack = {
        if (uiState.hasUnsavedChanges) {
            showDiscardDialog = true
        } else {
            callbacks.onNavigateBack()
        }
    }

    BackHandler(enabled = uiState.hasUnsavedChanges) {
        showDiscardDialog = true
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(
                            if (uiState.isEditMode) R.string.goal_editor_title_edit else R.string.goal_editor_title_new
                        )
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
                    TextButton(
                        onClick = callbacks.onSave,
                        enabled = uiState.canSave,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Text(text = stringResource(R.string.action_save))
                    }
                }
            )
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
                .padding(innerPadding)
                .imePadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = MaxContentWidth)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                uiState.actionError?.let { error ->
                    val messageRes = when (error) {
                        GoalEditorActionError.SaveFailed -> R.string.goal_editor_save_error
                        GoalEditorActionError.DeleteFailed -> R.string.goal_editor_delete_error
                    }
                    MorselErrorBanner(message = stringResource(messageRes))
                }

                if (!uiState.isEditMode) {
                    QuickInputSection(
                        uiState = uiState,
                        onQuickInputChange = callbacks.onQuickInputChange,
                        onApplyQuickInput = callbacks.onApplyQuickInput,
                        onParseWithGemma = callbacks.onParseWithGemma
                    )
                }

                SpecificCategorySection(
                    uiState = uiState,
                    callbacks = callbacks
                )

                MeasurableTargetSection(
                    uiState = uiState,
                    callbacks = callbacks
                )

                TimeBoundSection(
                    uiState = uiState,
                    onPeriodChange = callbacks.onPeriodChange,
                    onDurationPresetChange = { preset ->
                        callbacks.onDurationPresetChange(preset)
                        if (preset == GoalDurationPreset.CUSTOM) {
                            showEndDatePicker = true
                        }
                    },
                    onOpenEndDatePicker = { showEndDatePicker = true }
                )

                RelevantDetailsSection(
                    uiState = uiState,
                    onTitleChange = callbacks.onTitleChange,
                    onMotivationNoteChange = callbacks.onMotivationNoteChange,
                    onPinnedChange = callbacks.onPinnedChange
                )

                if (uiState.isEditMode) {
                    EditLifecycleSection(
                        status = uiState.status,
                        isSaving = uiState.isSaving,
                        onTogglePauseResume = callbacks.onTogglePauseResume,
                        onArchive = callbacks.onArchive,
                        onDelete = callbacks.onDelete
                    )
                }

                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showEndDatePicker) {
        val initialEndDate = uiState.endDate ?: uiState.startDate.plusWeeks(4).minusDays(1)
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = DateTimeFormatting.toDatePickerUtcMillis(initialEndDate)
        )
        DatePickerDialog(
            onDismissRequest = { showEndDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            callbacks.onCustomEndDateSelected(DateTimeFormatting.fromDatePickerUtcMillis(millis))
                        }
                        showEndDatePicker = false
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showEndDatePicker = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        ) {
            DatePicker(state = datePickerState)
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
                        callbacks.onNavigateBack()
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_discard))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDiscardDialog = false },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_keep_editing))
                }
            }
        )
    }
}

@Composable
private fun QuickInputSection(
    uiState: GoalEditorUiState,
    onQuickInputChange: (String) -> Unit,
    onApplyQuickInput: () -> Unit,
    onParseWithGemma: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        IncognitoTextInput {
            OutlinedTextField(
                value = uiState.quickInput,
                onValueChange = onQuickInputChange,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_quick_input_label)) },
                placeholder = { Text(text = stringResource(R.string.goal_editor_quick_input_placeholder)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onApplyQuickInput() }),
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SpecificCategorySection(uiState: GoalEditorUiState, callbacks: GoalEditorCallbacks) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(text = stringResource(R.string.goal_editor_section_specific))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                val (keywordValue, onKeywordValueChange) = rememberSyncedTextFieldValue(
                    text = uiState.keyword,
                    onTextChange = callbacks.onKeywordChange
                )
                IncognitoTextInput {
                    OutlinedTextField(
                        value = keywordValue,
                        onValueChange = onKeywordValueChange,
                        shape = MaterialTheme.shapes.medium,
                        label = { Text(text = stringResource(R.string.goal_editor_keyword_label)) },
                        placeholder = { Text(text = stringResource(R.string.goal_editor_keyword_placeholder)) },
                        singleLine = true,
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
                SwitchRow(
                    label = stringResource(R.string.goal_editor_require_photo),
                    checked = uiState.requireFlag,
                    onCheckedChange = callbacks.onRequireFlagChange
                )
            }

            GoalCategory.PLAN_ADHERENCE -> {
                SwitchRow(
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

@OptIn(ExperimentalLayoutApi::class)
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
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
            StepperRow(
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
            StepperRow(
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

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MeasurableTargetSection(uiState: GoalEditorUiState, callbacks: GoalEditorCallbacks) {
    val locale = LocalLocale.current.platformLocale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(text = stringResource(R.string.goal_editor_section_measurable))

        val operators = GoalOperator.entries
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            operators.forEachIndexed { index, op ->
                ToggleButton(
                    checked = uiState.operator == op,
                    onCheckedChange = { if (it) callbacks.onOperatorChange(op) },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        operators.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { role = Role.RadioButton }
                ) {
                    Text(
                        text = stringResource(
                            when (op) {
                                GoalOperator.AT_MOST -> R.string.goal_operator_at_most
                                GoalOperator.AT_LEAST -> R.string.goal_operator_at_least
                            }
                        )
                    )
                }
            }
        }

        StepperRow(
            label = stringResource(uiState.targetUnit.labelRes()),
            valueText = uiState.targetCount.toString(),
            canDecrement = uiState.targetCount > GoalRepository.MIN_TARGET_COUNT,
            canIncrement = uiState.targetCount < GoalRepository.MAX_TARGET_COUNT,
            onDecrement = { callbacks.onTargetCountChange(uiState.targetCount - 1) },
            onIncrement = { callbacks.onTargetCountChange(uiState.targetCount + 1) }
        )

        val allowedUnits = uiState.effectiveAllowedUnits
        if (allowedUnits.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                allowedUnits.forEach { unit ->
                    FilterChip(
                        selected = uiState.targetUnit == unit,
                        onClick = { callbacks.onTargetUnitChange(unit) },
                        label = { Text(text = stringResource(unit.labelRes())) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        uiState.baseline?.let { baseline ->
            val formattedAvg = String.format(locale, "%.1f", baseline.averagePerPeriod)
            val unitWord = stringResource(uiState.targetUnit.lowerLabelRes())
            val baselineRes = if (uiState.period == GoalPeriod.WEEKLY) {
                R.string.goal_editor_baseline_weekly
            } else {
                R.string.goal_editor_baseline_daily
            }
            Text(
                text = stringResource(baselineRes, formattedAvg, unitWord),
                style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TimeBoundSection(
    uiState: GoalEditorUiState,
    onPeriodChange: (GoalPeriod) -> Unit,
    onDurationPresetChange: (GoalDurationPreset) -> Unit,
    onOpenEndDatePicker: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(text = stringResource(R.string.goal_editor_section_timebound))

        val periods = GoalPeriod.entries
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            periods.forEachIndexed { index, period ->
                ToggleButton(
                    checked = uiState.period == period,
                    onCheckedChange = { if (it) onPeriodChange(period) },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        periods.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .semantics { role = Role.RadioButton }
                ) {
                    Text(
                        text = stringResource(
                            when (period) {
                                GoalPeriod.DAILY -> R.string.goal_period_daily
                                GoalPeriod.WEEKLY -> R.string.goal_period_weekly
                            }
                        )
                    )
                }
            }
        }

        Text(
            text = stringResource(R.string.goal_editor_duration_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GoalDurationPreset.entries.forEach { preset ->
                val label = when (preset) {
                    GoalDurationPreset.ONGOING -> stringResource(R.string.goal_duration_ongoing)

                    GoalDurationPreset.FOUR_WEEKS -> stringResource(R.string.goal_duration_4_weeks)

                    GoalDurationPreset.NINETY_DAYS -> stringResource(R.string.goal_duration_90_days)

                    GoalDurationPreset.CUSTOM -> {
                        val end = uiState.endDate
                        if (uiState.durationPreset == GoalDurationPreset.CUSTOM && end != null) {
                            stringResource(
                                R.string.goal_editor_end_date_label,
                                DateTimeFormatting.formatMonthDay(
                                    date = end,
                                    includeYear = end.year != uiState.startDate.year,
                                    locale = locale
                                )
                            )
                        } else {
                            stringResource(R.string.goal_duration_custom)
                        }
                    }
                }
                FilterChip(
                    selected = uiState.durationPreset == preset,
                    onClick = {
                        if (preset == GoalDurationPreset.CUSTOM &&
                            uiState.durationPreset == GoalDurationPreset.CUSTOM
                        ) {
                            onOpenEndDatePicker()
                        } else {
                            onDurationPresetChange(preset)
                        }
                    },
                    label = { Text(text = label) },
                    modifier = Modifier.heightIn(min = 48.dp)
                )
            }
        }
    }
}

@Composable
private fun RelevantDetailsSection(
    uiState: GoalEditorUiState,
    onTitleChange: (String) -> Unit,
    onMotivationNoteChange: (String) -> Unit,
    onPinnedChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(text = stringResource(R.string.goal_editor_section_relevant))

        IncognitoTextInput {
            OutlinedTextField(
                value = uiState.title,
                onValueChange = onTitleChange,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_title_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        IncognitoTextInput {
            OutlinedTextField(
                value = uiState.motivationNote,
                onValueChange = onMotivationNoteChange,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_motivation_label)) },
                placeholder = { Text(text = stringResource(R.string.goal_editor_motivation_placeholder)) },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val canTogglePin = uiState.pinnedToHome || (uiState.canPinMore && uiState.status == GoalStatus.ACTIVE)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SwitchRow(
                label = stringResource(R.string.goal_editor_pin_label),
                checked = uiState.pinnedToHome,
                enabled = canTogglePin,
                onCheckedChange = onPinnedChange
            )
            if (!uiState.canPinMore && !uiState.pinnedToHome) {
                Text(
                    text = stringResource(R.string.goal_editor_pin_limit_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EditLifecycleSection(
    status: GoalStatus,
    isSaving: Boolean,
    onTogglePauseResume: () -> Unit,
    onArchive: () -> Unit,
    onDelete: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onTogglePauseResume,
                enabled = !isSaving,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
            ) {
                Text(
                    text = stringResource(
                        if (status == GoalStatus.PAUSED) {
                            R.string.goal_editor_resume_action
                        } else {
                            R.string.goal_editor_pause_action
                        }
                    )
                )
            }
            if (status != GoalStatus.ARCHIVED) {
                OutlinedButton(
                    onClick = onArchive,
                    enabled = !isSaving,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Text(text = stringResource(R.string.goal_editor_archive_action))
                }
            }
        }
        TextButton(
            onClick = onDelete,
            enabled = !isSaving,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
        ) {
            Text(text = stringResource(R.string.goal_editor_delete_action))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemTypeFilterRow(selected: ItemType?, onSelect: (ItemType?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.goal_editor_item_type_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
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

@Composable
private fun StepperRow(
    label: String,
    valueText: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onDecrement,
                enabled = canDecrement
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_remove),
                    contentDescription = stringResource(R.string.goal_editor_target_decrement_cd)
                )
            }
            Text(
                text = valueText,
                style = MaterialTheme.typography.titleLarge.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurface
            )
            IconButton(
                onClick = onIncrement,
                enabled = canIncrement
            ) {
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = stringResource(R.string.goal_editor_target_increment_cd)
                )
            }
        }
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabled: Boolean = true, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        )
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = label }
        )
    }
}

@Composable
private fun SectionHeading(text: String) {
    MorselSectionHeader(title = text)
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

private fun GoalTargetUnit.labelRes(): Int = when (this) {
    GoalTargetUnit.ENTRIES -> R.string.goal_unit_entries
    GoalTargetUnit.ITEMS -> R.string.goal_unit_items
    GoalTargetUnit.DAYS -> R.string.goal_unit_days
}

private fun GoalTargetUnit.lowerLabelRes(): Int = when (this) {
    GoalTargetUnit.ENTRIES -> R.string.goal_unit_entries_lower
    GoalTargetUnit.ITEMS -> R.string.goal_unit_items_lower
    GoalTargetUnit.DAYS -> R.string.goal_unit_days_lower
}

@PreviewLightDark
@Composable
private fun GoalEditorScreenPreview() {
    MorselTheme(dynamicColor = false) {
        GoalEditorScreen(
            uiState = GoalEditorUiState(
                isEditMode = false,
                startDate = LocalDate.of(2026, 11, 22),
                title = "Eat out at most twice per week"
            ),
            callbacks = GoalEditorCallbacks()
        )
    }
}
