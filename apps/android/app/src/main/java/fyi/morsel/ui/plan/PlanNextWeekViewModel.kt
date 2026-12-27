package fyi.morsel.ui.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.NextWeekPlanSeedBuilder
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekPlanDraft
import fyi.morsel.data.WeekPlanSaveResult
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.data.autocomplete.ActiveClauseParser
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.meals.SavedMealQuickPickRanker
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderStore
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class WeekSlotKey(val date: LocalDate, val slot: EntrySlot)

data class PendingSlotClearUndo(val eventId: Long, val previousDraft: WeekSlotDraft)

enum class PlanNextWeekError {
    SaveFailed
}

data class PlanNextWeekUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val isSaving: Boolean = false,
    val today: LocalDate = LocalDate.EPOCH,
    val firstDayOfWeek: DayOfWeek = DayOfWeek.SUNDAY,
    val currentWeekStart: LocalDate = LocalDate.EPOCH,
    val targetWeekStart: LocalDate = LocalDate.EPOCH,
    val sourceWeeksBack: Int? = 1,
    val draft: WeekPlanDraft = WeekPlanDraft(
        targetWeekStart = LocalDate.EPOCH,
        sourceWeeksBack = 1,
        days = emptyList()
    ),
    val hasManualEdits: Boolean = false,
    val hasUnsavedChanges: Boolean = false,
    val canStepBack: Boolean = false,
    val canStepForward: Boolean = true,
    val swapOrigin: WeekSlotKey? = null,
    val pendingClearUndo: PendingSlotClearUndo? = null,
    val slotReminderTimes: Map<EntrySlot, LocalTime> = emptyMap(),
    val recentSuggestions: List<RecentMealSuggestion> = emptyList(),
    val autocompleteSuggestions: List<FoodAutocompleteSuggestion> = emptyList(),
    val balanceHighlightsEnabled: Boolean = true,
    val balanceParser: MealBalanceParser? = null,
    val dayBalances: Map<LocalDate, DayBalanceSummary> = emptyMap(),
    val slotBalances: Map<WeekSlotKey, SlotBalanceSummary> = emptyMap(),
    val hasAnyPreviousWeekHistory: Boolean = true,
    val actionError: PlanNextWeekError? = null
) {
    val plannedSlotCount: Int
        get() = draft.editablePopulatedSlots.size

    /** The latest day a plan may start on. */
    val latestStartDate: LocalDate
        get() = currentWeekStart.plusWeeks(MAX_WEEKS_AHEAD)

    val canSave: Boolean
        get() = !isLoading && !loadError && !isSaving && hasUnsavedChanges

    fun defaultTimeFor(slot: EntrySlot): LocalTime = slotReminderTimes[slot] ?: slot.defaultTime

    companion object {
        const val MAX_WEEKS_AHEAD = 4L
    }
}

sealed interface PlanNextWeekEvent {
    data class Saved(val result: WeekPlanSaveResult, val targetWeekStart: LocalDate, val openShoppingList: Boolean) :
        PlanNextWeekEvent
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class PlanNextWeekViewModel(
    initialTargetWeekStartIso: String?,
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository,
    private val mealReminderStore: MealReminderStore = InMemoryMealReminderStore(),
    private val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val savedMealRepository: SavedMealRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val today: LocalDate = clock.instant().atZone(zoneId).toLocalDate()
    private val firstDayOfWeek: DayOfWeek = WeekFields.of(locale).firstDayOfWeek
    private val currentWeekStart: LocalDate = NextWeekPlanSeedBuilder.weekStart(today, firstDayOfWeek)
    private val maxWeekStart: LocalDate = currentWeekStart.plusWeeks(PlanNextWeekUiState.MAX_WEEKS_AHEAD)

    private val initialTargetWeekStart: LocalDate = initialTargetWeekStartIso
        ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?.let { parsed -> NextWeekPlanSeedBuilder.weekStart(parsed, firstDayOfWeek) }
        ?.coerceIn(currentWeekStart, maxWeekStart)
        ?: NextWeekPlanSeedBuilder.defaultTargetWeekStart(today, firstDayOfWeek)

    private val _uiState = MutableStateFlow(
        PlanNextWeekUiState(
            isLoading = true,
            today = today,
            firstDayOfWeek = firstDayOfWeek,
            currentWeekStart = currentWeekStart,
            targetWeekStart = initialTargetWeekStart,
            canStepBack = canStartOn(initialTargetWeekStart.minusWeeks(1)),
            canStepForward = canStartOn(initialTargetWeekStart.plusWeeks(1))
        )
    )
    val uiState: StateFlow<PlanNextWeekUiState> = _uiState.asStateFlow()

    private val _events = Channel<PlanNextWeekEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var cachedLoggedEntries: List<LogEntry> = emptyList()
    private var cachedPlannedEntries: List<PlannedEntry> = emptyList()
    private var persistedTargetSignature: Map<WeekSlotKey, SlotSignature> = emptyMap()
    private var nextUndoEventId = 0L
    private var loadJob: Job? = null
    private var balanceJob: Job? = null

    private val autocompleteQuery = MutableStateFlow<FoodAutocompleteRequest?>(null)
    private val currentDraftFlow = MutableStateFlow<WeekPlanDraft?>(null)

    init {
        observeAutocomplete()
        observeLiveMealBalance()
        loadInitialData(targetWeekStart = initialTargetWeekStart, sourceWeeksBack = 1)
    }

    fun onStepTargetWeek(deltaWeeks: Int) {
        val current = _uiState.value
        if (current.isSaving) return
        val nextStart = current.targetWeekStart.plusWeeks(deltaWeeks.toLong())
        if (nextStart == current.targetWeekStart || !canStartOn(nextStart)) return
        loadWeekFromCacheOrReload(targetWeekStart = nextStart, sourceWeeksBack = current.sourceWeeksBack)
    }

    /** Plans the 7 days from [date], which doesn't have to be the first day of a calendar week. */
    fun onStartDateChange(date: LocalDate) {
        val current = _uiState.value
        if (current.isSaving) return
        val start = date.coerceIn(today, maxWeekStart)
        if (start == current.targetWeekStart) return
        loadWeekFromCacheOrReload(targetWeekStart = start, sourceWeeksBack = current.sourceWeeksBack)
    }

    /** Whether the 7 days from [start] still include today or a later day, and don't start too far ahead. */
    private fun canStartOn(start: LocalDate): Boolean =
        !start.plusDays(WeekPlanDraft.DAYS_IN_WEEK - 1L).isBefore(today) && !start.isAfter(maxWeekStart)

    fun onSelectBaseSource(sourceWeeksBack: Int?) {
        val current = _uiState.value
        if (current.isSaving) return
        rebuildDraft(
            targetWeekStart = current.targetWeekStart,
            sourceWeeksBack = sourceWeeksBack,
            preserveExistingTargetPlans = sourceWeeksBack != null
        )
    }

    fun onResetEdits() {
        val current = _uiState.value
        if (current.isSaving) return
        rebuildDraft(
            targetWeekStart = current.targetWeekStart,
            sourceWeeksBack = current.sourceWeeksBack,
            preserveExistingTargetPlans = current.sourceWeeksBack != null
        )
    }

    fun onSaveSlotEdits(
        date: LocalDate,
        slot: EntrySlot,
        items: List<PlannedItemInput>,
        plannedTime: LocalTime?,
        repeatDates: Set<LocalDate> = emptySet()
    ) {
        val cleanedItems = items
            .map { it.copy(description = it.description.trim()) }
            .filter { it.description.isNotEmpty() }
        val targetDates = (repeatDates + date).toSet()

        updateDraft(markManualEdit = true) { draft ->
            val updatedDays = draft.days.map { day ->
                if (!day.isEditable || day.date !in targetDates) {
                    day
                } else {
                    val updatedSlot = if (cleanedItems.isEmpty()) {
                        WeekSlotDraft(
                            date = day.date,
                            slot = slot,
                            items = emptyList(),
                            plannedTime = null,
                            source = WeekSlotSeedSource.EMPTY
                        )
                    } else {
                        WeekSlotDraft(
                            date = day.date,
                            slot = slot,
                            items = cleanedItems,
                            plannedTime = plannedTime,
                            source = WeekSlotSeedSource.USER_EDITED
                        )
                    }
                    day.copy(slots = day.slots + (slot to updatedSlot))
                }
            }
            draft.copy(days = updatedDays)
        }
    }

    fun onClearSlot(date: LocalDate, slot: EntrySlot) {
        val currentDay = _uiState.value.draft.days.firstOrNull { it.date == date } ?: return
        if (!currentDay.isEditable) return
        val existing = currentDay.slots[slot] ?: return
        if (existing.isEmpty) return

        val undoEvent = PendingSlotClearUndo(
            eventId = ++nextUndoEventId,
            previousDraft = existing
        )
        updateDraft(markManualEdit = true, pendingClearUndo = undoEvent) { draft ->
            draft.copy(
                days = draft.days.map { day ->
                    if (day.date != date) {
                        day
                    } else {
                        day.copy(
                            slots = day.slots + (
                                slot to WeekSlotDraft(
                                    date = date,
                                    slot = slot,
                                    items = emptyList(),
                                    plannedTime = null,
                                    source = WeekSlotSeedSource.EMPTY
                                )
                                )
                        )
                    }
                }
            )
        }
    }

    fun onUndoSlotClear() {
        val pending = _uiState.value.pendingClearUndo ?: return
        val restored = pending.previousDraft
        updateDraft(markManualEdit = true, pendingClearUndo = null) { draft ->
            draft.copy(
                days = draft.days.map { day ->
                    if (day.date != restored.date || !day.isEditable) {
                        day
                    } else {
                        day.copy(slots = day.slots + (restored.slot to restored))
                    }
                }
            )
        }
    }

    fun onDismissSlotClearUndo(eventId: Long) {
        _uiState.update { state ->
            if (state.pendingClearUndo?.eventId == eventId) {
                state.copy(pendingClearUndo = null)
            } else {
                state
            }
        }
    }

    fun onStartSwap(date: LocalDate, slot: EntrySlot) {
        val day = _uiState.value.draft.days.firstOrNull { it.date == date } ?: return
        if (!day.isEditable) return
        _uiState.update { it.copy(swapOrigin = WeekSlotKey(date, slot)) }
    }

    fun onCancelSwap() {
        _uiState.update { it.copy(swapOrigin = null) }
    }

    fun onCompleteSwap(targetDate: LocalDate, targetSlot: EntrySlot): Boolean {
        val origin = _uiState.value.swapOrigin ?: return false
        val target = WeekSlotKey(targetDate, targetSlot)
        if (origin == target) {
            _uiState.update { it.copy(swapOrigin = null) }
            return false
        }
        val originDay = _uiState.value.draft.days.firstOrNull { it.date == origin.date }
        val targetDay = _uiState.value.draft.days.firstOrNull { it.date == target.date }
        if (originDay == null || targetDay == null || !originDay.isEditable || !targetDay.isEditable) {
            _uiState.update { it.copy(swapOrigin = null) }
            return false
        }

        val originDraft = originDay.slots[origin.slot] ?: WeekSlotDraft(origin.date, origin.slot)
        val targetDraft = targetDay.slots[target.slot] ?: WeekSlotDraft(target.date, target.slot)

        updateDraft(markManualEdit = true, clearSwapOrigin = true) { draft ->
            draft.copy(
                days = draft.days.map { day ->
                    var nextSlots = day.slots
                    if (day.date == origin.date) {
                        nextSlots = nextSlots + (
                            origin.slot to WeekSlotDraft(
                                date = origin.date,
                                slot = origin.slot,
                                items = targetDraft.items,
                                plannedTime = targetDraft.plannedTime,
                                source = if (targetDraft.isEmpty) {
                                    WeekSlotSeedSource.EMPTY
                                } else {
                                    WeekSlotSeedSource.USER_EDITED
                                }
                            )
                            )
                    }
                    if (day.date == target.date) {
                        nextSlots = nextSlots + (
                            target.slot to WeekSlotDraft(
                                date = target.date,
                                slot = target.slot,
                                items = originDraft.items,
                                plannedTime = originDraft.plannedTime,
                                source = if (originDraft.isEmpty) {
                                    WeekSlotSeedSource.EMPTY
                                } else {
                                    WeekSlotSeedSource.USER_EDITED
                                }
                            )
                            )
                    }
                    day.copy(slots = nextSlots)
                }
            )
        }
        return true
    }

    fun onSlotAutocompleteQueryChange(query: String?, itemType: ItemType, slot: EntrySlot) {
        if (query == null) {
            autocompleteQuery.value = null
            _uiState.update { it.copy(autocompleteSuggestions = emptyList()) }
            return
        }
        autocompleteQuery.value = FoodAutocompleteRequest(
            query = query,
            context = FoodAutocompleteQueryContext(
                itemType = itemType,
                slot = slot,
                surface = FoodAutocompleteSurface.MEAL_PLAN
            )
        )
    }

    fun buildAutocompleteInsertText(currentText: String, suggestion: FoodAutocompleteSuggestion): String =
        if (suggestion.insertText.isNotBlank()) {
            suggestion.insertText
        } else {
            ActiveClauseParser.parse(currentText).buildInsertText(suggestion.displayText)
        }

    fun save(openShoppingList: Boolean = false) {
        var snapshot: PlanNextWeekUiState? = null
        _uiState.update { current ->
            val editableDays = current.draft.days.filter { it.isEditable }
            if (!current.canSave || editableDays.isEmpty()) {
                current
            } else {
                snapshot = current
                current.copy(isSaving = true, actionError = null, swapOrigin = null)
            }
        }
        val state = snapshot ?: return

        val editableDays = state.draft.days.filter { it.isEditable }
        val startDate = editableDays.first().date
        val endDate = editableDays.last().date
        val entriesToSave = state.draft.editablePopulatedSlots

        viewModelScope.launch {
            try {
                val result = plannedEntryRepository.replaceWeekPlan(
                    startDate = startDate,
                    endDate = endDate,
                    entries = entriesToSave
                )
                _events.send(
                    PlanNextWeekEvent.Saved(
                        result = result,
                        targetWeekStart = state.targetWeekStart,
                        openShoppingList = openShoppingList
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = PlanNextWeekError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun retryLoad() {
        val current = _uiState.value
        if (!current.loadError) return
        _uiState.update { it.copy(isLoading = true, loadError = false) }
        loadInitialData(targetWeekStart = current.targetWeekStart, sourceWeeksBack = current.sourceWeeksBack)
    }

    private fun loadInitialData(targetWeekStart: LocalDate, sourceWeeksBack: Int?) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val reminderTimes = try {
                val schedule = mealReminderStore.getSchedule()
                EntrySlot.entries.associateWith { slot ->
                    schedule.configFor(
                        fyi.morsel.data.notifications.MealReminderSlot.fromEntrySlot(slot)
                    ).time
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
            val rawRecent = try {
                plannedEntryRepository.getRecentMealSuggestions(zoneId = zoneId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val savedSummaries = try {
                savedMealRepository?.observeMealSummaries()?.first().orEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val recent = SavedMealQuickPickRanker.mergeForPlanning(
                summaries = savedSummaries,
                recentSuggestions = rawRecent,
                activeSlot = null,
                limit = 16
            )
            val queryStartDate = currentWeekStart.minusWeeks(2)
            val queryEndDate = maxWeekStart.plusDays(6)

            val (entries, plans) = try {
                entryRepository.observeEntriesInDateRange(queryStartDate, queryEndDate).first() to
                    plannedEntryRepository.observePlannedEntriesInDateRange(queryStartDate, queryEndDate).first()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isLoading = false, loadError = true) }
                return@launch
            }

            cachedLoggedEntries = entries
            cachedPlannedEntries = plans

            _uiState.update { state ->
                state.copy(
                    loadError = false,
                    slotReminderTimes = reminderTimes,
                    recentSuggestions = recent
                )
            }

            rebuildDraft(
                targetWeekStart = targetWeekStart,
                sourceWeeksBack = sourceWeeksBack,
                preserveExistingTargetPlans = sourceWeeksBack != null
            )
        }
    }

    private fun loadWeekFromCacheOrReload(targetWeekStart: LocalDate, sourceWeeksBack: Int?) {
        rebuildDraft(
            targetWeekStart = targetWeekStart,
            sourceWeeksBack = sourceWeeksBack,
            preserveExistingTargetPlans = sourceWeeksBack != null
        )
    }

    private fun rebuildDraft(targetWeekStart: LocalDate, sourceWeeksBack: Int?, preserveExistingTargetPlans: Boolean) {
        val draft = NextWeekPlanSeedBuilder.build(
            targetWeekStart = targetWeekStart,
            today = today,
            zoneId = zoneId,
            loggedEntries = cachedLoggedEntries,
            plannedEntries = cachedPlannedEntries,
            sourceWeeksBack = sourceWeeksBack,
            preserveExistingTargetPlans = preserveExistingTargetPlans
        )

        val weekEnd = draft.targetWeekEnd
        persistedTargetSignature = cachedPlannedEntries
            .filter {
                it.status == PlannedEntryStatus.PLANNED &&
                    !it.plannedDate.isBefore(targetWeekStart) &&
                    !it.plannedDate.isAfter(weekEnd) &&
                    !it.plannedDate.isBefore(today)
            }
            .associate { plan ->
                WeekSlotKey(plan.plannedDate, plan.slot) to SlotSignature(
                    items = plan.items
                        .sortedBy { it.position }
                        .map { PlannedItemInput(it.type, it.description.trim()) },
                    plannedTime = plan.plannedTime
                )
            }

        val hasPreviousHistory = draft.days.any { day ->
            day.slots.values.any {
                it.source == WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED ||
                    it.source == WeekSlotSeedSource.PREVIOUS_WEEK_PLANNED ||
                    it.source == WeekSlotSeedSource.PREVIOUS_WEEK_INFERRED
            }
        }

        val hasChanges = computeDraftSignature(draft) != persistedTargetSignature
        _uiState.update { state ->
            state.copy(
                isLoading = false,
                targetWeekStart = targetWeekStart,
                sourceWeeksBack = sourceWeeksBack,
                draft = draft,
                hasManualEdits = false,
                hasUnsavedChanges = hasChanges,
                canStepBack = canStartOn(targetWeekStart.minusWeeks(1)),
                canStepForward = canStartOn(targetWeekStart.plusWeeks(1)),
                swapOrigin = null,
                pendingClearUndo = null,
                hasAnyPreviousWeekHistory = hasPreviousHistory,
                actionError = null
            )
        }
        currentDraftFlow.value = draft
    }

    private fun updateDraft(
        markManualEdit: Boolean,
        clearSwapOrigin: Boolean = false,
        pendingClearUndo: PendingSlotClearUndo? = _uiState.value.pendingClearUndo,
        transform: (WeekPlanDraft) -> WeekPlanDraft
    ) {
        val nextDraft = transform(_uiState.value.draft)
        val hasChanges = computeDraftSignature(nextDraft) != persistedTargetSignature
        _uiState.update { state ->
            state.copy(
                draft = nextDraft,
                hasManualEdits = state.hasManualEdits || markManualEdit,
                hasUnsavedChanges = hasChanges,
                swapOrigin = if (clearSwapOrigin) null else state.swapOrigin,
                pendingClearUndo = pendingClearUndo,
                actionError = null
            )
        }
        currentDraftFlow.value = nextDraft
    }

    private fun computeDraftSignature(draft: WeekPlanDraft): Map<WeekSlotKey, SlotSignature> =
        draft.editablePopulatedSlots.associate { slotDraft ->
            WeekSlotKey(slotDraft.date, slotDraft.slot) to SlotSignature(
                items = slotDraft.items.map { it.copy(description = it.description.trim()) },
                plannedTime = slotDraft.plannedTime
            )
        }

    private fun observeAutocomplete() {
        val repo = foodAutocompleteRepository ?: return
        viewModelScope.launch {
            repo.observeSuggestionsFor(autocompleteQuery)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(emptyList())
                }
                .collect { suggestions ->
                    _uiState.update { it.copy(autocompleteSuggestions = suggestions) }
                }
        }
    }

    private fun observeLiveMealBalance() {
        val engine = mealBalanceEngine ?: return
        balanceJob?.cancel()
        balanceJob = viewModelScope.launch {
            try {
                mealBalancePreferencesStore.getPreferences()
                engine.warmUp()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort warm-up; live balance remains optional.
            }
            combine(
                currentDraftFlow.debounce(LIVE_BALANCE_DEBOUNCE_MS),
                mealBalancePreferencesStore.preferences,
                engine.parser,
                mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides())
            ) { draft, prefs, parser, storedOverrides ->
                if (!prefs.highlightsEnabled || draft == null) {
                    BalanceProjection(
                        enabled = prefs.highlightsEnabled,
                        parser = parser,
                        dayBalances = emptyMap(),
                        slotBalances = emptyMap()
                    )
                } else {
                    val overrides = storedOverrides.forLoggedItems(emptyMap())
                    val dayBalances = LinkedHashMap<LocalDate, DayBalanceSummary>()
                    val slotBalances = LinkedHashMap<WeekSlotKey, SlotBalanceSummary>()
                    for (day in draft.days) {
                        val daySlots = ArrayList<SlotBalanceSummary>()
                        for (slot in EntrySlot.entries) {
                            val slotDraft = day.slots[slot] ?: continue
                            if (slotDraft.isEmpty) continue
                            val parsedItems = slotDraft.items.map { item ->
                                parser.parseItem(
                                    description = item.description,
                                    itemType = item.type,
                                    itemId = null,
                                    overrides = overrides
                                )
                            }
                            val slotSummary = MealBalanceCalculator.evaluateSlot(slot, parsedItems)
                            slotBalances[WeekSlotKey(day.date, slot)] = slotSummary
                            daySlots += slotSummary
                        }
                        if (daySlots.isNotEmpty()) {
                            dayBalances[day.date] = MealBalanceCalculator.evaluateDaySlots(day.date, daySlots)
                        }
                    }
                    BalanceProjection(
                        enabled = true,
                        parser = parser,
                        dayBalances = dayBalances,
                        slotBalances = slotBalances
                    )
                }
            }
                .distinctUntilChanged()
                .flowOn(computationDispatcher)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(BalanceProjection(enabled = false, parser = null, emptyMap(), emptyMap()))
                }
                .collect { projection ->
                    _uiState.update { state ->
                        state.copy(
                            balanceHighlightsEnabled = projection.enabled,
                            balanceParser = projection.parser,
                            dayBalances = projection.dayBalances,
                            slotBalances = projection.slotBalances
                        )
                    }
                }
        }
    }

    private data class BalanceProjection(
        val enabled: Boolean,
        val parser: MealBalanceParser?,
        val dayBalances: Map<LocalDate, DayBalanceSummary>,
        val slotBalances: Map<WeekSlotKey, SlotBalanceSummary>
    )

    private data class SlotSignature(val items: List<PlannedItemInput>, val plannedTime: LocalTime?)

    companion object {
        private const val LIVE_BALANCE_DEBOUNCE_MS = 80L

        @Suppress("LongParameterList")
        fun factory(
            initialTargetWeekStartIso: String?,
            entryRepository: EntryRepository,
            plannedEntryRepository: PlannedEntryRepository,
            mealReminderStore: MealReminderStore,
            foodAutocompleteRepository: FoodAutocompleteRepository?,
            mealBalanceEngine: MealBalanceEngine?,
            mealBalancePreferencesStore: MealBalancePreferencesStore,
            mealBalanceOverrideRepository: MealBalanceOverrideRepository?,
            savedMealRepository: SavedMealRepository? = null,
            clock: Clock,
            zoneId: ZoneId,
            locale: Locale
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                PlanNextWeekViewModel(
                    initialTargetWeekStartIso = initialTargetWeekStartIso,
                    entryRepository = entryRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    mealReminderStore = mealReminderStore,
                    foodAutocompleteRepository = foodAutocompleteRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    savedMealRepository = savedMealRepository,
                    clock = clock,
                    zoneId = zoneId,
                    locale = locale
                )
            }
        }
    }
}
