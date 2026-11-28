package fyi.morsel.ui.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexBoxConfig
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.IncognitoTextInput
import fyi.morsel.ui.common.MorselSectionHeader
import fyi.morsel.ui.common.rememberSyncedTextFieldState
import fyi.morsel.ui.theme.tabularNumbers

internal val GoalChipGroupFlexConfig = FlexBoxConfig {
    wrap(FlexWrap.Wrap)
    gap(8.dp)
}

@Composable
internal fun MeasurableTargetSection(uiState: GoalEditorUiState, callbacks: GoalEditorCallbacks) {
    val locale = LocalLocale.current.platformLocale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GoalSectionHeading(text = stringResource(R.string.goal_editor_section_measurable))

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

        GoalStepperRow(
            label = stringResource(uiState.targetUnit.labelRes()),
            valueText = uiState.targetCount.toString(),
            canDecrement = uiState.targetCount > GoalRepository.MIN_TARGET_COUNT,
            canIncrement = uiState.targetCount < GoalRepository.MAX_TARGET_COUNT,
            onDecrement = { callbacks.onTargetCountChange(uiState.targetCount - 1) },
            onIncrement = { callbacks.onTargetCountChange(uiState.targetCount + 1) }
        )

        val allowedUnits = uiState.effectiveAllowedUnits
        if (allowedUnits.size > 1) {
            FlexBox(config = GoalChipGroupFlexConfig) {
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

@Composable
internal fun TimeBoundSection(
    uiState: GoalEditorUiState,
    onPeriodChange: (GoalPeriod) -> Unit,
    onDurationPresetChange: (GoalDurationPreset) -> Unit,
    onOpenEndDatePicker: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GoalSectionHeading(text = stringResource(R.string.goal_editor_section_timebound))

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
        FlexBox(config = GoalChipGroupFlexConfig) {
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
internal fun RelevantDetailsSection(
    uiState: GoalEditorUiState,
    onTitleChange: (String) -> Unit,
    onMotivationNoteChange: (String) -> Unit,
    onPinnedChange: (Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GoalSectionHeading(text = stringResource(R.string.goal_editor_section_relevant))

        val titleState = rememberSyncedTextFieldState(
            text = uiState.title,
            onTextChange = onTitleChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = titleState,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_title_label)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                modifier = Modifier.fillMaxWidth()
            )
        }

        val motivationState = rememberSyncedTextFieldState(
            text = uiState.motivationNote,
            onTextChange = onMotivationNoteChange
        )
        IncognitoTextInput {
            OutlinedTextField(
                state = motivationState,
                shape = MaterialTheme.shapes.medium,
                label = { Text(text = stringResource(R.string.goal_editor_motivation_label)) },
                placeholder = { Text(text = stringResource(R.string.goal_editor_motivation_placeholder)) },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 3),
                modifier = Modifier.fillMaxWidth()
            )
        }

        val canTogglePin = uiState.pinnedToHome || (uiState.canPinMore && uiState.status == GoalStatus.ACTIVE)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            GoalSwitchRow(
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
internal fun EditLifecycleSection(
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

@Composable
internal fun GoalStepperRow(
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
internal fun GoalSwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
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
internal fun GoalSectionHeading(text: String) {
    MorselSectionHeader(title = text)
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
