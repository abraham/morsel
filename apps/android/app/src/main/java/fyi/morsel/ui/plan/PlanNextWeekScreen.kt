package fyi.morsel.ui.plan

import androidx.activity.compose.BackHandler
import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.computedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import fyi.morsel.R
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekPlanDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselDelayedLoadingIndicator
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.MorselLoadErrorState
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.log.isReducedMotionEnabled
import fyi.morsel.ui.theme.MorselPreviewLightDark
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.coroutines.launch

@Immutable
data class PlanNextWeekCallbacks(
    val onStepTargetWeek: (Int) -> Unit = {},
    val onStartDateChange: (LocalDate) -> Unit = {},
    val onSelectBaseSource: (Int?) -> Unit = {},
    val onResetEdits: () -> Unit = {},
    val onSaveSlotEdits: (LocalDate, EntrySlot, List<PlannedItemInput>, LocalTime?, Set<LocalDate>) -> Unit =
        { _, _, _, _, _ -> },
    val onClearSlot: (LocalDate, EntrySlot) -> Unit = { _, _ -> },
    val onUndoSlotClear: () -> Unit = {},
    val onDismissSlotClearUndo: (Long) -> Unit = {},
    val onStartSwap: (LocalDate, EntrySlot) -> Unit = { _, _ -> },
    val onCompleteSwap: (LocalDate, EntrySlot) -> Boolean = { _, _ -> false },
    val onCancelSwap: () -> Unit = {},
    val onSlotAutocompleteQueryChange: (String?, ItemType, EntrySlot) -> Unit = { _, _, _ -> },
    val onBuildAutocompleteInsert: (String, FoodAutocompleteSuggestion) -> String = { _, s -> s.insertText },
    val onSave: (openShoppingList: Boolean) -> Unit = {},
    val onRetryLoad: () -> Unit = {},
    val onNavigateBack: () -> Unit = {}
)

@Composable
fun PlanNextWeekScreen(
    uiState: PlanNextWeekUiState,
    callbacks: PlanNextWeekCallbacks,
    modifier: Modifier = Modifier,
    balanceParser: MealBalanceParser? = uiState.balanceParser,
    showSaveAndShop: Boolean = false
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val dayStripState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    var editingSlotKey by remember { mutableStateOf<WeekSlotKey?>(null) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var pendingBaseChange by remember { mutableStateOf<PendingBaseAction?>(null) }
    var swapAnnouncement by remember { mutableStateOf<String?>(null) }
    var showStartDatePicker by rememberSaveable { mutableStateOf(false) }
    var scrollToNewStart by remember { mutableStateOf(false) }

    // The old and new dates can overlap, and both lists would otherwise stay at the day they were showing.
    LaunchedEffect(uiState.targetWeekStart) {
        if (scrollToNewStart) {
            scrollToNewStart = false
            listState.scrollToItem(0)
            dayStripState.scrollToItem(0)
        }
    }
    val changeStartDate = { date: LocalDate ->
        scrollToNewStart = true
        callbacks.onStartDateChange(date)
    }

    val undoLabel = stringResource(R.string.action_undo)

    LaunchedEffect(uiState.pendingClearUndo?.eventId) {
        val pending = uiState.pendingClearUndo ?: return@LaunchedEffect
        val dayName = DateTimeFormatting.formatFullWeekday(pending.previousDraft.date.dayOfWeek, locale)
        val slotName = resources.getString(pending.previousDraft.slot.labelRes()).lowercase(locale)
        val message = resources.getString(R.string.plan_next_week_slot_cleared_snackbar, dayName, slotName)
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = undoLabel,
            withDismissAction = true,
            duration = SnackbarDuration.Short
        )
        when (result) {
            SnackbarResult.ActionPerformed -> callbacks.onUndoSlotClear()
            SnackbarResult.Dismissed -> callbacks.onDismissSlotClearUndo(pending.eventId)
        }
    }

    val handleBack = {
        when {
            uiState.swapOrigin != null -> callbacks.onCancelSwap()
            uiState.hasManualEdits -> showDiscardDialog = true
            else -> callbacks.onNavigateBack()
        }
    }

    BackHandler(enabled = uiState.swapOrigin != null || uiState.hasManualEdits) {
        handleBack()
    }

    val visibleDayIndex by remember(uiState.draft.days) {
        computedStateOf {
            listState.firstVisibleItemIndex.coerceIn(0, (uiState.draft.days.size - 1).coerceAtLeast(0))
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = morselScaffoldWindowInsets(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.plan_next_week_title),
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
                    val saveLabel = if (uiState.plannedSlotCount > 0) {
                        stringResource(R.string.plan_meal_save_count, uiState.plannedSlotCount)
                    } else {
                        stringResource(R.string.plan_next_week_save_changes)
                    }
                    FilledTonalButton(
                        onClick = { callbacks.onSave(false) },
                        enabled = uiState.canSave,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    ) {
                        Text(text = saveLabel)
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (showSaveAndShop && uiState.canSave && uiState.plannedSlotCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        OutlinedButton(
                            onClick = { callbacks.onSave(true) },
                            enabled = uiState.canSave,
                            modifier = Modifier
                                .widthIn(max = MaxContentWidth)
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_shopping_cart),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = stringResource(R.string.plan_next_week_save_and_shop))
                        }
                    }
                }
            }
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
                    .padding(innerPadding),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                WeekControlsHeader(
                    targetWeekStart = uiState.targetWeekStart,
                    targetWeekEnd = uiState.draft.targetWeekEnd,
                    todayYear = uiState.today.year,
                    sourceWeeksBack = uiState.sourceWeeksBack,
                    canStepBack = uiState.canStepBack,
                    canStepForward = uiState.canStepForward,
                    hasManualEdits = uiState.hasManualEdits,
                    locale = locale,
                    onStepWeek = { delta ->
                        if (uiState.hasManualEdits) {
                            pendingBaseChange = PendingBaseAction.StepWeek(delta)
                        } else {
                            callbacks.onStepTargetWeek(delta)
                        }
                    },
                    onPickStartDate = { showStartDatePicker = true },
                    onSelectBase = { weeksBack ->
                        if (uiState.hasManualEdits) {
                            pendingBaseChange = PendingBaseAction.ChangeBase(weeksBack)
                        } else {
                            callbacks.onSelectBaseSource(weeksBack)
                        }
                    },
                    onResetEdits = {
                        if (uiState.hasManualEdits) {
                            pendingBaseChange = PendingBaseAction.ResetEdits
                        } else {
                            callbacks.onResetEdits()
                        }
                    },
                    modifier = Modifier
                        .widthIn(max = MaxContentWidth)
                        .fillMaxWidth()
                )

                StickyDayJumpStrip(
                    days = uiState.draft.days,
                    selectedDayIndex = visibleDayIndex,
                    locale = locale,
                    onSelectDay = { index ->
                        coroutineScope.launch {
                            if (context.isReducedMotionEnabled()) {
                                listState.scrollToItem(index)
                            } else {
                                listState.animateScrollToItem(index)
                            }
                        }
                    },
                    listState = dayStripState,
                    modifier = Modifier
                        .widthIn(max = MaxContentWidth)
                        .fillMaxWidth()
                )

                val swapOrigin = uiState.swapOrigin
                val reducedMotion = context.isReducedMotionEnabled()
                CapturedAnimatedVisibility(
                    visible = swapOrigin != null,
                    enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
                    exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically()
                ) {
                    if (swapOrigin != null) {
                        val dayName = DateTimeFormatting.formatFullWeekday(swapOrigin.date.dayOfWeek, locale)
                        val slotName = stringResource(swapOrigin.slot.labelRes())
                        SwapModeBanner(
                            sourceLabel = "$dayName $slotName",
                            onCancel = callbacks.onCancelSwap,
                            modifier = Modifier
                                .widthIn(max = MaxContentWidth)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                swapAnnouncement?.let { announcement ->
                    Text(
                        text = announcement,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .widthIn(max = MaxContentWidth)
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                uiState.actionError?.let {
                    MorselErrorBanner(
                        message = stringResource(R.string.plan_next_week_save_error),
                        modifier = Modifier
                            .widthIn(max = MaxContentWidth)
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    )
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!uiState.hasAnyPreviousWeekHistory &&
                        uiState.sourceWeeksBack != null &&
                        uiState.plannedSlotCount == 0
                    ) {
                        item(key = "empty_history_hint") {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier
                                    .widthIn(max = MaxContentWidth)
                                    .fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.plan_next_week_empty_history_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                                )
                            }
                        }
                    }

                    itemsIndexed(
                        items = uiState.draft.days,
                        key = { _, day -> day.date.toString() }
                    ) { _, day ->
                        WeekDayPlanCard(
                            day = day,
                            today = uiState.today,
                            locale = locale,
                            swapOrigin = uiState.swapOrigin,
                            dayBalance = if (uiState.balanceHighlightsEnabled) uiState.dayBalances[day.date] else null,
                            slotBalances = if (uiState.balanceHighlightsEnabled) uiState.slotBalances else emptyMap(),
                            onTapSlot = { slot ->
                                val activeSwap = uiState.swapOrigin
                                if (activeSwap != null) {
                                    val originDayName =
                                        DateTimeFormatting.formatFullWeekday(activeSwap.date.dayOfWeek, locale)
                                    val originSlotName =
                                        resources.getString(activeSwap.slot.labelRes()).lowercase(locale)
                                    val targetDayName =
                                        DateTimeFormatting.formatFullWeekday(day.date.dayOfWeek, locale)
                                    val targetSlotName = resources.getString(slot.labelRes()).lowercase(locale)
                                    if (callbacks.onCompleteSwap(day.date, slot)) {
                                        swapAnnouncement = resources.getString(
                                            R.string.plan_next_week_swapped_announcement,
                                            originDayName,
                                            originSlotName,
                                            targetDayName,
                                            targetSlotName
                                        )
                                    }
                                } else if (day.isEditable) {
                                    editingSlotKey = WeekSlotKey(day.date, slot)
                                }
                            },
                            onStartSwap = { slot ->
                                swapAnnouncement = null
                                callbacks.onStartSwap(day.date, slot)
                            },
                            onClearSlot = { slot -> callbacks.onClearSlot(day.date, slot) },
                            modifier = Modifier
                                .widthIn(max = MaxContentWidth)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }

    val activeEditKey = editingSlotKey
    if (activeEditKey != null) {
        val activeSlotDraft = uiState.draft.days
            .firstOrNull { it.date == activeEditKey.date }
            ?.slots
            ?.get(activeEditKey.slot)
            ?: WeekSlotDraft(activeEditKey.date, activeEditKey.slot)
        EditWeekSlotSheet(
            slotDraft = activeSlotDraft,
            editableDays = uiState.draft.days,
            defaultSlotTime = uiState.defaultTimeFor(activeEditKey.slot),
            recentSuggestions = uiState.recentSuggestions,
            autocompleteSuggestions = uiState.autocompleteSuggestions,
            balanceHighlightsEnabled = uiState.balanceHighlightsEnabled,
            balanceParser = balanceParser,
            onAutocompleteQueryChange = { query, type ->
                callbacks.onSlotAutocompleteQueryChange(query, type, activeEditKey.slot)
            },
            onBuildAutocompleteInsert = callbacks.onBuildAutocompleteInsert,
            onApply = { items, time, repeatDates ->
                callbacks.onSaveSlotEdits(activeEditKey.date, activeEditKey.slot, items, time, repeatDates)
                editingSlotKey = null
            },
            onClear = {
                callbacks.onClearSlot(activeEditKey.date, activeEditKey.slot)
                editingSlotKey = null
            },
            onDismiss = { editingSlotKey = null }
        )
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

    if (showStartDatePicker) {
        PlanStartDateDialog(
            startDate = uiState.targetWeekStart,
            earliest = uiState.today,
            latest = uiState.latestStartDate,
            onSelect = { date ->
                showStartDatePicker = false
                when {
                    date == uiState.targetWeekStart -> Unit
                    uiState.hasManualEdits -> pendingBaseChange = PendingBaseAction.ChangeStartDate(date)
                    else -> changeStartDate(date)
                }
            },
            onDismiss = { showStartDatePicker = false }
        )
    }

    val pendingBase = pendingBaseChange
    if (pendingBase != null) {
        AlertDialog(
            onDismissRequest = { pendingBaseChange = null },
            title = { Text(text = stringResource(R.string.plan_next_week_replace_edits_title)) },
            text = { Text(text = stringResource(R.string.plan_next_week_replace_edits_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingBaseChange = null
                        when (pendingBase) {
                            is PendingBaseAction.ChangeBase -> callbacks.onSelectBaseSource(pendingBase.sourceWeeksBack)
                            is PendingBaseAction.StepWeek -> callbacks.onStepTargetWeek(pendingBase.deltaWeeks)
                            is PendingBaseAction.ChangeStartDate -> changeStartDate(pendingBase.date)
                            PendingBaseAction.ResetEdits -> callbacks.onResetEdits()
                        }
                    }
                ) {
                    Text(text = stringResource(R.string.plan_next_week_replace_edits_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingBaseChange = null }) {
                    Text(text = stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

private sealed interface PendingBaseAction {
    data class ChangeBase(val sourceWeeksBack: Int?) : PendingBaseAction
    data class StepWeek(val deltaWeeks: Int) : PendingBaseAction
    data class ChangeStartDate(val date: LocalDate) : PendingBaseAction
    data object ResetEdits : PendingBaseAction
}

@MorselPreviewLightDark
@Composable
private fun PlanNextWeekPreview() {
    val start = LocalDate.of(2026, 11, 30)
    val days = (0L..6L).map { offset ->
        val date = start.plusDays(offset)
        WeekDayDraft(
            date = date,
            isEditable = true,
            slots = mapOf(
                EntrySlot.BREAKFAST to WeekSlotDraft(
                    date = date,
                    slot = EntrySlot.BREAKFAST,
                    items = listOf(
                        PlannedItemInput(ItemType.FOOD, "Granola, blueberries, and greek yogurt"),
                        PlannedItemInput(ItemType.DRINK, "Black coffee")
                    ),
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                ),
                EntrySlot.LUNCH to WeekSlotDraft(
                    date = date,
                    slot = EntrySlot.LUNCH,
                    items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken grain bowl")),
                    source = WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                ),
                EntrySlot.DINNER to WeekSlotDraft(date = date, slot = EntrySlot.DINNER)
            )
        )
    }
    PlanNextWeekScreen(
        uiState = PlanNextWeekUiState(
            isLoading = false,
            today = LocalDate.of(2026, 11, 26),
            firstDayOfWeek = DayOfWeek.MONDAY,
            currentWeekStart = LocalDate.of(2026, 11, 23),
            targetWeekStart = start,
            draft = WeekPlanDraft(start, 1, days),
            hasUnsavedChanges = true
        ),
        callbacks = PlanNextWeekCallbacks()
    )
}
