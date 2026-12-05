package fyi.morsel.ui.plan

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.ui.balance.LiveMealBalancePreview
import fyi.morsel.ui.balance.findParsedItem
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime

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
    val onCancelGemmaParse: () -> Unit = {},
    val onRetryLoad: () -> Unit = {}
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
                            enabled = !uiState.isSaving && !uiState.isLoading && !uiState.loadError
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
                    PlanMealQuickInputSection(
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

@MorselPreviewLightDark
@Composable
private fun PlanMealScreenPreview() {
    val today = LocalDate.of(2026, 11, 22)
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
