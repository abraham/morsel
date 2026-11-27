package fyi.morsel.ui.plan

import androidx.activity.compose.BackHandler
import androidx.compose.animation.CapturedAnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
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
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceStatus
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.ui.balance.DayBalanceStrip
import fyi.morsel.ui.balance.HighlightedFoodText
import fyi.morsel.ui.balance.MiniPlateIndicator
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.MaxContentWidth
import fyi.morsel.ui.common.MorselCard
import fyi.morsel.ui.common.MorselErrorBanner
import fyi.morsel.ui.common.labelRes
import fyi.morsel.ui.common.morselScaffoldWindowInsets
import fyi.morsel.ui.log.isReducedMotionEnabled
import fyi.morsel.ui.theme.MorselTheme
import fyi.morsel.ui.theme.tabularNumbers
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import kotlinx.coroutines.launch

private val MAIN_ENTRY_SLOTS = listOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)
private val SNACK_ENTRY_SLOTS = listOf(EntrySlot.MORNING_SNACK, EntrySlot.AFTERNOON_SNACK)

@Immutable
data class PlanNextWeekCallbacks(
    val onStepTargetWeek: (Int) -> Unit = {},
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
    val onNavigateBack: () -> Unit = {}
)

@Composable
fun PlanNextWeekScreen(
    uiState: PlanNextWeekUiState,
    callbacks: PlanNextWeekCallbacks,
    modifier: Modifier = Modifier,
    balanceParser: MealBalanceParser? = null,
    showSaveAndShop: Boolean = false
) {
    val context = LocalContext.current
    val locale = LocalLocale.current.platformLocale
    val resources = LocalResources.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    var editingSlotKey by remember { mutableStateOf<WeekSlotKey?>(null) }
    var showDiscardDialog by rememberSaveable { mutableStateOf(false) }
    var pendingBaseChange by remember { mutableStateOf<PendingBaseAction?>(null) }
    var swapAnnouncement by remember { mutableStateOf<String?>(null) }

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
            Box(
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
    data object ResetEdits : PendingBaseAction
}

@Composable
private fun WeekControlsHeader(
    targetWeekStart: LocalDate,
    targetWeekEnd: LocalDate,
    todayYear: Int,
    sourceWeeksBack: Int?,
    canStepBack: Boolean,
    canStepForward: Boolean,
    hasManualEdits: Boolean,
    locale: Locale,
    onStepWeek: (Int) -> Unit,
    onSelectBase: (Int?) -> Unit,
    onResetEdits: () -> Unit,
    modifier: Modifier = Modifier
) {
    var baseMenuExpanded by remember { mutableStateOf(false) }
    val rangeLabel = DateTimeFormatting.formatWeekRange(
        weekStart = targetWeekStart,
        weekEnd = targetWeekEnd,
        currentYear = todayYear,
        locale = locale
    )
    val baseLabel = when (sourceWeeksBack) {
        1 -> stringResource(R.string.plan_next_week_base_last_week)
        2 -> stringResource(R.string.plan_next_week_base_two_weeks_ago)
        else -> stringResource(R.string.plan_next_week_base_blank)
    }

    Row(
        modifier = modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onStepWeek(-1) }, enabled = canStepBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.plan_next_week_prev_week_cd)
                )
            }
            Text(
                text = rangeLabel,
                style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(onClick = { onStepWeek(1) }, enabled = canStepForward) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.plan_next_week_next_week_cd)
                )
            }
        }

        Box {
            TextButton(
                onClick = { baseMenuExpanded = true },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.plan_next_week_base_chip, baseLabel),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            DropdownMenu(
                expanded = baseMenuExpanded,
                onDismissRequest = { baseMenuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_last_week)) },
                    trailingIcon = if (sourceWeeksBack == 1) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(1)
                    }
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_two_weeks_ago)) },
                    trailingIcon = if (sourceWeeksBack == 2) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(2)
                    }
                )
                DropdownMenuItem(
                    text = { Text(text = stringResource(R.string.plan_next_week_base_blank)) },
                    trailingIcon = if (sourceWeeksBack == null) {
                        { Icon(imageVector = Icons.Filled.Check, contentDescription = null) }
                    } else {
                        null
                    },
                    onClick = {
                        baseMenuExpanded = false
                        onSelectBase(null)
                    }
                )
                if (hasManualEdits) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.plan_next_week_reset_edits)) },
                        onClick = {
                            baseMenuExpanded = false
                            onResetEdits()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun StickyDayJumpStrip(
    days: List<WeekDayDraft>,
    selectedDayIndex: Int,
    locale: Locale,
    onSelectDay: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyRow(
        modifier = modifier.padding(bottom = 6.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        itemsIndexed(days, key = { _, day -> "strip_${day.date}" }) { index, day ->
            val isSelected = index == selectedDayIndex
            val shortWeekday = DateTimeFormatting.formatShortWeekday(day.date.dayOfWeek, locale)
            val fullDate = DateTimeFormatting.formatFullDate(day.date, locale)
            val pillCd = pluralStringResource(
                R.plurals.plan_next_week_day_strip_cd,
                day.populatedSlotCount,
                fullDate,
                day.populatedSlotCount
            )
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = when {
                    isSelected -> MaterialTheme.colorScheme.secondaryContainer
                    day.isEditable -> MaterialTheme.colorScheme.surfaceContainerLow
                    else -> MaterialTheme.colorScheme.surfaceContainerLowest
                },
                border = if (isSelected) {
                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                } else {
                    null
                },
                modifier = Modifier
                    .defaultMinSize(minWidth = 52.dp, minHeight = 56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = { onSelectDay(index) })
                    .semantics(mergeDescendants = true) {
                        contentDescription = pillCd
                        selected = isSelected
                    }
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = shortWeekday,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = day.date.dayOfMonth.toString(),
                        style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        } else if (day.isEditable) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        }
                    )
                    Text(
                        text = if (day.populatedSlotCount > 0) day.populatedSlotCount.toString() else "·",
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        color = if (day.populatedSlotCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SwapModeBanner(sourceLabel: String, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.plan_next_week_swap_banner, sourceLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
            TextButton(
                onClick = onCancel,
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            ) {
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}

@Composable
private fun WeekDayPlanCard(
    day: WeekDayDraft,
    today: LocalDate,
    locale: Locale,
    swapOrigin: WeekSlotKey?,
    dayBalance: DayBalanceSummary?,
    slotBalances: Map<WeekSlotKey, SlotBalanceSummary>,
    onTapSlot: (EntrySlot) -> Unit,
    onStartSwap: (EntrySlot) -> Unit,
    onClearSlot: (EntrySlot) -> Unit,
    modifier: Modifier = Modifier
) {
    val dayTitle = "${DateTimeFormatting.formatFullWeekday(day.date.dayOfWeek, locale)}, " +
        DateTimeFormatting.formatMonthDay(day.date, includeYear = day.date.year != today.year, locale = locale)
    val populatedSnacks = SNACK_ENTRY_SLOTS.filter { slot ->
        day.slots[slot]?.isEmpty == false
    }
    val visibleSlots = MAIN_ENTRY_SLOTS + populatedSnacks
    val availableSnacksToAdd = SNACK_ENTRY_SLOTS.filter { it !in populatedSnacks }
    var snackMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = dayTitle,
                style = MaterialTheme.typography.titleSmall,
                color = if (day.isEditable) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.semantics { heading() }
            )
            if (!day.isEditable) {
                Text(
                    text = stringResource(R.string.plan_next_week_past_day_label),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (day.isEditable && dayBalance != null) {
            DayBalanceStrip(summary = dayBalance, onClick = null)
        }

        if (day.isEditable) {
            MorselCard(
                contentPadding = PaddingValues(vertical = 4.dp),
                verticalSpacing = 0.dp
            ) {
                visibleSlots.forEachIndexed { idx, slot ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                    val slotDraft = day.slots[slot] ?: WeekSlotDraft(day.date, slot)
                    val slotKey = WeekSlotKey(day.date, slot)
                    val isSwapSource = swapOrigin == slotKey
                    WeekSlotRow(
                        slotDraft = slotDraft,
                        slotBalance = slotBalances[slotKey],
                        isSwapMode = swapOrigin != null,
                        isSwapSource = isSwapSource,
                        onTap = { onTapSlot(slot) },
                        onSwap = { onStartSwap(slot) },
                        onClear = { onClearSlot(slot) }
                    )
                }

                if (availableSnacksToAdd.isNotEmpty() && swapOrigin == null) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    Box(modifier = Modifier.padding(horizontal = 8.dp)) {
                        TextButton(
                            onClick = {
                                if (availableSnacksToAdd.size == 1) {
                                    onTapSlot(availableSnacksToAdd.single())
                                } else {
                                    snackMenuExpanded = true
                                }
                            },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(text = stringResource(R.string.plan_next_week_add_snack))
                        }
                        DropdownMenu(
                            expanded = snackMenuExpanded,
                            onDismissRequest = { snackMenuExpanded = false }
                        ) {
                            availableSnacksToAdd.forEach { snackSlot ->
                                DropdownMenuItem(
                                    text = { Text(text = stringResource(snackSlot.labelRes())) },
                                    onClick = {
                                        snackMenuExpanded = false
                                        onTapSlot(snackSlot)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekSlotRow(
    slotDraft: WeekSlotDraft,
    slotBalance: SlotBalanceSummary?,
    isSwapMode: Boolean,
    isSwapSource: Boolean,
    onTap: () -> Unit,
    onSwap: () -> Unit,
    onClear: () -> Unit
) {
    val slotLabel = stringResource(slotDraft.slot.labelRes())
    val provenanceLabel = when (slotDraft.source) {
        WeekSlotSeedSource.EXISTING_TARGET_PLAN -> stringResource(R.string.plan_next_week_source_existing)

        WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED,
        WeekSlotSeedSource.PREVIOUS_WEEK_PLANNED,
        WeekSlotSeedSource.PREVIOUS_WEEK_INFERRED -> stringResource(R.string.plan_next_week_source_last_week)

        WeekSlotSeedSource.USER_EDITED,
        WeekSlotSeedSource.EMPTY -> null
    }
    val swapCd = stringResource(R.string.plan_next_week_swap_slot_cd, slotLabel)
    val clearCd = stringResource(R.string.plan_next_week_clear_slot_cd, slotLabel)

    val rowBackground = if (isSwapSource) {
        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    Surface(color = rowBackground) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(role = Role.Button, onClick = onTap)
                .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = slotLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (slotBalance != null &&
                        slotBalance.status != SlotBalanceStatus.SNACK_OR_DRINK &&
                        slotBalance.status != SlotBalanceStatus.UNCLASSIFIED
                    ) {
                        MiniPlateIndicator(
                            coveredSections = slotBalance.coveredSections,
                            hasVegetables = PlateCategory.VEGETABLES in slotBalance.coveredCategories,
                            hasFruits = PlateCategory.FRUITS in slotBalance.coveredCategories,
                            size = 16.dp,
                            includeSemantics = false
                        )
                    }
                    if (provenanceLabel != null) {
                        Text(
                            text = "· $provenanceLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (slotDraft.isEmpty) {
                    val emptyLabelRes = if (isSwapMode) {
                        R.string.plan_next_week_tap_to_swap_here
                    } else {
                        R.string.plan_next_week_slot_empty
                    }
                    Text(
                        text = stringResource(emptyLabelRes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    )
                } else {
                    slotDraft.items.forEachIndexed { idx, item ->
                        val parsedItem = slotBalance?.parsedItems?.getOrNull(idx)
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (item.type == ItemType.DRINK) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_drink),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .padding(top = 3.dp)
                                        .size(14.dp)
                                )
                            }
                            HighlightedFoodText(
                                description = item.description,
                                parsedItem = parsedItem,
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (!isSwapMode && !slotDraft.isEmpty) {
                IconButton(onClick = onSwap) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = swapCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onClear) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = clearCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(12.dp))
            }
        }
    }
}

@PreviewLightDark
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
    MorselTheme(dynamicColor = false) {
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
}
