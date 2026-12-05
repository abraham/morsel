package fyi.morsel.ui.log

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselFloatingTab
import fyi.morsel.ui.common.MorselFloatingToolbar
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.MorselSpacing
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.theme.MorselPreview
import fyi.morsel.ui.theme.MorselPreviewLightDark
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
    val onDownloadPendingPhoto: ((String) -> Unit)? = null,
    val onDismissPendingPhotoError: (Long) -> Unit = {},
    val onUndoDelete: () -> Unit = {},
    val onDismissUndo: (Long) -> Unit = {},
    val onPlanMeal: (() -> Unit)? = null,
    val onPlanNextWeek: (() -> Unit)? = null,
    val onPlanWeek: ((LocalDate) -> Unit)? = null,
    val onOpenMeals: (() -> Unit)? = null,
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
    val onClearGemmaBalanceError: () -> Unit = {},
    val onDismissActionError: () -> Unit = {},
    val onRetryLoad: () -> Unit = {}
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
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val mealDeletedMessage = stringResource(R.string.snackbar_meal_deleted)
    val drinkDeletedMessage = stringResource(R.string.snackbar_drink_deleted)
    val entryDeletedMessage = stringResource(R.string.snackbar_entry_deleted)
    val plannedMealRemovedMessage = stringResource(R.string.snackbar_planned_meal_removed)
    val plannedMealLoggedMessage = stringResource(R.string.snackbar_planned_meal_logged)
    val plannedMealSkippedMessage = stringResource(R.string.snackbar_planned_meal_skipped)
    val goalDeletedMessage = stringResource(R.string.goals_deleted_snackbar)
    val photoDownloadFailedMessage = stringResource(R.string.sync_photo_download_failed)
    val actionErrorMessage = stringResource(R.string.action_error_generic)
    val retryLabel = stringResource(R.string.action_retry)
    val undoLabel = stringResource(R.string.action_undo)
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

    LaunchedEffect(uiState.pendingPhotoDownloadError?.eventId) {
        val error = uiState.pendingPhotoDownloadError ?: return@LaunchedEffect
        val result = snackbarHostState.showSnackbar(
            message = photoDownloadFailedMessage,
            actionLabel = if (callbacks.onDownloadPendingPhoto != null) retryLabel else null,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissPendingPhotoError(error.eventId)
        if (result == SnackbarResult.ActionPerformed) {
            callbacks.onDownloadPendingPhoto?.invoke(error.photoUuid)
        }
    }

    LaunchedEffect(uiState.actionError) {
        if (!uiState.actionError) return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = actionErrorMessage,
            duration = SnackbarDuration.Short
        )
        callbacks.onDismissActionError()
    }

    val topBarTitle = if (uiState.isLoading || isFirstRunEmpty || !hasVisibleCalendarContent) {
        stringResource(R.string.app_name)
    } else {
        DateTimeFormatting.formatMonthYear(
            yearMonth = visibleYearMonth,
            includeYear = visibleYearMonth.year != uiState.today.year
        )
    }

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
                    MorselDelayedLoadingIndicator(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }

                uiState.loadError -> {
                    MorselLoadErrorState(
                        onRetry = callbacks.onRetryLoad,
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
                                LogCalendarViewport(
                                    uiState = uiState,
                                    dayListState = dayListState,
                                    weekListState = weekListState,
                                    monthListState = monthListState,
                                    activeListState = activeListState,
                                    pinchState = pinchState,
                                    sidePadding = sidePadding,
                                    zoneId = zoneId,
                                    imageLoader = imageLoader,
                                    callbacks = callbacks,
                                    onOpenPlannedActions = { plan -> actionSheetPlanId = plan.id },
                                    onOpenDayBalance = { date -> balanceSheetDayIso = date.toString() },
                                    onOpenEntryBalance = { entryId ->
                                        callbacks.onClearGemmaBalanceError()
                                        balanceSheetEntryId = entryId
                                    },
                                    onOpenPlannedBalance = { planId ->
                                        callbacks.onClearGemmaBalanceError()
                                        balanceSheetPlanId = planId
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }

            val openMeals = callbacks.onOpenMeals
            val openShoppingList = callbacks.onOpenShoppingList
            if ((openMeals != null || openShoppingList != null) && !fabMenuExpanded) {
                MorselFloatingToolbar(
                    selectedTab = MorselFloatingTab.LOG,
                    onSelectLog = {},
                    onSelectMeals = openMeals,
                    onSelectShopping = openShoppingList,
                    shoppingBadgeCount = uiState.activeShoppingListUncheckedCount,
                    hasFabBeside = true,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .navigationBarsPadding()
                        .displayCutoutPadding()
                        .padding(start = 16.dp, bottom = FloatingToolbarDefaults.ScreenOffset)
                )
            }

            LogFabMenu(
                expanded = fabMenuExpanded,
                onExpandedChange = { fabMenuExpanded = it },
                onPlanNextWeek = callbacks.onPlanNextWeek,
                onPlanMeal = callbacks.onPlanMeal,
                onAddDrink = callbacks.onAddDrink,
                onAddFood = callbacks.onAddFood,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .displayCutoutPadding()
                    .padding(bottom = 4.dp)
            )
        }
    }

    LogModalSheets(
        uiState = uiState,
        callbacks = callbacks,
        actionSheetPlanId = actionSheetPlanId,
        onDismissActionSheet = { actionSheetPlanId = null },
        balanceSheetDayIso = balanceSheetDayIso,
        onDismissDayBalance = { balanceSheetDayIso = null },
        balanceSheetEntryId = balanceSheetEntryId,
        onDismissEntryBalance = { balanceSheetEntryId = null },
        balanceSheetPlanId = balanceSheetPlanId,
        onDismissPlannedBalance = { balanceSheetPlanId = null },
        showHealthyPlateAbout = showHealthyPlateAbout,
        onOpenHealthyPlateAbout = { showHealthyPlateAbout = true },
        onDismissHealthyPlateAbout = { showHealthyPlateAbout = false }
    )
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
