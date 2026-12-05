package fyi.morsel.ui.goals

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlexBox
import androidx.compose.foundation.layout.FlexJustifyContent
import androidx.compose.foundation.layout.FlexWrap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.Preparation
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalPeriodEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.data.goals.GoalStarterTemplate
import fyi.morsel.data.goals.GoalStarterTemplates
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselEmptyState
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.MorselSectionHeader
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate

@Immutable
data class GoalsCallbacks(
    val onCreateGoal: () -> Unit = {},
    val onCreateFromTemplate: (GoalStarterTemplate) -> Unit = {},
    val onEditGoal: (Long) -> Unit = {},
    val onTogglePinned: (Long, Boolean) -> Unit = { _, _ -> },
    val onTogglePausedSection: () -> Unit = {},
    val onUndoDelete: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onDismissPinLimit: () -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onNavigateBack: () -> Unit = {}
)

@Composable
fun GoalsScreen(uiState: GoalsUiState, callbacks: GoalsCallbacks, modifier: Modifier = Modifier) {
    val snackbarHostState = remember { SnackbarHostState() }
    val deletedMessage = stringResource(R.string.goals_deleted_snackbar)
    val undoLabel = stringResource(R.string.action_undo)
    val pinLimitMessage = stringResource(R.string.goals_pin_limit_snackbar)
    val actionErrorMessage = stringResource(R.string.action_error_generic)

    LaunchedEffect(uiState.pendingUndoDelete?.eventId) {
        val pending = uiState.pendingUndoDelete ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = deletedMessage,
            actionLabel = undoLabel,
            duration = SnackbarDuration.Short
        )
        if (result == SnackbarResult.ActionPerformed) {
            callbacks.onUndoDelete()
        } else {
            callbacks.onDismissUndo(pending.eventId)
        }
    }

    LaunchedEffect(uiState.pinLimitReached) {
        if (!uiState.pinLimitReached) return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = pinLimitMessage,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissPinLimit()
    }

    LaunchedEffect(uiState.actionError) {
        if (!uiState.actionError) return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = actionErrorMessage,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissActionError()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(R.string.goals_title)) },
                navigationIcon = {
                    IconButton(onClick = callbacks.onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_navigate_back)
                        )
                    }
                },
                actions = {
                    if (!uiState.isLoading) {
                        IconButton(onClick = callbacks.onCreateGoal) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = stringResource(R.string.goals_create_cd)
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        when {
            uiState.isLoading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            uiState.loadError -> {
                MorselLoadErrorState(
                    onRetry = callbacks.onRetryLoad,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            uiState.isEmpty -> {
                EmptyGoalsState(
                    onCreateGoal = callbacks.onCreateGoal,
                    onCreateFromTemplate = callbacks.onCreateFromTemplate,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (uiState.activeGoals.isNotEmpty()) {
                        item(key = "active_header") {
                            MorselSectionHeader(
                                title = stringResource(R.string.goals_section_active),
                                modifier = Modifier
                                    .widthIn(max = MaxContentWidth)
                                    .padding(horizontal = MorselSpacing.ExtraSmall)
                            )
                        }
                        items(
                            items = uiState.activeGoals,
                            key = { "active_${it.goal.id}" }
                        ) { evaluation ->
                            GoalProgressCard(
                                evaluation = evaluation,
                                showPinButton = true,
                                onEdit = { callbacks.onEditGoal(evaluation.goal.id) },
                                onTogglePinned = {
                                    callbacks.onTogglePinned(evaluation.goal.id, !evaluation.goal.pinnedToHome)
                                },
                                modifier = Modifier.widthIn(max = MaxContentWidth)
                            )
                        }
                    }

                    if (uiState.pausedAndCompletedGoals.isNotEmpty()) {
                        item(key = "paused_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = MaxContentWidth)
                                    .heightIn(min = 48.dp)
                                    .clickable(onClick = callbacks.onTogglePausedSection)
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.goals_section_paused_completed,
                                        uiState.pausedAndCompletedGoals.size
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Icon(
                                    imageVector = if (uiState.pausedSectionExpanded) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (uiState.pausedSectionExpanded) {
                            items(
                                items = uiState.pausedAndCompletedGoals,
                                key = { "inactive_${it.goal.id}" }
                            ) { evaluation ->
                                GoalProgressCard(
                                    evaluation = evaluation,
                                    showPinButton = false,
                                    onEdit = { callbacks.onEditGoal(evaluation.goal.id) },
                                    onTogglePinned = {},
                                    modifier = Modifier.widthIn(max = MaxContentWidth)
                                )
                            }
                        }
                    }

                    item(key = "bottom_spacer") {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyGoalsState(
    onCreateGoal: () -> Unit,
    onCreateFromTemplate: (GoalStarterTemplate) -> Unit,
    modifier: Modifier = Modifier
) {
    MorselEmptyState(
        title = stringResource(R.string.goals_empty_title),
        body = stringResource(R.string.goals_empty_body),
        modifier = modifier,
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_target),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(48.dp)
            )
        },
        primaryActionLabel = stringResource(R.string.goals_empty_create_cta),
        onPrimaryAction = onCreateGoal,
        extraContent = {
            Text(
                text = stringResource(R.string.goals_empty_templates_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlexBox(
                config = {
                    wrap(FlexWrap.Wrap)
                    justifyContent(FlexJustifyContent.Center)
                    gap(MorselSpacing.Small)
                }
            ) {
                GoalStarterTemplates.ALL.forEach { template ->
                    SuggestionChip(
                        onClick = { onCreateFromTemplate(template) },
                        label = { Text(text = template.label) },
                        modifier = Modifier.heightIn(min = MorselSpacing.TouchTargetMin)
                    )
                }
            }
        }
    )
}

@Composable
private fun GoalProgressCard(
    evaluation: GoalEvaluation,
    showPinButton: Boolean,
    onEdit: () -> Unit,
    onTogglePinned: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val goal = evaluation.goal
    val period = evaluation.currentPeriod
    val progress = (period.actualCount.toFloat() / period.targetCount.coerceAtLeast(1).toFloat())
        .coerceIn(0f, 1f)

    MorselCard(
        onClick = onEdit,
        modifier = modifier,
        containerColor = if (goal.status == GoalStatus.ACTIVE && !evaluation.isCompleted) {
            MaterialTheme.colorScheme.surfaceContainerLow
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MorselSpacing.Small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = goal.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            GoalStatusBadge(
                status = goal.status,
                isCompleted = evaluation.isCompleted,
                periodStatus = period.status
            )
            if (showPinButton) {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onTogglePinned()
                    }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_pin),
                        contentDescription = stringResource(
                            if (goal.pinnedToHome) R.string.goals_unpin_cd else R.string.goals_pin_cd
                        ),
                        tint = if (goal.pinnedToHome) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }

        Text(
            text = formatProgressSummary(evaluation),
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val statusLabel = stringResource(
            goalStatusLabelRes(
                status = goal.status,
                isCompleted = evaluation.isCompleted,
                periodStatus = period.status
            )
        )
        val progressBarCd = stringResource(
            R.string.goals_progress_bar_cd,
            goal.title,
            period.actualCount,
            period.targetCount,
            statusLabel
        )
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .semantics {
                    contentDescription = progressBarCd
                    stateDescription = statusLabel
                },
            color = when (period.status) {
                GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> MaterialTheme.colorScheme.error

                GoalPeriodStatus.MET, GoalPeriodStatus.COMPLETED -> MaterialTheme.colorScheme.primary

                GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.tertiary

                GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.UNLIKELY, GoalPeriodStatus.NO_DATA ->
                    MaterialTheme.colorScheme.secondary
            },
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            strokeCap = StrokeCap.Round
        )

        if (goal.category == GoalCategory.PREPARATION && goal.preparations.isNotEmpty()) {
            val preparationLabels = goal.preparations
                .sortedBy { it.ordinal }
                .map { stringResource(it.labelRes()) }
                .joinToString(", ")
            Text(
                text = stringResource(R.string.goals_counts_preparations, preparationLabels),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (period.untaggedPreparationCount > 0) {
                val untaggedPluralsRes = if (goal.targetUnit == GoalTargetUnit.ITEMS) {
                    R.plurals.goals_untagged_items_count
                } else {
                    R.plurals.goals_untagged_entries_count
                }
                val untaggedLabel = pluralStringResource(
                    untaggedPluralsRes,
                    period.untaggedPreparationCount,
                    period.untaggedPreparationCount
                )
                Text(
                    text = stringResource(R.string.goals_untagged_hint, untaggedLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (evaluation.recentPeriods.isNotEmpty()) {
            GoalHistoryStrip(
                period = goal.period,
                recentPeriods = evaluation.recentPeriods
            )
        }

        goal.motivationNote?.takeIf { it.isNotBlank() }?.let { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.bodySmall.copy(fontStyle = FontStyle.Italic),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun goalStatusLabelRes(status: GoalStatus, isCompleted: Boolean, periodStatus: GoalPeriodStatus): Int = when {
    status == GoalStatus.PAUSED -> R.string.goals_status_paused

    status == GoalStatus.ARCHIVED -> R.string.goals_status_archived

    isCompleted -> R.string.goals_status_completed

    else -> when (periodStatus) {
        GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.NO_DATA -> R.string.goals_status_on_track
        GoalPeriodStatus.AT_LIMIT -> R.string.goals_status_at_limit
        GoalPeriodStatus.OVER_LIMIT -> R.string.goals_status_over_limit
        GoalPeriodStatus.MET -> R.string.goals_status_met
        GoalPeriodStatus.NOT_MET -> R.string.goals_status_not_met
        GoalPeriodStatus.UNLIKELY -> R.string.goals_status_unlikely
        GoalPeriodStatus.COMPLETED -> R.string.goals_status_completed
    }
}

@Composable
private fun GoalStatusBadge(status: GoalStatus, isCompleted: Boolean, periodStatus: GoalPeriodStatus) {
    val labelRes = goalStatusLabelRes(status, isCompleted, periodStatus)
    val containerColor = when {
        status != GoalStatus.ACTIVE -> MaterialTheme.colorScheme.surfaceContainerHigh

        isCompleted || periodStatus == GoalPeriodStatus.MET -> MaterialTheme.colorScheme.primaryContainer

        periodStatus == GoalPeriodStatus.OVER_LIMIT || periodStatus == GoalPeriodStatus.NOT_MET ->
            MaterialTheme.colorScheme.errorContainer

        periodStatus == GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.tertiaryContainer

        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when {
        status != GoalStatus.ACTIVE -> MaterialTheme.colorScheme.onSurfaceVariant

        isCompleted || periodStatus == GoalPeriodStatus.MET -> MaterialTheme.colorScheme.onPrimaryContainer

        periodStatus == GoalPeriodStatus.OVER_LIMIT || periodStatus == GoalPeriodStatus.NOT_MET ->
            MaterialTheme.colorScheme.onErrorContainer

        periodStatus == GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.onTertiaryContainer

        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun GoalHistoryStrip(period: GoalPeriod, recentPeriods: List<GoalPeriodEvaluation>) {
    val completedPeriods = recentPeriods.filter { !it.isCurrentPeriod && it.status != GoalPeriodStatus.NO_DATA }
    val metCount = completedPeriods.count {
        it.status == GoalPeriodStatus.MET || it.status == GoalPeriodStatus.COMPLETED
    }
    val cd = if (completedPeriods.isEmpty()) {
        stringResource(R.string.goals_history_no_completed_cd)
    } else {
        pluralStringResource(
            R.plurals.goals_history_strip_cd,
            completedPeriods.size,
            metCount,
            completedPeriods.size
        )
    }
    val labelRes = if (period == GoalPeriod.WEEKLY) {
        R.string.goals_history_last_4_weeks
    } else {
        R.string.goals_history_last_7_days
    }
    val metColor = MaterialTheme.colorScheme.primary
    val inProgressColor = MaterialTheme.colorScheme.secondary
    val missedColor = MaterialTheme.colorScheme.error
    val neutralColor = MaterialTheme.colorScheme.outlineVariant

    Row(
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = cd },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        recentPeriods.forEach { past ->
            Canvas(modifier = Modifier.size(12.dp)) {
                val radius = size.minDimension / 2f
                when {
                    past.isCurrentPeriod -> {
                        val ringColor = when (past.status) {
                            GoalPeriodStatus.MET -> metColor
                            GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> missedColor
                            else -> inProgressColor
                        }
                        drawCircle(
                            color = ringColor,
                            radius = radius - 1.25.dp.toPx(),
                            style = Stroke(width = 1.75.dp.toPx())
                        )
                        drawCircle(color = ringColor, radius = radius * 0.42f)
                    }

                    past.status == GoalPeriodStatus.MET || past.status == GoalPeriodStatus.COMPLETED -> {
                        drawCircle(color = metColor, radius = radius)
                    }

                    past.status == GoalPeriodStatus.OVER_LIMIT || past.status == GoalPeriodStatus.NOT_MET -> {
                        drawCircle(
                            color = missedColor,
                            radius = radius - 1.5.dp.toPx(),
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }

                    else -> {
                        drawCircle(color = neutralColor, radius = radius * 0.45f)
                    }
                }
            }
        }
    }
}

@Composable
private fun formatProgressSummary(evaluation: GoalEvaluation): String {
    val period = evaluation.currentPeriod
    if (evaluation.isCompleted) {
        return stringResource(R.string.goals_progress_completed, period.actualCount, period.targetCount)
    }
    val goal = evaluation.goal
    return when (goal.period) {
        GoalPeriod.DAILY -> when (goal.operator) {
            GoalOperator.AT_MOST -> stringResource(
                R.string.goals_progress_at_most_day,
                period.actualCount,
                period.targetCount
            )

            GoalOperator.AT_LEAST -> stringResource(
                R.string.goals_progress_at_least_day,
                period.actualCount,
                period.targetCount
            )
        }

        GoalPeriod.WEEKLY -> {
            val daysLeft = pluralStringResource(
                R.plurals.signals_days_count,
                period.remainingDays,
                period.remainingDays
            )
            when (goal.operator) {
                GoalOperator.AT_MOST -> stringResource(
                    R.string.goals_progress_at_most_week,
                    period.actualCount,
                    period.targetCount,
                    daysLeft
                )

                GoalOperator.AT_LEAST -> stringResource(
                    R.string.goals_progress_at_least_week,
                    period.actualCount,
                    period.targetCount,
                    daysLeft
                )
            }
        }
    }
}

@MorselPreviewLightDark
@Composable
private fun GoalsScreenPopulatedPreview() {
    val today = LocalDate.of(2026, 11, 22)
    val now = Instant.parse("2026-11-22T12:00:00Z")
    val sampleGoal = Goal(
        id = 1L,
        uuid = "00000000-0000-4000-b000-000000000001",
        title = "Eat out at most twice per week",
        motivationNote = "Cook more at home on weeknights",
        category = GoalCategory.PREPARATION,
        operator = GoalOperator.AT_MOST,
        targetCount = 2,
        targetUnit = GoalTargetUnit.ENTRIES,
        period = GoalPeriod.WEEKLY,
        preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
        startDate = today.minusWeeks(3),
        pinnedToHome = true,
        createdAt = now,
        updatedAt = now
    )
    val currentPeriod = GoalPeriodEvaluation(
        periodStart = today,
        periodEnd = today.plusDays(6),
        actualCount = 1,
        targetCount = 2,
        remainingDays = 4,
        isCurrentPeriod = true,
        status = GoalPeriodStatus.ON_TRACK,
        untaggedPreparationCount = 1
    )
    val evaluation = GoalEvaluation(
        goal = sampleGoal,
        isCompleted = false,
        currentPeriod = currentPeriod,
        recentPeriods = listOf(
            currentPeriod.copy(isCurrentPeriod = false, status = GoalPeriodStatus.MET),
            currentPeriod.copy(isCurrentPeriod = false, status = GoalPeriodStatus.NOT_MET),
            currentPeriod.copy(isCurrentPeriod = false, status = GoalPeriodStatus.MET),
            currentPeriod
        )
    )
    GoalsScreen(
        uiState = GoalsUiState(isLoading = false, activeGoals = listOf(evaluation)),
        callbacks = GoalsCallbacks()
    )
}
