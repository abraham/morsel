package fyi.morsel.ui.plan

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexAlignItems
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.SuggestionChip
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryScheduleCalculator
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.ui.balance.LiveMealBalancePreview
import fyi.morsel.ui.balance.findParsedItem
import fyi.morsel.ui.balance.rememberMealBalanceOutputTransformation
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.FoodAutocompletePanel
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.countPluralsRes
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.theme.MorselTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.WeekFields
import java.util.Locale

@Immutable
data class PlanMealCallbacks(
    val onQuickInputChange: (String) -> Unit = {},
    val onApplyQuickInput: () -> Unit = {},
    val onItemFocused: (Int) -> Unit = {},
    val onItemFocusLost: (Int) -> Unit = {},
    val onSelectAutocompleteSuggestion: (Int, FoodAutocompleteSuggestion) -> Unit = { _, _ -> },
    val onItemTypeChange: (Int, ItemType) -> Unit = { _, _ -> },
    val onItemDescriptionChange: (Int, String) -> Unit = { _, _ -> },
    val onAddItem: () -> Unit = {},
    val onRemoveItem: (Int) -> Unit = {},
    val onSelectRecentSuggestion: (RecentMealSuggestion) -> Unit = {},
    val onSlotChange: (EntrySlot) -> Unit = {},
    val onTimeChange: (LocalTime?) -> Unit = {},
    val onScheduleModeChange: (PlanScheduleMode) -> Unit = {},
    val onStartDateChange: (LocalDate) -> Unit = {},
    val onDayCountChange: (Int) -> Unit = {},
    val onSelectTodayPreset: () -> Unit = {},
    val onSelectTomorrowPreset: () -> Unit = {},
    val onSelectNextDaysPreset: (Int) -> Unit = {},
    val onToggleWeekday: (DayOfWeek) -> Unit = {},
    val onSelectMonFriPreset: () -> Unit = {},
    val onWeekCountChange: (Int) -> Unit = {},
    val onSave: () -> Unit = {},
    val onDelete: () -> Unit = {},
    val onNavigateBack: () -> Unit = {},
    val onPlanNextWeek: (() -> Unit)? = null,
    val onParseWithGemma: () -> Unit = {},
    val onCancelGemmaParse: () -> Unit = {}
)

@Composable
fun PlanMealScreen(uiState: PlanMealUiState, callbacks: PlanMealCallbacks, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val is24Hour = remember(context) { DateFormat.is24HourFormat(context) }

    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var showDatePicker by rememberSaveable { mutableStateOf(false) }
    var showTimePicker by rememberSaveable { mutableStateOf(false) }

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

    val saveButtonText = if (!uiState.isEditMode && uiState.saveCount > 1) {
        stringResource(R.string.plan_meal_save_count, uiState.saveCount)
    } else {
        stringResource(R.string.action_save)
    }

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
                            if (uiState.isEditMode) R.string.plan_meal_title_edit else R.string.plan_meal_title_new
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
                                contentDescription = stringResource(R.string.plan_meal_delete_cd)
                            )
                        }
                    }
                    TextButton(
                        onClick = callbacks.onSave,
                        enabled = uiState.canSave
                    ) {
                        Text(text = saveButtonText)
                    }
                }
            )
        }
    ) { innerPadding ->
        if (uiState.isLoading) {
            Box(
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
                    .wrapContentWidth()
                    .widthIn(max = MaxContentWidth)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                uiState.actionError?.let { error ->
                    MorselErrorBanner(
                        message = stringResource(
                            when (error) {
                                PlanMealActionError.SaveFailed -> R.string.plan_meal_save_error
                                PlanMealActionError.DeleteFailed -> R.string.plan_meal_delete_error
                            }
                        )
                    )
                }

                if (!uiState.isEditMode) {
                    callbacks.onPlanNextWeek?.let { planNextWeek ->
                        AssistChip(
                            onClick = planNextWeek,
                            label = { Text(text = stringResource(R.string.plan_meal_open_week_planner)) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(R.drawable.ic_calendar_plan),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        )
                    }
                    QuickInputSection(
                        text = uiState.quickInputText,
                        parsed = uiState.parsedQuickInput,
                        applied = uiState.quickInputApplied,
                        showParseWithGemmaChip = uiState.showParseWithGemmaChip,
                        isParsingWithGemma = uiState.isParsingWithGemma,
                        gemmaParseError = uiState.gemmaParseError,
                        today = uiState.today,
                        locale = locale,
                        enabled = !uiState.isSaving,
                        onTextChange = callbacks.onQuickInputChange,
                        onApply = callbacks.onApplyQuickInput,
                        onParseWithGemma = callbacks.onParseWithGemma,
                        onCancelGemmaParse = callbacks.onCancelGemmaParse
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
                    val content: @Composable () -> Unit = {
                        PlannedItemFields(
                            item = item,
                            itemIndex = index,
                            showHeader = !uiState.isSingleItem,
                            canRemove = !uiState.isSingleItem && !uiState.isSaving,
                            isSaving = uiState.isSaving,
                            autocompleteSuggestions = if (uiState.autocompleteItemIndex == index) {
                                uiState.autocompleteSuggestions
                            } else {
                                emptyList()
                            },
                            onFocused = { callbacks.onItemFocused(index) },
                            onFocusLost = { callbacks.onItemFocusLost(index) },
                            onSelectAutocomplete = { suggestion ->
                                callbacks.onSelectAutocompleteSuggestion(index, suggestion)
                            },
                            onItemTypeChange = { type -> callbacks.onItemTypeChange(index, type) },
                            onDescriptionChange = { text -> callbacks.onItemDescriptionChange(index, text) },
                            onRemoveItem = { callbacks.onRemoveItem(index) },
                            parsedBalance = parsedBalance
                        )
                    }
                    if (uiState.isSingleItem) {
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

                if (uiState.recentSuggestions.isNotEmpty()) {
                    RecentSuggestionsSection(
                        suggestions = uiState.recentSuggestions,
                        enabled = !uiState.isSaving,
                        onSelect = callbacks.onSelectRecentSuggestion
                    )
                }

                PlannedSlotSelector(
                    selectedSlot = uiState.slot,
                    enabled = !uiState.isSaving,
                    onSelectSlot = callbacks.onSlotChange
                )

                PlannedTimeSection(
                    effectiveTime = uiState.effectiveTime,
                    isCustom = uiState.customTime != null,
                    is24Hour = is24Hour,
                    locale = locale,
                    enabled = !uiState.isSaving,
                    onOpenTimePicker = { showTimePicker = true },
                    onResetTime = { callbacks.onTimeChange(null) }
                )

                if (uiState.isEditMode) {
                    EditSingleDateSection(
                        date = uiState.startDate,
                        today = uiState.today,
                        locale = locale,
                        enabled = !uiState.isSaving,
                        onOpenDatePicker = { showDatePicker = true }
                    )
                } else {
                    WhenScheduleSection(
                        uiState = uiState,
                        locale = locale,
                        onModeChange = callbacks.onScheduleModeChange,
                        onOpenDatePicker = { showDatePicker = true },
                        onDayCountChange = callbacks.onDayCountChange,
                        onSelectTodayPreset = callbacks.onSelectTodayPreset,
                        onSelectTomorrowPreset = callbacks.onSelectTomorrowPreset,
                        onSelectNextDaysPreset = callbacks.onSelectNextDaysPreset,
                        onToggleWeekday = callbacks.onToggleWeekday,
                        onSelectMonFriPreset = callbacks.onSelectMonFriPreset,
                        onWeekCountChange = callbacks.onWeekCountChange
                    )

                    SchedulePreviewBanner(
                        slot = uiState.slot,
                        resolvedDates = uiState.resolvedDates,
                        today = uiState.today,
                        locale = locale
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
                        callbacks.onNavigateBack()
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
        val minDateMillis = if (uiState.isEditMode) {
            null
        } else {
            DateTimeFormatting.toDatePickerUtcMillis(uiState.today)
        }
        val selectableDates = remember(minDateMillis) {
            if (minDateMillis == null) {
                object : SelectableDates {}
            } else {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis >= minDateMillis
                }
            }
        }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = DateTimeFormatting.toDatePickerUtcMillis(uiState.startDate),
            selectableDates = selectableDates
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            callbacks.onStartDateChange(DateTimeFormatting.fromDatePickerUtcMillis(millis))
                        }
                        showDatePicker = false
                    },
                    enabled = datePickerState.selectedDateMillis != null
                ) {
                    Text(text = stringResource(R.string.action_confirm))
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

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = uiState.effectiveTime.hour,
            initialMinute = uiState.effectiveTime.minute,
            is24Hour = is24Hour
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text(text = stringResource(R.string.plan_meal_time_picker_title)) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        callbacks.onTimeChange(LocalTime.of(timePickerState.hour, timePickerState.minute))
                        showTimePicker = false
                    }
                ) {
                    Text(text = stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun QuickInputSection(
    text: String,
    parsed: ParsedMealPlanDraft?,
    applied: Boolean,
    showParseWithGemmaChip: Boolean,
    isParsingWithGemma: Boolean,
    gemmaParseError: Boolean,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onTextChange: (String) -> Unit,
    onApply: () -> Unit,
    onParseWithGemma: () -> Unit,
    onCancelGemmaParse: () -> Unit
) {
    val canApply = enabled && !isParsingWithGemma && text.isNotBlank() && parsed != null &&
        (parsed.confidence != ParseConfidence.LOW || parsed.items.isNotEmpty())

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val quickInputState = rememberSyncedTextFieldState(
            text = text,
            onTextChange = onTextChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = quickInputState,
                enabled = enabled && !isParsingWithGemma,
                label = { Text(text = stringResource(R.string.plan_meal_quick_input_label)) },
                placeholder = { Text(text = stringResource(R.string.plan_meal_quick_input_placeholder)) },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done
                ),
                onKeyboardAction = { if (canApply) onApply() },
                trailingIcon = {
                    if (text.isNotBlank() && !isParsingWithGemma) {
                        IconButton(
                            onClick = onApply,
                            enabled = canApply
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = stringResource(R.string.plan_meal_quick_input_apply_cd)
                            )
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (isParsingWithGemma) {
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
                    text = stringResource(R.string.plan_meal_parsing_with_gemma),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
                TextButton(
                    onClick = onCancelGemmaParse,
                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                ) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        } else if (applied) {
            Text(
                text = stringResource(R.string.plan_meal_quick_input_applied),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        } else if (parsed != null && parsed.confidence != ParseConfidence.LOW) {
            val summaryText = formatQuickInputPreview(parsed, today, locale)
            if (summaryText != null) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        if (showParseWithGemmaChip) {
            AssistChip(
                onClick = onParseWithGemma,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_parse_with_gemma)) },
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

        if (gemmaParseError) {
            Text(
                text = stringResource(R.string.plan_meal_gemma_parse_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
    }
}

@Composable
private fun formatQuickInputPreview(parsed: ParsedMealPlanDraft, today: LocalDate, locale: Locale): String? {
    val slotLabel = parsed.slot?.let { stringResource(it.labelRes()) }
    val dates = parsed.schedule?.let(PlannedEntryScheduleCalculator::resolveDates).orEmpty()
    val dateSummary = when {
        dates.isEmpty() -> null

        dates.size == 1 -> formatShortDate(dates.first(), today, locale)

        else -> {
            val start = formatShortDate(dates.first(), today, locale)
            val end = formatShortDate(dates.last(), today, locale)
            "$start – $end (${dates.size})"
        }
    }
    return when {
        slotLabel != null && dateSummary != null ->
            stringResource(R.string.plan_meal_quick_input_parsed, slotLabel, dateSummary)

        slotLabel != null -> slotLabel

        dateSummary != null -> dateSummary

        else -> null
    }
}

@Composable
private fun PlannedItemFields(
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
private fun RecentSuggestionsSection(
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
                SuggestionChip(
                    onClick = { onSelect(suggestion) },
                    enabled = enabled,
                    label = {
                        Text(
                            text = suggestion.description,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp)
                        )
                    },
                    icon = {
                        Icon(
                            painter = painterResource(
                                if (suggestion.type == ItemType.DRINK) R.drawable.ic_drink else R.drawable.ic_food
                            ),
                            contentDescription = null,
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
private fun PlannedSlotSelector(selectedSlot: EntrySlot, enabled: Boolean, onSelectSlot: (EntrySlot) -> Unit) {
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
private fun PlannedTimeSection(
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

@Composable
private fun EditSingleDateSection(
    date: LocalDate,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit
) {
    val label = formatDateWithWeekday(date, today, locale)
    val dateCd = stringResource(R.string.plan_meal_date_cd, label)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_date_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        AssistChip(
            onClick = onOpenDatePicker,
            enabled = enabled,
            label = { Text(text = label) },
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_calendar_plan),
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = dateCd }
        )
    }
}

@Composable
private fun WhenScheduleSection(
    uiState: PlanMealUiState,
    locale: Locale,
    onModeChange: (PlanScheduleMode) -> Unit,
    onOpenDatePicker: () -> Unit,
    onDayCountChange: (Int) -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit,
    onSelectNextDaysPreset: (Int) -> Unit,
    onToggleWeekday: (DayOfWeek) -> Unit,
    onSelectMonFriPreset: () -> Unit,
    onWeekCountChange: (Int) -> Unit
) {
    val enabled = !uiState.isSaving

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            text = stringResource(R.string.plan_meal_when_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
        ) {
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.SPAN,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.SPAN) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_span),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.WEEKDAYS,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.WEEKDAYS) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_weekdays),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ToggleButton(
                checked = uiState.scheduleMode == PlanScheduleMode.SINGLE_DAY,
                onCheckedChange = { if (it) onModeChange(PlanScheduleMode.SINGLE_DAY) },
                enabled = enabled,
                shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { role = Role.RadioButton }
            ) {
                Text(
                    text = stringResource(R.string.plan_meal_mode_single_day),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        when (uiState.scheduleMode) {
            PlanScheduleMode.SPAN -> SpanScheduleControls(
                startDate = uiState.startDate,
                dayCount = uiState.dayCount,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onDayCountChange = onDayCountChange,
                onSelectTodayPreset = onSelectTodayPreset,
                onSelectTomorrowPreset = onSelectTomorrowPreset,
                onSelectNextDaysPreset = onSelectNextDaysPreset
            )

            PlanScheduleMode.WEEKDAYS -> WeekdaysScheduleControls(
                startDate = uiState.startDate,
                selectedWeekdays = uiState.selectedWeekdays,
                weekCount = uiState.weekCount,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onToggleWeekday = onToggleWeekday,
                onSelectMonFriPreset = onSelectMonFriPreset,
                onWeekCountChange = onWeekCountChange
            )

            PlanScheduleMode.SINGLE_DAY -> SingleDayScheduleControls(
                date = uiState.startDate,
                today = uiState.today,
                locale = locale,
                enabled = enabled,
                onOpenDatePicker = onOpenDatePicker,
                onSelectTodayPreset = onSelectTodayPreset,
                onSelectTomorrowPreset = onSelectTomorrowPreset
            )
        }
    }
}

@Composable
private fun SpanScheduleControls(
    startDate: LocalDate,
    dayCount: Int,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onDayCountChange: (Int) -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit,
    onSelectNextDaysPreset: (Int) -> Unit
) {
    val tomorrow = today.plusDays(1)
    val decrementCd = stringResource(R.string.plan_meal_days_decrement_cd)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            FilterChip(
                selected = dayCount == 1 && startDate == today,
                onClick = onSelectTodayPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_today)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 1 && startDate == tomorrow,
                onClick = onSelectTomorrowPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_tomorrow)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 3,
                onClick = { onSelectNextDaysPreset(3) },
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_next_3_days)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            FilterChip(
                selected = dayCount == 7,
                onClick = { onSelectNextDaysPreset(7) },
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_next_7_days)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
        }

        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                alignItems(FlexAlignItems.Center)
                rowGap(8.dp)
                columnGap(16.dp)
            }
        ) {
            val startLabel = formatDateWithWeekday(startDate, today, locale)
            val startCd = stringResource(R.string.plan_meal_date_cd, startLabel)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.plan_meal_start_date_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AssistChip(
                    onClick = onOpenDatePicker,
                    enabled = enabled,
                    label = { Text(text = startLabel) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_calendar_plan),
                            contentDescription = null,
                            modifier = Modifier.size(AssistChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = startCd }
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.plan_meal_days_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = { onDayCountChange(dayCount - 1) },
                        enabled = enabled && dayCount > 1,
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = decrementCd }
                    ) {
                        Text(
                            text = "−",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                    Text(
                        text = dayCount.toString(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .widthIn(min = 28.dp)
                            .wrapContentWidth(Alignment.CenterHorizontally)
                    )
                    FilledTonalIconButton(
                        onClick = { onDayCountChange(dayCount + 1) },
                        enabled = enabled && dayCount < PlannedEntryScheduleCalculator.MAX_BATCH_DATES,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = stringResource(R.string.plan_meal_days_increment_cd)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekdaysScheduleControls(
    startDate: LocalDate,
    selectedWeekdays: Set<DayOfWeek>,
    weekCount: Int,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onToggleWeekday: (DayOfWeek) -> Unit,
    onSelectMonFriPreset: () -> Unit,
    onWeekCountChange: (Int) -> Unit
) {
    val firstDayOfWeek = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val orderedDays = remember(firstDayOfWeek) { DateTimeFormatting.orderedDaysOfWeek(firstDayOfWeek) }
    val weekOptions = listOf(1, 2, 4)

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                gap(4.dp)
            }
        ) {
            orderedDays.forEach { day ->
                val isSelected = day in selectedWeekdays
                val fullDayName = DateTimeFormatting.formatFullWeekday(day, locale)
                val narrowDayLabel = DateTimeFormatting.formatNarrowWeekday(day, locale)
                Surface(
                    onClick = { onToggleWeekday(day) },
                    enabled = enabled,
                    shape = CircleShape,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    border = if (isSelected) {
                        null
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .semantics {
                            role = Role.Checkbox
                            selected = isSelected
                            contentDescription = fullDayName
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = narrowDayLabel,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                }
            }
        }

        FlexBox(
            config = {
                wrap(FlexWrap.Wrap)
                alignItems(FlexAlignItems.Center)
                rowGap(4.dp)
                columnGap(8.dp)
            }
        ) {
            FilterChip(
                selected = selectedWeekdays == PlanMealUiState.DEFAULT_WEEKDAYS,
                onClick = onSelectMonFriPreset,
                enabled = enabled,
                label = { Text(text = stringResource(R.string.plan_meal_preset_mon_fri)) },
                modifier = Modifier.defaultMinSize(minHeight = 48.dp)
            )
            val startLabel = formatDateWithWeekday(startDate, today, locale)
            val startCd = stringResource(R.string.plan_meal_date_cd, startLabel)
            AssistChip(
                onClick = onOpenDatePicker,
                enabled = enabled,
                label = { Text(text = startLabel) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_calendar_plan),
                        contentDescription = null,
                        modifier = Modifier.size(AssistChipDefaults.IconSize)
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics { contentDescription = startCd }
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(R.string.plan_meal_duration_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
            ) {
                weekOptions.forEachIndexed { index, count ->
                    val shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        weekOptions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    }
                    ToggleButton(
                        checked = weekCount == count,
                        onCheckedChange = { if (it) onWeekCountChange(count) },
                        enabled = enabled,
                        shapes = shapes,
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .semantics { role = Role.RadioButton }
                    ) {
                        Text(
                            text = pluralStringResource(R.plurals.plan_meal_weeks_option, count, count),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SingleDayScheduleControls(
    date: LocalDate,
    today: LocalDate,
    locale: Locale,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onSelectTodayPreset: () -> Unit,
    onSelectTomorrowPreset: () -> Unit
) {
    val tomorrow = today.plusDays(1)
    val label = formatDateWithWeekday(date, today, locale)
    val dateCd = stringResource(R.string.plan_meal_date_cd, label)
    FlexBox(
        config = {
            wrap(FlexWrap.Wrap)
            rowGap(4.dp)
            columnGap(8.dp)
        }
    ) {
        FilterChip(
            selected = date == today,
            onClick = onSelectTodayPreset,
            enabled = enabled,
            label = { Text(text = stringResource(R.string.plan_meal_preset_today)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        )
        FilterChip(
            selected = date == tomorrow,
            onClick = onSelectTomorrowPreset,
            enabled = enabled,
            label = { Text(text = stringResource(R.string.plan_meal_preset_tomorrow)) },
            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
        )
        AssistChip(
            onClick = onOpenDatePicker,
            enabled = enabled,
            label = { Text(text = label) },
            leadingIcon = {
                Icon(
                    painter = painterResource(R.drawable.ic_calendar_plan),
                    contentDescription = null,
                    modifier = Modifier.size(AssistChipDefaults.IconSize)
                )
            },
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = dateCd }
        )
    }
}

@Composable
private fun SchedulePreviewBanner(slot: EntrySlot, resolvedDates: List<LocalDate>, today: LocalDate, locale: Locale) {
    val previewText = when {
        resolvedDates.isEmpty() -> stringResource(R.string.plan_meal_preview_select_days)

        resolvedDates.size == 1 -> {
            val slotCount = pluralStringResource(slot.countPluralsRes(), 1, 1)
            stringResource(
                R.string.plan_meal_preview_single_date,
                slotCount,
                formatShortDate(resolvedDates.first(), today, locale)
            )
        }

        else -> {
            val count = resolvedDates.size
            val slotCount = pluralStringResource(slot.countPluralsRes(), count, count)
            stringResource(
                R.string.plan_meal_preview_date_range,
                slotCount,
                formatShortDate(resolvedDates.first(), today, locale),
                formatShortDate(resolvedDates.last(), today, locale)
            )
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = previewText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
    }
}

private fun formatShortDate(date: LocalDate, today: LocalDate, locale: Locale): String =
    DateTimeFormatting.formatMonthDay(date, includeYear = date.year != today.year, locale = locale)

private fun formatDateWithWeekday(date: LocalDate, today: LocalDate, locale: Locale): String =
    DateTimeFormatting.formatDay(date, includeYear = date.year != today.year, locale = locale)

@PreviewLightDark
@Composable
private fun PlanMealScreenPreview() {
    val today = LocalDate.of(2026, 11, 22)
    MorselTheme(dynamicColor = false) {
        PlanMealScreen(
            uiState = PlanMealUiState(
                today = today,
                items = listOf(
                    PlanMealItemUiState(
                        localId = 1L,
                        itemType = ItemType.FOOD,
                        description = "Granola, frozen blueberries, and greek yogurt"
                    )
                ),
                recentSuggestions = listOf(
                    RecentMealSuggestion("Avocado toast", ItemType.FOOD, EntrySlot.BREAKFAST),
                    RecentMealSuggestion("Ramen", ItemType.FOOD, EntrySlot.LUNCH)
                ),
                slot = EntrySlot.BREAKFAST,
                scheduleMode = PlanScheduleMode.SPAN,
                startDate = today,
                dayCount = 7,
                resolvedDates = List(7) { today.plusDays(it.toLong()) }
            ),
            callbacks = PlanMealCallbacks()
        )
    }
}
