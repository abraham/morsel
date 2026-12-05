package fyi.morsel.ui.goals

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.LocalDate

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
    val onRetryLoad: () -> Unit = {},
    val onNavigateBack: () -> Unit = {}
)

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

        if (uiState.loadError) {
            MorselLoadErrorState(
                onRetry = callbacks.onRetryLoad,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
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
                    GoalQuickInputSection(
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

@MorselPreviewLightDark
@Composable
private fun GoalEditorScreenPreview() {
    GoalEditorScreen(
        uiState = GoalEditorUiState(
            isEditMode = false,
            startDate = LocalDate.of(2026, 11, 22),
            title = "Eat out at most twice per week"
        ),
        callbacks = GoalEditorCallbacks()
    )
}
