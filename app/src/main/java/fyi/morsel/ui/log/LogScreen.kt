package fyi.morsel.ui.log

import androidx.activity.compose.BackHandler
import androidx.compose.animation.DeferredAnimatedContent
import androidx.compose.animation.MutableContentTransform
import androidx.compose.animation.core.DeferredTransitionState
import androidx.compose.animation.core.rememberDeferredTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.ImageLoader
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalPeriodStatus
import fyi.morsel.ui.balance.DayBalanceBottomSheet
import fyi.morsel.ui.balance.HealthyEatingPlateAboutSheet
import fyi.morsel.ui.balance.SlotBalanceBottomSheet
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselFloatingTab
import fyi.morsel.ui.common.MorselFloatingToolbar
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreview
import fyi.morsel.ui.theme.MorselPreviewLightDark
import fyi.morsel.ui.theme.tabularNumbers
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.distinctUntilChanged

const val CALENDAR_VIEWPORT_TEST_TAG = "calendar_viewport"

@Immutable
data class LogCallbacks(
    val onAddFood: () -> Unit = {},
    val onAddDrink: () -> Unit = {},
    val onFilterChange: (ItemType?) -> Unit = {},
    val onZoomLevelChange: (CalendarZoomLevel, LocalDate?, Float) -> Unit = { _, _, _ -> },
    val onAnchorDateChange: (LocalDate) -> Unit = {},
    val onOpenDateInDayView: (LocalDate) -> Unit = {},
    val onJumpToToday: (isTodayVisible: Boolean) -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onEntryClick: (Long) -> Unit = {},
    val onAddItemToEntry: (Long) -> Unit = {},
    val onDeleteEntry: (Long) -> Unit = {},
    val pendingPhotoStates: Map<String, PendingPhotoUiStatus> = emptyMap(),
    val onDownloadPendingPhoto: ((String) -> Unit)? = null,
    val onUndoDelete: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onPlanMeal: (() -> Unit)? = null,
    val onPlanNextWeek: (() -> Unit)? = null,
    val onPlanWeek: ((LocalDate) -> Unit)? = null,
    val onOpenShoppingList: (() -> Unit)? = null,
    val onOpenGoal: ((Long) -> Unit)? = null,
    val onPlanMealForDate: ((LocalDate) -> Unit)? = null,
    val onLogPlannedEntry: (Long) -> Unit = {},
    val onLogPlannedWithPhoto: (PlannedEntry) -> Unit = {},
    val onEditPlannedEntry: (Long) -> Unit = {},
    val onSkipPlannedEntry: (Long) -> Unit = {},
    val onDeletePlannedEntry: (Long) -> Unit = {},
    val onUndoPlanAction: () -> Unit = {},
    val onDismissPlanUndo: (Long) -> Unit = {},
    val onUndoGoalDelete: () -> Unit = {},
    val onDismissGoalUndo: (Long) -> Unit = {},
    val onApplyBalanceSpanOverride: (
        isPlanned: Boolean,
        item: ParsedItemBalance,
        startIndex: Int,
        endIndex: Int,
        phrase: String,
        categories: List<PlateCategory>,
        rememberForPhrase: Boolean
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    val onResetBalanceItemOverride: (isPlanned: Boolean, itemId: Long) -> Unit = { _, _ -> },
    val onAnalyzeSlotBalanceWithGemma: (isPlanned: Boolean, items: List<ParsedItemBalance>) -> Unit = { _, _ -> },
    val onCancelGemmaBalanceAnalysis: () -> Unit = {},
    val onClearGemmaBalanceError: () -> Unit = {}
)

@Composable
fun LogScreen(
    uiState: LogUiState,
    zoneId: ZoneId,
    imageLoader: ImageLoader?,
    callbacks: LogCallbacks,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val mealDeletedMessage = stringResource(R.string.snackbar_meal_deleted)
    val drinkDeletedMessage = stringResource(R.string.snackbar_drink_deleted)
    val entryDeletedMessage = stringResource(R.string.snackbar_entry_deleted)
    val plannedMealRemovedMessage = stringResource(R.string.snackbar_planned_meal_removed)
    val plannedMealLoggedMessage = stringResource(R.string.snackbar_planned_meal_logged)
    val plannedMealSkippedMessage = stringResource(R.string.snackbar_planned_meal_skipped)
    val goalDeletedMessage = stringResource(R.string.goals_deleted_snackbar)
    val undoLabel = stringResource(R.string.action_undo)
    val openLogMenuCd = stringResource(R.string.action_log_menu_open_cd)
    val closeLogMenuCd = stringResource(R.string.action_log_menu_close_cd)
    var fabMenuExpanded by rememberSaveable { mutableStateOf(false) }
    var actionSheetPlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var balanceSheetDayIso by rememberSaveable { mutableStateOf<String?>(null) }
    var balanceSheetEntryId by rememberSaveable { mutableStateOf<Long?>(null) }
    var balanceSheetPlanId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showHealthyPlateAbout by rememberSaveable { mutableStateOf(false) }

    val dayListState = rememberLazyListState()
    val weekListState = rememberLazyListState()
    val monthListState = rememberLazyListState()
    val pinchState = rememberCalendarPinchState()
    var hasScrolledToInitialToday by rememberSaveable { mutableStateOf(false) }

    val activeListState = when (uiState.zoomLevel) {
        CalendarZoomLevel.DAY -> dayListState
        CalendarZoomLevel.WEEK -> weekListState
        CalendarZoomLevel.MONTH -> monthListState
    }

    val isFirstRunEmpty = !uiState.isLoading && !uiState.hasAnyItems && uiState.selectedFilter == null
    val hasVisibleCalendarContent = when (uiState.zoomLevel) {
        CalendarZoomLevel.DAY -> uiState.daySections.isNotEmpty()
        CalendarZoomLevel.WEEK -> uiState.weekSections.isNotEmpty()
        CalendarZoomLevel.MONTH -> uiState.monthSections.isNotEmpty()
    }

    val visibleYearMonth by remember(
        uiState.zoomLevel,
        uiState.daySections,
        uiState.weekSections,
        uiState.monthSections,
        uiState.today
    ) {
        computedStateOf {
            YearMonth.from(resolveDateAtIndex(uiState, activeListState.firstVisibleItemIndex) ?: uiState.today)
        }
    }

    val isTodayVisible by remember(
        uiState.zoomLevel,
        uiState.daySections,
        uiState.weekSections,
        uiState.monthSections,
        uiState.today
    ) {
        computedStateOf {
            val visibleItems = activeListState.layoutInfo.visibleItemsInfo
            when (uiState.zoomLevel) {
                CalendarZoomLevel.DAY -> visibleItems.any { item ->
                    uiState.daySections.getOrNull(item.index)?.isToday == true
                }

                CalendarZoomLevel.WEEK -> visibleItems.any { item ->
                    uiState.weekSections.getOrNull(item.index)?.isCurrentWeek == true
                }

                CalendarZoomLevel.MONTH -> {
                    val currentMonth = YearMonth.from(uiState.today)
                    visibleItems.any { item ->
                        uiState.monthSections.getOrNull(item.index)?.yearMonth == currentMonth
                    }
                }
            }
        }
    }

    LaunchedEffect(uiState.isLoading, uiState.daySections, uiState.today) {
        if (!hasScrolledToInitialToday && !uiState.isLoading && uiState.daySections.isNotEmpty()) {
            hasScrolledToInitialToday = true
            val todayIndex = CalendarProjector.findDayTargetIndex(uiState.daySections, uiState.today)
            if (todayIndex > 0) {
                dayListState.scrollToItem(todayIndex)
            }
        }
    }

    LaunchedEffect(uiState.zoomLevel, uiState.daySections, uiState.weekSections, uiState.monthSections) {
        snapshotFlow { activeListState.firstVisibleItemIndex }
            .distinctUntilChanged()
            .collect { index ->
                resolveDateAtIndex(uiState, index)?.let(callbacks.onAnchorDateChange)
            }
    }

    LaunchedEffect(uiState.scrollCommand?.id) {
        val command = uiState.scrollCommand ?: return@LaunchedEffect
        val targetListState = when (command.level) {
            CalendarZoomLevel.DAY -> dayListState
            CalendarZoomLevel.WEEK -> weekListState
            CalendarZoomLevel.MONTH -> monthListState
        }
        val targetIndex = when (command.level) {
            CalendarZoomLevel.DAY -> CalendarProjector.findDayTargetIndex(uiState.daySections, command.targetDate)
            CalendarZoomLevel.WEEK -> CalendarProjector.findWeekTargetIndex(uiState.weekSections, command.targetDate)
            CalendarZoomLevel.MONTH -> CalendarProjector.findMonthTargetIndex(uiState.monthSections, command.targetDate)
        }
        val viewportHeight = targetListState.layoutInfo.viewportSize.height
        val scrollOffset = if (command.focalFraction > 0f && viewportHeight > 0) {
            -(command.focalFraction * viewportHeight).toInt().coerceAtLeast(0)
        } else {
            0
        }
        if (command.animate && !context.isReducedMotionEnabled()) {
            targetListState.animateScrollToItem(index = targetIndex, scrollOffset = scrollOffset)
        } else {
            targetListState.scrollToItem(index = targetIndex, scrollOffset = scrollOffset)
        }
    }

    BackHandler(enabled = fabMenuExpanded) {
        fabMenuExpanded = false
    }

    LaunchedEffect(uiState.pendingUndo?.eventId) {
        val pending = uiState.pendingUndo ?: return@LaunchedEffect
        val singleItem = pending.entry.items.singleOrNull()
        val message = when {
            pending.entry.slot == null && singleItem != null -> when (singleItem.type) {
                ItemType.FOOD -> mealDeletedMessage
                ItemType.DRINK -> drinkDeletedMessage
            }

            else -> entryDeletedMessage
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoDelete()
            SnackbarResult.Dismissed -> callbacks.onDismissUndo(pending.eventId)
        }
    }

    LaunchedEffect(uiState.pendingPlanUndo?.eventId) {
        val pending = uiState.pendingPlanUndo ?: return@LaunchedEffect
        val message = when (pending) {
            is PendingPlanUndo.BatchCreated -> resources.getQuantityString(
                R.plurals.snackbar_meals_planned,
                pending.count,
                pending.count
            )

            is PendingPlanUndo.LoggedPlannedEntry -> plannedMealLoggedMessage

            is PendingPlanUndo.SkippedPlannedEntry -> plannedMealSkippedMessage

            is PendingPlanUndo.DeletedPlannedEntry -> plannedMealRemovedMessage

            is PendingPlanUndo.WeekPlanReplaced -> if (pending.savedCount > 0) {
                resources.getQuantityString(
                    R.plurals.snackbar_meals_planned,
                    pending.savedCount,
                    pending.savedCount
                )
            } else {
                resources.getString(R.string.plan_next_week_cleared_snackbar)
            }
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoPlanAction()
            SnackbarResult.Dismissed -> callbacks.onDismissPlanUndo(pending.eventId)
        }
    }

    LaunchedEffect(uiState.pendingGoalUndo?.eventId) {
        val pending = uiState.pendingGoalUndo ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = goalDeletedMessage,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoGoalDelete()
            SnackbarResult.Dismissed -> callbacks.onDismissGoalUndo(pending.eventId)
        }
    }

    val topBarTitle = if (uiState.isLoading || isFirstRunEmpty || !hasVisibleCalendarContent) {
        stringResource(R.string.app_name)
    } else {
        DateTimeFormatting.formatMonthYear(
            yearMonth = visibleYearMonth,
            includeYear = visibleYearMonth.year != uiState.today.year
        )
    }

    val zoomPaneTitle = stringResource(
        when (uiState.zoomLevel) {
            CalendarZoomLevel.DAY -> R.string.calendar_zoom_day_view
            CalendarZoomLevel.WEEK -> R.string.calendar_zoom_week_view
            CalendarZoomLevel.MONTH -> R.string.calendar_zoom_month_view
        }
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = topBarTitle,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    if (!uiState.isLoading && uiState.hasAnyItems) {
                        if (!isTodayVisible || uiState.zoomLevel != CalendarZoomLevel.DAY) {
                            JumpToTodayButton(
                                dayOfMonth = uiState.today.dayOfMonth,
                                onClick = { callbacks.onJumpToToday(isTodayVisible) }
                            )
                        }
                        ZoomLevelMenuButton(
                            currentLevel = uiState.zoomLevel,
                            onSelectLevel = { level ->
                                val anchorDate = resolveDateAtIndex(
                                    uiState,
                                    activeListState.firstVisibleItemIndex
                                ) ?: uiState.today
                                callbacks.onZoomLevelChange(level, anchorDate, 0f)
                            }
                        )
                    }
                    IconButton(onClick = callbacks.onOpenSettings) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.action_open_settings)
                        )
                    }
                }
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = MorselSpacing.FloatingSnackbarBottomPadding)
            )
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize()) {
            when {
                uiState.isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }

                isFirstRunEmpty -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (uiState.pinnedGoals.isNotEmpty() && callbacks.onOpenGoal != null) {
                            PinnedGoalsStrip(
                                pinnedGoals = uiState.pinnedGoals,
                                onOpenGoal = callbacks.onOpenGoal,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .zIndex(1f)
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                        EmptyLogState(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }

                else -> {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .then(
                                if (fabMenuExpanded) {
                                    Modifier.clearAndSetSemantics {}
                                } else {
                                    Modifier
                                }
                            )
                    ) {
                        // Center a readable column on wide screens while keeping the full width scrollable.
                        val sidePadding = ((maxWidth - MaxContentWidth) / 2).coerceAtLeast(0.dp)
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (uiState.showTypeFilter) {
                                ItemTypeFilterBar(
                                    selectedFilter = uiState.selectedFilter,
                                    onFilterChange = callbacks.onFilterChange,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(1f)
                                        .padding(
                                            start = sidePadding + 16.dp,
                                            end = sidePadding + 16.dp,
                                            top = 4.dp,
                                            bottom = 8.dp
                                        )
                                )
                            }
                            if (uiState.pinnedGoals.isNotEmpty() && callbacks.onOpenGoal != null) {
                                PinnedGoalsStrip(
                                    pinnedGoals = uiState.pinnedGoals,
                                    onOpenGoal = callbacks.onOpenGoal,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .zIndex(1f)
                                        .padding(
                                            start = sidePadding + 16.dp,
                                            end = sidePadding + 16.dp,
                                            bottom = 8.dp
                                        )
                                )
                            }

                            if (!hasVisibleCalendarContent) {
                                EmptyFilteredLogState(
                                    filter = uiState.selectedFilter,
                                    onShowAll = { callbacks.onFilterChange(null) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                )
                            } else {
                                val reducedMotion = context.isReducedMotionEnabled()
                                val previewTarget = pinchState.previewTarget
                                val deferredTarget = if (
                                    !reducedMotion &&
                                    pinchState.isPinching &&
                                    previewTarget != null &&
                                    previewTarget != uiState.zoomLevel
                                ) {
                                    previewTarget
                                } else {
                                    null
                                }
                                val isDeferringPinch = deferredTarget != null
                                val zoomTransitionState = remember { DeferredTransitionState(uiState.zoomLevel) }
                                val zoomTransition = rememberDeferredTransition(
                                    transitionState = zoomTransitionState,
                                    label = "calendar_zoom_level"
                                )
                                SideEffect(deferredTarget, uiState.zoomLevel) {
                                    if (deferredTarget != null) {
                                        zoomTransitionState.defer(deferredTarget)
                                    } else {
                                        zoomTransitionState.animateTo(uiState.zoomLevel)
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .testTag(CALENDAR_VIEWPORT_TEST_TAG)
                                        .semantics {
                                            paneTitle = zoomPaneTitle
                                            liveRegion = LiveRegionMode.Polite
                                        }
                                        .calendarPinchToZoom(
                                            enabled = hasVisibleCalendarContent,
                                            currentLevel = uiState.zoomLevel,
                                            pinchState = pinchState,
                                            resolveFocalAnchor = { centroidY ->
                                                resolveFocalAnchor(uiState, activeListState, centroidY)
                                            },
                                            onCommitZoom = { targetLevel, anchor ->
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                callbacks.onZoomLevelChange(
                                                    targetLevel,
                                                    anchor.date,
                                                    anchor.viewportFraction
                                                )
                                            }
                                        )
                                        .graphicsLayer {
                                            // Keep subtle rubber-band scaling only at zoom boundaries; active
                                            // level-to-level pinches are driven by DeferredAnimatedContent below.
                                            val boundaryScale = if (isDeferringPinch) 1f else pinchState.visualScale
                                            scaleX = boundaryScale
                                            scaleY = boundaryScale
                                        }
                                ) {
                                    zoomTransition.DeferredAnimatedContent(
                                        transitionSpec = {
                                            if (reducedMotion) {
                                                fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                                            } else {
                                                val zoomingOut = targetState.ordinal > initialState.ordinal
                                                val enterScale = if (zoomingOut) 1.06f else 0.92f
                                                val exitScale = if (zoomingOut) 0.92f else 1.06f
                                                (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = enterScale))
                                                    .togetherWith(
                                                        fadeOut(tween(140)) +
                                                            scaleOut(tween(140), targetScale = exitScale)
                                                    )
                                            }
                                        },
                                        mutableTransformSpec = {
                                            if (reducedMotion) {
                                                null
                                            } else {
                                                val zoomingOut = targetState.ordinal > initialState.ordinal
                                                MutableContentTransform {
                                                    initialContentTransform {
                                                        val progress = pinchState.previewProgress.coerceIn(0f, 1f)
                                                        scale = pinchState.visualScale
                                                        alpha = 1f - 0.35f * progress
                                                    }
                                                    targetContentTransform {
                                                        val progress = pinchState.previewProgress.coerceIn(0f, 1f)
                                                        val remaining = 1f - progress
                                                        scale = if (zoomingOut) {
                                                            1f + 0.06f * remaining
                                                        } else {
                                                            1f - 0.08f * remaining
                                                        }
                                                        alpha = 0.25f * progress
                                                    }
                                                }
                                            }
                                        }
                                    ) { zoomLevel ->
                                        when (zoomLevel) {
                                            CalendarZoomLevel.DAY -> DayCalendarList(
                                                sections = uiState.daySections,
                                                today = uiState.today,
                                                listState = dayListState,
                                                sidePadding = sidePadding,
                                                zoneId = zoneId,
                                                imageLoader = imageLoader,
                                                isPinching = pinchState.isPinching,
                                                onEntryClick = callbacks.onEntryClick,
                                                onAddItemToEntry = callbacks.onAddItemToEntry,
                                                onDeleteEntry = callbacks.onDeleteEntry,
                                                onLogPlannedEntry = callbacks.onLogPlannedEntry,
                                                onLogPlannedWithPhoto = callbacks.onLogPlannedWithPhoto,
                                                onOpenPlannedActions = { plan -> actionSheetPlanId = plan.id },
                                                onEditPlannedEntry = callbacks.onEditPlannedEntry,
                                                onSkipPlannedEntry = callbacks.onSkipPlannedEntry,
                                                onDeletePlannedEntry = callbacks.onDeletePlannedEntry,
                                                onPlanForDate = callbacks.onPlanMealForDate,
                                                onOpenDayBalance = { date -> balanceSheetDayIso = date.toString() },
                                                onOpenEntryBalance = { entryId ->
                                                    callbacks.onClearGemmaBalanceError()
                                                    balanceSheetEntryId = entryId
                                                },
                                                onOpenPlannedBalance = { planId ->
                                                    callbacks.onClearGemmaBalanceError()
                                                    balanceSheetPlanId = planId
                                                },
                                                pendingPhotoStates = callbacks.pendingPhotoStates,
                                                onDownloadPendingPhoto = callbacks.onDownloadPendingPhoto,
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            CalendarZoomLevel.WEEK -> WeekCalendarList(
                                                sections = uiState.weekSections,
                                                today = uiState.today,
                                                listState = weekListState,
                                                sidePadding = sidePadding,
                                                onEntryClick = callbacks.onEntryClick,
                                                onOpenDateInDayView = callbacks.onOpenDateInDayView,
                                                onPlanWeek = callbacks.onPlanWeek,
                                                modifier = Modifier.fillMaxSize()
                                            )

                                            CalendarZoomLevel.MONTH -> MonthCalendarList(
                                                sections = uiState.monthSections,
                                                listState = monthListState,
                                                sidePadding = sidePadding,
                                                onOpenDateInDayView = callbacks.onOpenDateInDayView,
                                                onPlanForDate = callbacks.onPlanMealForDate,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val openShoppingList = callbacks.onOpenShoppingList
            if (openShoppingList != null && !fabMenuExpanded) {
                MorselFloatingToolbar(
                    selectedTab = MorselFloatingTab.LOG,
                    onSelectLog = {},
                    onSelectShopping = openShoppingList,
                    shoppingBadgeCount = uiState.activeShoppingListUncheckedCount,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 16.dp, bottom = FloatingToolbarDefaults.ScreenOffset)
                )
            }

            // FloatingActionButtonMenu includes its own 16.dp horizontal and bottom padding; an extra 4.dp
            // vertically centers the 56.dp ToggleFloatingActionButton with the 64.dp HorizontalFloatingToolbar.
            FloatingActionButtonMenu(
                expanded = fabMenuExpanded,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(bottom = 4.dp),
                button = {
                    ToggleFloatingActionButton(
                        checked = fabMenuExpanded,
                        onCheckedChange = { fabMenuExpanded = it },
                        modifier = Modifier.semantics {
                            contentDescription = if (fabMenuExpanded) closeLogMenuCd else openLogMenuCd
                        }
                    ) {
                        val iconVector = if (checkedProgress > 0.5f) Icons.Filled.Close else Icons.Filled.Add
                        Icon(
                            imageVector = iconVector,
                            contentDescription = null,
                            modifier = Modifier.animateIcon({ checkedProgress })
                        )
                    }
                }
            ) {
                callbacks.onPlanNextWeek?.let { planNextWeek ->
                    FloatingActionButtonMenuItem(
                        onClick = {
                            fabMenuExpanded = false
                            planNextWeek()
                        },
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_calendar_plan),
                                contentDescription = null
                            )
                        },
                        text = { Text(text = stringResource(R.string.action_plan_next_week)) }
                    )
                }
                callbacks.onPlanMeal?.let { planMeal ->
                    FloatingActionButtonMenuItem(
                        onClick = {
                            fabMenuExpanded = false
                            planMeal()
                        },
                        icon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_calendar_plan),
                                contentDescription = null
                            )
                        },
                        text = { Text(text = stringResource(R.string.action_plan_meal)) }
                    )
                }
                FloatingActionButtonMenuItem(
                    onClick = {
                        fabMenuExpanded = false
                        callbacks.onAddDrink()
                    },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_drink),
                            contentDescription = null
                        )
                    },
                    text = { Text(text = stringResource(R.string.action_log_drink)) }
                )
                FloatingActionButtonMenuItem(
                    onClick = {
                        fabMenuExpanded = false
                        callbacks.onAddFood()
                    },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_food),
                            contentDescription = null
                        )
                    },
                    text = { Text(text = stringResource(R.string.action_log_food)) }
                )
            }
        }
    }

    val activeSheetPlan = remember(actionSheetPlanId, uiState.daySections) {
        val targetId = actionSheetPlanId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section ->
            section.plannedEntries.firstOrNull { it.id == targetId }
        }
    }
    if (activeSheetPlan != null) {
        PlannedEntryActionSheet(
            plan = activeSheetPlan,
            onLogNow = {
                actionSheetPlanId = null
                callbacks.onLogPlannedEntry(activeSheetPlan.id)
            },
            onLogWithPhoto = {
                actionSheetPlanId = null
                callbacks.onLogPlannedWithPhoto(activeSheetPlan)
            },
            onEdit = {
                actionSheetPlanId = null
                callbacks.onEditPlannedEntry(activeSheetPlan.id)
            },
            onSkip = {
                actionSheetPlanId = null
                callbacks.onSkipPlannedEntry(activeSheetPlan.id)
            },
            onDelete = {
                actionSheetPlanId = null
                callbacks.onDeletePlannedEntry(activeSheetPlan.id)
            },
            onDismiss = { actionSheetPlanId = null }
        )
    }

    val activeDayBalance = remember(balanceSheetDayIso, uiState.daySections) {
        val iso = balanceSheetDayIso ?: return@remember null
        uiState.daySections.firstOrNull { it.date.toString() == iso }?.dayBalance
    }
    if (activeDayBalance != null) {
        DayBalanceBottomSheet(
            summary = activeDayBalance,
            onOpenAbout = { showHealthyPlateAbout = true },
            onDismiss = { balanceSheetDayIso = null }
        )
    }

    val activeEntryBalance = remember(balanceSheetEntryId, uiState.daySections) {
        val targetId = balanceSheetEntryId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section -> section.entryBalances[targetId] }
    }
    if (activeEntryBalance != null) {
        val slotTitle = activeEntryBalance.slot?.let { stringResource(it.labelRes()) }
            ?: stringResource(R.string.meal_balance_slot_unslotted_meal)
        SlotBalanceBottomSheet(
            title = slotTitle,
            summary = activeEntryBalance,
            canAnalyzeWithGemma = uiState.canAnalyzeBalanceWithGemma,
            isAnalyzingWithGemma = uiState.isAnalyzingBalanceWithGemma,
            gemmaError = uiState.gemmaBalanceError,
            onApplySpanOverride = { item, start, end, phrase, categories, rememberForPhrase ->
                callbacks.onApplyBalanceSpanOverride(
                    false,
                    item,
                    start,
                    end,
                    phrase,
                    categories,
                    rememberForPhrase
                )
            },
            onResetItemOverride = { itemId -> callbacks.onResetBalanceItemOverride(false, itemId) },
            onAnalyzeWithGemma = { callbacks.onAnalyzeSlotBalanceWithGemma(false, activeEntryBalance.parsedItems) },
            onCancelGemmaAnalysis = callbacks.onCancelGemmaBalanceAnalysis,
            onOpenAbout = { showHealthyPlateAbout = true },
            onDismiss = {
                callbacks.onCancelGemmaBalanceAnalysis()
                balanceSheetEntryId = null
            }
        )
    }

    val activePlannedBalance = remember(balanceSheetPlanId, uiState.daySections) {
        val targetId = balanceSheetPlanId ?: return@remember null
        uiState.daySections.firstNotNullOfOrNull { section -> section.plannedBalances[targetId] }
    }
    if (activePlannedBalance != null) {
        val slotTitle = activePlannedBalance.slot?.let { stringResource(it.labelRes()) }
            ?: stringResource(R.string.meal_balance_slot_unslotted_meal)
        SlotBalanceBottomSheet(
            title = slotTitle,
            summary = activePlannedBalance,
            canAnalyzeWithGemma = uiState.canAnalyzeBalanceWithGemma,
            isAnalyzingWithGemma = uiState.isAnalyzingBalanceWithGemma,
            gemmaError = uiState.gemmaBalanceError,
            onApplySpanOverride = { item, start, end, phrase, categories, rememberForPhrase ->
                callbacks.onApplyBalanceSpanOverride(
                    true,
                    item,
                    start,
                    end,
                    phrase,
                    categories,
                    rememberForPhrase
                )
            },
            onResetItemOverride = { itemId -> callbacks.onResetBalanceItemOverride(true, itemId) },
            onAnalyzeWithGemma = { callbacks.onAnalyzeSlotBalanceWithGemma(true, activePlannedBalance.parsedItems) },
            onCancelGemmaAnalysis = callbacks.onCancelGemmaBalanceAnalysis,
            onOpenAbout = { showHealthyPlateAbout = true },
            onDismiss = {
                callbacks.onCancelGemmaBalanceAnalysis()
                balanceSheetPlanId = null
            }
        )
    }

    if (showHealthyPlateAbout) {
        HealthyEatingPlateAboutSheet(onDismiss = { showHealthyPlateAbout = false })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannedEntryActionSheet(
    plan: PlannedEntry,
    onLogNow: () -> Unit,
    onLogWithPhoto: () -> Unit,
    onEdit: () -> Unit,
    onSkip: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    val slotLabel = stringResource(plan.slot.labelRes())
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = slotLabel,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_log_now),
                icon = { Icon(imageVector = Icons.Filled.Check, contentDescription = null) },
                onClick = onLogNow
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_log_with_photo_edit),
                icon = { Icon(painter = painterResource(R.drawable.ic_camera), contentDescription = null) },
                onClick = onLogWithPhoto
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_edit),
                icon = { Icon(imageVector = Icons.Filled.Edit, contentDescription = null) },
                onClick = onEdit
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_skip),
                icon = { Icon(imageVector = Icons.Filled.Close, contentDescription = null) },
                onClick = onSkip
            )
            PlannedActionSheetRow(
                label = stringResource(R.string.calendar_planned_action_delete),
                icon = { Icon(imageVector = Icons.Filled.Delete, contentDescription = null) },
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun PlannedActionSheetRow(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        icon()
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun resolveDateAtIndex(uiState: LogUiState, index: Int): LocalDate? = when (uiState.zoomLevel) {
    CalendarZoomLevel.DAY -> uiState.daySections.getOrNull(index)?.date

    CalendarZoomLevel.WEEK -> uiState.weekSections.getOrNull(index)?.let { week ->
        week.days.firstOrNull()?.date ?: week.weekStart
    }

    CalendarZoomLevel.MONTH -> uiState.monthSections.getOrNull(index)?.let { month ->
        if (YearMonth.from(uiState.today) == month.yearMonth) uiState.today else month.yearMonth.atDay(1)
    }
}

private fun resolveFocalAnchor(uiState: LogUiState, listState: LazyListState, centroidY: Float): PinchFocalAnchor {
    val visibleItems = listState.layoutInfo.visibleItemsInfo
    val viewportHeight = listState.layoutInfo.viewportSize.height.coerceAtLeast(1)
    val hit = visibleItems.firstOrNull { centroidY >= it.offset && centroidY <= it.offset + it.size }
        ?: visibleItems.firstOrNull()
    val fallbackDate = resolveDateAtIndex(uiState, listState.firstVisibleItemIndex) ?: uiState.today
    if (hit == null) return PinchFocalAnchor(date = fallbackDate, viewportFraction = 0f)

    val date = when (uiState.zoomLevel) {
        CalendarZoomLevel.DAY -> uiState.daySections.getOrNull(hit.index)?.date ?: fallbackDate

        CalendarZoomLevel.WEEK -> uiState.weekSections.getOrNull(hit.index)?.let { week ->
            week.days.firstOrNull()?.date ?: week.weekStart
        } ?: fallbackDate

        CalendarZoomLevel.MONTH -> uiState.monthSections.getOrNull(hit.index)?.let { month ->
            val progressWithinMonth = ((centroidY - hit.offset) / hit.size.coerceAtLeast(1)).coerceIn(0f, 1f)
            val estimatedDay = ((progressWithinMonth * month.days.size).toInt() + 1)
                .coerceIn(1, month.days.size)
            month.yearMonth.atDay(estimatedDay)
        } ?: fallbackDate
    }

    val fraction = (centroidY / viewportHeight.toFloat()).coerceIn(0f, 0.7f)
    return PinchFocalAnchor(date = date, viewportFraction = fraction)
}

@Composable
private fun PinnedGoalsStrip(
    pinnedGoals: List<GoalEvaluation>,
    onOpenGoal: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        pinnedGoals.forEach { evaluation ->
            val period = evaluation.currentPeriod
            val containerColor = when (period.status) {
                GoalPeriodStatus.MET, GoalPeriodStatus.COMPLETED -> MaterialTheme.colorScheme.primaryContainer

                GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> MaterialTheme.colorScheme.errorContainer

                GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.tertiaryContainer

                GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.UNLIKELY, GoalPeriodStatus.NO_DATA ->
                    MaterialTheme.colorScheme.secondaryContainer
            }
            val labelColor = when (period.status) {
                GoalPeriodStatus.MET, GoalPeriodStatus.COMPLETED -> MaterialTheme.colorScheme.onPrimaryContainer

                GoalPeriodStatus.OVER_LIMIT, GoalPeriodStatus.NOT_MET -> MaterialTheme.colorScheme.onErrorContainer

                GoalPeriodStatus.AT_LIMIT -> MaterialTheme.colorScheme.onTertiaryContainer

                GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.UNLIKELY, GoalPeriodStatus.NO_DATA ->
                    MaterialTheme.colorScheme.onSecondaryContainer
            }
            val statusLabel = stringResource(
                when (period.status) {
                    GoalPeriodStatus.ON_TRACK, GoalPeriodStatus.NO_DATA -> R.string.goals_status_on_track
                    GoalPeriodStatus.AT_LIMIT -> R.string.goals_status_at_limit
                    GoalPeriodStatus.OVER_LIMIT -> R.string.goals_status_over_limit
                    GoalPeriodStatus.MET -> R.string.goals_status_met
                    GoalPeriodStatus.NOT_MET -> R.string.goals_status_not_met
                    GoalPeriodStatus.UNLIKELY -> R.string.goals_status_unlikely
                    GoalPeriodStatus.COMPLETED -> R.string.goals_status_completed
                }
            )
            val chipLabel = stringResource(
                R.string.goals_pinned_chip_label,
                evaluation.goal.title,
                period.actualCount,
                period.targetCount
            )
            val chipCd = stringResource(
                R.string.goals_pinned_chip_cd,
                evaluation.goal.title,
                period.actualCount,
                period.targetCount,
                statusLabel
            )
            AssistChip(
                onClick = { onOpenGoal(evaluation.goal.id) },
                label = {
                    Text(
                        text = chipLabel,
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_target),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = containerColor,
                    labelColor = labelColor,
                    leadingIconContentColor = labelColor
                ),
                border = null,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = chipCd }
            )
        }
    }
}

@Composable
private fun JumpToTodayButton(dayOfMonth: Int, onClick: () -> Unit) {
    val jumpCd = stringResource(R.string.calendar_jump_to_today_cd)
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = jumpCd }
    ) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.size(26.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = dayOfMonth.toString(),
                    style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun ZoomLevelMenuButton(currentLevel: CalendarZoomLevel, onSelectLevel: (CalendarZoomLevel) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val currentLabel = stringResource(zoomLevelLabelRes(currentLevel))
    val selectorCd = stringResource(R.string.calendar_zoom_selector_cd, currentLabel)

    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = selectorCd }
        ) {
            Text(text = currentLabel, style = MaterialTheme.typography.labelLarge)
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            CalendarZoomLevel.entries.forEach { level ->
                DropdownMenuItem(
                    text = { Text(text = stringResource(zoomLevelLabelRes(level))) },
                    trailingIcon = if (level == currentLevel) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onSelectLevel(level)
                    }
                )
            }
        }
    }
}

private fun zoomLevelLabelRes(level: CalendarZoomLevel): Int = when (level) {
    CalendarZoomLevel.DAY -> R.string.calendar_zoom_day
    CalendarZoomLevel.WEEK -> R.string.calendar_zoom_week
    CalendarZoomLevel.MONTH -> R.string.calendar_zoom_month
}

@Composable
private fun ItemTypeFilterBar(
    selectedFilter: ItemType?,
    onFilterChange: (ItemType?) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)
    ) {
        ToggleButton(
            checked = selectedFilter == null,
            onCheckedChange = { if (it) onFilterChange(null) },
            shapes = ButtonGroupDefaults.connectedLeadingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_all))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.FOOD,
            onCheckedChange = { if (it) onFilterChange(ItemType.FOOD) },
            shapes = ButtonGroupDefaults.connectedMiddleButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_food))
        }
        ToggleButton(
            checked = selectedFilter == ItemType.DRINK,
            onCheckedChange = { if (it) onFilterChange(ItemType.DRINK) },
            shapes = ButtonGroupDefaults.connectedTrailingButtonShapes(),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .semantics { role = Role.RadioButton }
        ) {
            Text(text = stringResource(R.string.filter_drinks))
        }
    }
}

@Composable
private fun EmptyFilteredLogState(filter: ItemType?, onShowAll: () -> Unit, modifier: Modifier = Modifier) {
    val titleRes = when (filter) {
        ItemType.FOOD -> R.string.empty_filter_food_title
        ItemType.DRINK -> R.string.empty_filter_drink_title
        null -> R.string.empty_log_title
    }
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        if (filter != null) {
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(onClick = onShowAll) {
                Text(text = stringResource(R.string.action_show_all))
            }
        }
    }
}

@Composable
private fun EmptyLogState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(96.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(72.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = stringResource(R.string.empty_log_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.empty_log_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

private val PreviewNow: Instant = Instant.parse("2026-11-21T18:30:00Z")
private val PreviewToday: LocalDate = LocalDate.of(2026, 11, 21)

private fun previewEntry(
    id: Long,
    type: ItemType,
    description: String,
    consumedAt: Instant,
    slot: EntrySlot? = null,
    preparation: Preparation? = null,
    photoCount: Int = 0
) = LogEntry(
    id = id,
    uuid = "00000000-0000-4000-8000-%012d".format(id),
    slot = slot,
    consumedAt = consumedAt,
    createdAt = consumedAt,
    updatedAt = consumedAt,
    items = listOf(
        LogItem(
            id = id * 10,
            uuid = "00000000-0000-4000-9000-%012d".format(id),
            entryId = id,
            position = 0,
            type = type,
            preparation = preparation,
            description = description,
            createdAt = consumedAt,
            updatedAt = consumedAt,
            photos = List(photoCount) { index ->
                ItemPhoto(index.toLong(), id * 10, "preview-$id-$index.enc", index, consumedAt)
            }
        )
    )
)

private fun previewEntries(): List<LogEntry> = listOf(
    previewEntry(
        3,
        ItemType.FOOD,
        "Sourdough toast with avocado and eggs",
        PreviewNow,
        slot = EntrySlot.BREAKFAST,
        preparation = Preparation.HOMEMADE,
        photoCount = 3
    ),
    previewEntry(2, ItemType.DRINK, "Oat milk latte", PreviewNow.minusSeconds(3 * 3600)),
    previewEntry(1, ItemType.FOOD, "Tonkotsu ramen", PreviewNow.minusSeconds(4 * 24 * 3600), photoCount = 1)
)

@MorselPreviewLightDark
@Composable
private fun LogScreenDayPreview() {
    val entries = previewEntries()
    LogScreen(
        uiState = LogUiState(
            isLoading = false,
            today = PreviewToday,
            zoomLevel = CalendarZoomLevel.DAY,
            anchorDate = PreviewToday,
            showTypeFilter = true,
            hasAnyItems = true,
            daySections = CalendarProjector.buildDaySections(entries, PreviewToday, ZoneOffset.UTC, true),
            weekSections = CalendarProjector.buildWeekSections(
                entries,
                PreviewToday,
                ZoneOffset.UTC,
                DayOfWeek.SUNDAY,
                true
            ),
            monthSections = CalendarProjector.buildMonthSections(
                entries,
                PreviewToday,
                ZoneOffset.UTC,
                DayOfWeek.SUNDAY
            )
        ),
        zoneId = ZoneOffset.UTC,
        imageLoader = null,
        callbacks = LogCallbacks()
    )
}

@MorselPreview
@Composable
private fun LogScreenWeekPreview() {
    val entries = previewEntries()
    LogScreen(
        uiState = LogUiState(
            isLoading = false,
            today = PreviewToday,
            zoomLevel = CalendarZoomLevel.WEEK,
            anchorDate = PreviewToday,
            showTypeFilter = true,
            hasAnyItems = true,
            weekSections = CalendarProjector.buildWeekSections(
                entries,
                PreviewToday,
                ZoneOffset.UTC,
                DayOfWeek.SUNDAY,
                true
            )
        ),
        zoneId = ZoneOffset.UTC,
        imageLoader = null,
        callbacks = LogCallbacks()
    )
}

@MorselPreview
@Composable
private fun LogScreenMonthPreview() {
    val entries = previewEntries()
    LogScreen(
        uiState = LogUiState(
            isLoading = false,
            today = PreviewToday,
            zoomLevel = CalendarZoomLevel.MONTH,
            anchorDate = PreviewToday,
            showTypeFilter = true,
            hasAnyItems = true,
            monthSections = CalendarProjector.buildMonthSections(
                entries,
                PreviewToday,
                ZoneOffset.UTC,
                DayOfWeek.SUNDAY
            )
        ),
        zoneId = ZoneOffset.UTC,
        imageLoader = null,
        callbacks = LogCallbacks()
    )
}

@MorselPreview
@Composable
private fun LogScreenEmptyPreview() {
    LogScreen(
        uiState = LogUiState(isLoading = false, today = PreviewToday, anchorDate = PreviewToday),
        zoneId = ZoneOffset.UTC,
        imageLoader = null,
        callbacks = LogCallbacks()
    )
}
