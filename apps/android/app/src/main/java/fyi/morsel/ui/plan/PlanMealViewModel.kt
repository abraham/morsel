package fyi.morsel.ui.plan

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.MealPlanTextParser
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.ParsedMealPlanDraft
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.ai.MealPlanAiParseResult
import fyi.morsel.data.ai.MealPlanAiParser
import fyi.morsel.data.autocomplete.ActiveClauseParser
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.meals.SavedMealQuickPickRanker
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.parser.ItemTextPipeline
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class PlanMealViewModel(
    private val plannedEntryId: Long?,
    initialDate: LocalDate?,
    initialSlot: EntrySlot?,
    private val plannedEntryRepository: PlannedEntryRepository,
    private val mealReminderStore: MealReminderStore = InMemoryMealReminderStore(),
    private val mealPlanAiParser: MealPlanAiParser? = null,
    private val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val savedMealRepository: SavedMealRepository? = null,
    private val savedMealId: Long? = null,
    private val prefillDescription: String? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private var nextItemLocalId = 2L
    private var slotManuallyChanged = initialSlot != null
    private var slotReminderTimes: Map<EntrySlot, LocalTime> = emptyMap()
    private var editBaseline: PlanMealEditBaseline? = null
    private var loadJob: Job? = null
    private var gemmaParseJob: Job? = null

    private val initialToday: LocalDate = clock.instant().atZone(zoneId).toLocalDate()
    private val initialStartDate: LocalDate = initialDate ?: initialToday
    private val startingSlot: EntrySlot = initialSlot ?: EntrySlot.BREAKFAST
    private val startingMode: PlanScheduleMode =
        if (plannedEntryId != null || initialDate != null) PlanScheduleMode.SINGLE_DAY else PlanScheduleMode.SPAN

    private val _uiState = MutableStateFlow(
        PlanMealUiState(
            isEditMode = plannedEntryId != null,
            isLoading = plannedEntryId != null,
            today = initialToday,
            slot = startingSlot,
            defaultSlotTime = startingSlot.defaultTime,
            scheduleMode = startingMode,
            startDate = initialStartDate,
            dayCount = 1,
            resolvedDates = listOf(initialStartDate)
        )
    )
    val uiState: StateFlow<PlanMealUiState> = _uiState.asStateFlow()

    private val _events = Channel<PlanMealEvent>(Channel.BUFFERED)
    val events: Flow<PlanMealEvent> = _events.receiveAsFlow()

    private val focusedItemIndex = MutableStateFlow<Int?>(null)
    private val suppressedAutocomplete = MutableStateFlow<Pair<Int, String>?>(null)

    private val assistCoordinator = PlanMealAssistCoordinator(
        foodAutocompleteRepository = foodAutocompleteRepository,
        mealBalanceEngine = mealBalanceEngine,
        mealBalancePreferencesStore = mealBalancePreferencesStore,
        mealBalanceOverrideRepository = mealBalanceOverrideRepository,
        scope = viewModelScope,
        uiStateFlow = _uiState,
        focusedItemIndex = focusedItemIndex,
        suppressedAutocomplete = suppressedAutocomplete,
        updateState = { transform -> _uiState.update(transform) },
        computationDispatcher = computationDispatcher
    )

    init {
        loadInitialData()
        assistCoordinator.startAll()
    }

    fun retryLoad() {
        if (!_uiState.value.loadError) return
        _uiState.update { it.copy(isLoading = plannedEntryId != null, loadError = false) }
        loadInitialData()
    }

    private fun loadInitialData() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val schedule = try {
                mealReminderStore.getSchedule()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (schedule != null) {
                slotReminderTimes = schedule.reminders.associate { it.slot.toEntrySlot() to it.time }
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
            val loadedSavedMeal = if (plannedEntryId == null && savedMealId != null && savedMealRepository != null) {
                try {
                    savedMealRepository.getSavedMeal(savedMealId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            val initialPrefillText = loadedSavedMeal?.description ?: prefillDescription?.trim()?.takeIf {
                it.isNotEmpty()
            }
            val initialPrefillSlot = loadedSavedMeal?.defaultSlot
            val activeSlotForRanking = initialPrefillSlot ?: _uiState.value.slot
            val recent = SavedMealQuickPickRanker.mergeForPlanning(
                summaries = savedSummaries,
                recentSuggestions = rawRecent,
                activeSlot = activeSlotForRanking
            )

            val aiAvailable = if (plannedEntryId == null && mealPlanAiParser != null) {
                try {
                    mealPlanAiParser.isAvailable()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }

            if (plannedEntryId != null) {
                val existing = try {
                    plannedEntryRepository.getPlannedEntry(plannedEntryId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _uiState.update { it.copy(isLoading = false, loadError = true) }
                    return@launch
                }
                if (existing == null) {
                    _uiState.update { it.copy(isLoading = false, loadError = false) }
                    _events.send(PlanMealEvent.NotFound)
                    return@launch
                }
                val loadedItems = existing.items
                    .sortedBy { it.position }
                    .map { item ->
                        PlanMealItemUiState(
                            localId = nextItemLocalId++,
                            itemType = item.type,
                            description = item.description
                        )
                    }
                    .ifEmpty { listOf(PlanMealItemUiState(localId = nextItemLocalId++)) }
                editBaseline = PlanMealEditBaseline(
                    plannedDate = existing.plannedDate,
                    slot = existing.slot,
                    plannedTime = existing.plannedTime,
                    items = loadedItems.map { PlannedItemInput(it.itemType, it.description.trim()) }
                )
                slotManuallyChanged = true
                _uiState.update { state ->
                    state.copy(
                        isLoading = false,
                        loadError = false,
                        items = loadedItems,
                        activeItemIndex = 0,
                        recentSuggestions = recent,
                        slot = existing.slot,
                        defaultSlotTime = defaultTimeFor(existing.slot),
                        customTime = existing.plannedTime,
                        scheduleMode = PlanScheduleMode.SINGLE_DAY,
                        startDate = existing.plannedDate,
                        resolvedDates = listOf(existing.plannedDate),
                        hasUnsavedChanges = false
                    )
                }
            } else {
                _uiState.update { state ->
                    val nextSlot = if (!slotManuallyChanged && initialPrefillSlot != null) {
                        initialPrefillSlot
                    } else {
                        state.slot
                    }
                    val nextItems = if (initialPrefillText != null) {
                        listOf(
                            state.items.first().copy(
                                itemType = ItemType.FOOD,
                                description = initialPrefillText
                            )
                        )
                    } else {
                        state.items
                    }
                    state.withUpdatedFields(
                        items = nextItems,
                        slot = nextSlot,
                        defaultSlotTime = defaultTimeFor(nextSlot)
                    ).copy(
                        recentSuggestions = recent,
                        canParseWithGemma = aiAvailable
                    )
                }
            }
        }
    }

    fun onQuickInputChange(text: String) {
        if (_uiState.value.isEditMode) return
        gemmaParseJob?.cancel()
        gemmaParseJob = null
        val now = LocalDateTime.ofInstant(clock.instant(), zoneId)
        val parsed = if (text.isBlank()) {
            null
        } else {
            MealPlanTextParser.parse(
                input = text,
                now = now,
                slotTimes = slotReminderTimes,
                pipeline = mealBalanceEngine?.pipeline ?: ItemTextPipeline()
            )
        }
        _uiState.update { state ->
            state.copy(
                quickInputText = text,
                parsedQuickInput = parsed,
                quickInputApplied = false,
                isParsingWithGemma = false,
                gemmaParseError = false,
                hasUnsavedChanges = computeHasUnsavedChanges(state.copy(quickInputText = text)),
                actionError = null
            )
        }
    }

    /**
     * Populates the structured form fields from the current Quick Input text without saving.
     * Returns true when at least one structured field or item was populated.
     */
    fun applyQuickInput(): Boolean {
        val current = _uiState.value
        if (current.isEditMode || current.quickInputText.isBlank()) return false
        val now = LocalDateTime.ofInstant(clock.instant(), zoneId)
        val parsed = current.parsedQuickInput
            ?: MealPlanTextParser.parse(
                input = current.quickInputText,
                now = now,
                slotTimes = slotReminderTimes,
                pipeline = mealBalanceEngine?.pipeline ?: ItemTextPipeline()
            )

        if (parsed.confidence == ParseConfidence.LOW && parsed.items.isEmpty()) return false

        applyParsedDraft(parsed)
        return true
    }

    /**
     * Tier 2 optional on-device Gemma fallback: runs an ephemeral text-only parse and populates the
     * structured form fields for visual confirmation without ever auto-saving.
     */
    fun parseQuickInputWithGemma() {
        val current = _uiState.value
        val parser = mealPlanAiParser ?: return
        if (current.isEditMode || current.quickInputText.isBlank() || current.isSaving || current.isParsingWithGemma) {
            return
        }
        val query = current.quickInputText
        val now = LocalDateTime.ofInstant(clock.instant(), zoneId)

        gemmaParseJob?.cancel()
        _uiState.update { it.copy(isParsingWithGemma = true, gemmaParseError = false, actionError = null) }
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                when (val result = parser.parse(query, now)) {
                    is MealPlanAiParseResult.Success -> applyParsedDraft(result.draft)

                    MealPlanAiParseResult.Unavailable -> _uiState.update {
                        it.copy(isParsingWithGemma = false, canParseWithGemma = false)
                    }

                    MealPlanAiParseResult.Failed -> _uiState.update {
                        it.copy(isParsingWithGemma = false, gemmaParseError = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(isParsingWithGemma = false, gemmaParseError = true) }
            } finally {
                if (gemmaParseJob === job) {
                    gemmaParseJob = null
                    _uiState.update { it.copy(isParsingWithGemma = false) }
                }
            }
        }
        gemmaParseJob = job
    }

    fun cancelGemmaParse() {
        gemmaParseJob?.cancel()
        gemmaParseJob = null
        _uiState.update { it.copy(isParsingWithGemma = false) }
    }

    private fun applyParsedDraft(parsed: ParsedMealPlanDraft) {
        _uiState.update { state ->
            val updatedSlot = parsed.slot ?: state.slot
            if (parsed.slot != null) slotManuallyChanged = true
            val updatedItems = if (parsed.items.isNotEmpty()) {
                parsed.items.map { draft ->
                    PlanMealItemUiState(
                        localId = nextItemLocalId++,
                        itemType = draft.type,
                        description = draft.description
                    )
                }
            } else {
                state.items
            }
            val updatedTime = parsed.plannedTime ?: state.customTime
            val resolvedSchedule = PlanScheduleResolver.applyParsedSchedule(
                schedule = parsed.schedule,
                currentMode = state.scheduleMode,
                currentStartDate = state.startDate,
                currentDayCount = state.dayCount,
                currentWeekdays = state.selectedWeekdays,
                currentWeekCount = state.weekCount
            )

            state.withUpdatedFields(
                items = updatedItems,
                activeItemIndex = 0,
                slot = updatedSlot,
                defaultSlotTime = defaultTimeFor(updatedSlot),
                customTime = updatedTime,
                scheduleMode = resolvedSchedule.mode,
                startDate = resolvedSchedule.startDate,
                dayCount = resolvedSchedule.dayCount,
                selectedWeekdays = resolvedSchedule.selectedWeekdays,
                weekCount = resolvedSchedule.weekCount,
                quickInputApplied = true,
                actionError = null
            ).copy(
                parsedQuickInput = parsed,
                isParsingWithGemma = false,
                gemmaParseError = false
            )
        }
    }

    fun onItemFocused(index: Int) {
        if (focusedItemIndex.value != index) {
            suppressedAutocomplete.value = null
        }
        focusedItemIndex.value = index
        _uiState.update { state ->
            if (index !in state.items.indices || state.activeItemIndex == index) {
                state
            } else {
                state.copy(activeItemIndex = index)
            }
        }
    }

    fun onItemFocusLost(index: Int) {
        if (focusedItemIndex.value == index) {
            focusedItemIndex.value = null
        }
    }

    fun onSelectAutocompleteSuggestion(index: Int, suggestion: FoodAutocompleteSuggestion) {
        val currentItem = _uiState.value.items.getOrNull(index) ?: return
        suppressedAutocomplete.value = index to suggestion.insertText
        val isSingleClause = ActiveClauseParser.parse(currentItem.description).preservedPrefix.isEmpty()
        val nextType = if (isSingleClause) suggestion.type else currentItem.itemType
        _uiState.update { state ->
            if (index !in state.items.indices) return@update state
            val updated = state.items.mapIndexed { i, item ->
                if (i == index) item.copy(itemType = nextType, description = suggestion.insertText) else item
            }
            state.withUpdatedFields(items = updated, activeItemIndex = index, actionError = null)
                .copy(autocompleteSuggestions = emptyList())
        }
    }

    fun onItemTypeChange(index: Int, type: ItemType) {
        _uiState.update { state ->
            if (index !in state.items.indices) return@update state
            val updated = state.items.mapIndexed { i, item ->
                if (i == index) item.copy(itemType = type) else item
            }
            state.withUpdatedFields(items = updated, activeItemIndex = index, actionError = null)
        }
    }

    fun onItemDescriptionChange(index: Int, description: String) {
        if (suppressedAutocomplete.value != (index to description)) {
            suppressedAutocomplete.value = null
        }
        focusedItemIndex.value = index
        _uiState.update { state ->
            if (index !in state.items.indices) return@update state
            val updated = state.items.mapIndexed { i, item ->
                if (i == index) item.copy(description = description) else item
            }
            state.withUpdatedFields(items = updated, activeItemIndex = index, actionError = null)
        }
    }

    fun onAddItem(type: ItemType = ItemType.FOOD) {
        _uiState.update { state ->
            val newItem = PlanMealItemUiState(localId = nextItemLocalId++, itemType = type)
            val updated = state.items + newItem
            state.withUpdatedFields(items = updated, activeItemIndex = updated.lastIndex, actionError = null)
        }
    }

    fun onRemoveItem(index: Int) {
        _uiState.update { state ->
            if (state.items.size <= 1 || index !in state.items.indices) return@update state
            val updated = state.items.filterIndexed { i, _ -> i != index }
            val nextActive = state.activeItemIndex.coerceIn(0, updated.lastIndex)
            state.withUpdatedFields(items = updated, activeItemIndex = nextActive, actionError = null)
        }
    }

    fun onSelectRecentSuggestion(suggestion: RecentMealSuggestion) {
        _uiState.update { state ->
            val targetIndex = state.activeItemIndex.coerceIn(0, state.items.lastIndex)
            val updatedItems = state.items.mapIndexed { i, item ->
                if (i == targetIndex) {
                    item.copy(itemType = suggestion.type, description = suggestion.description)
                } else {
                    item
                }
            }
            val nextSlot = if (!slotManuallyChanged && suggestion.inferredSlot != null) {
                suggestion.inferredSlot
            } else {
                state.slot
            }
            state.withUpdatedFields(
                items = updatedItems,
                slot = nextSlot,
                defaultSlotTime = defaultTimeFor(nextSlot),
                actionError = null
            )
        }
    }

    fun onSlotChange(slot: EntrySlot) {
        slotManuallyChanged = true
        _uiState.update { state ->
            state.withUpdatedFields(
                slot = slot,
                defaultSlotTime = defaultTimeFor(slot),
                actionError = null
            )
        }
    }

    fun onTimeChange(time: LocalTime?) {
        val truncated = time?.truncatedTo(ChronoUnit.MINUTES)
        _uiState.update { state ->
            state.withUpdatedFields(customTime = truncated, actionError = null)
        }
    }

    fun onScheduleModeChange(mode: PlanScheduleMode) {
        if (_uiState.value.isEditMode) return
        _uiState.update { state ->
            val nextDayCount = if (mode == PlanScheduleMode.SINGLE_DAY) 1 else state.dayCount
            state.withUpdatedFields(
                scheduleMode = mode,
                dayCount = nextDayCount,
                actionError = null
            )
        }
    }

    fun onStartDateChange(date: LocalDate) {
        _uiState.update { state ->
            state.withUpdatedFields(startDate = date, actionError = null)
        }
    }

    fun onDayCountChange(dayCount: Int) {
        if (_uiState.value.isEditMode) return
        val clamped = PlanScheduleResolver.clampDayCount(dayCount)
        _uiState.update { state ->
            state.withUpdatedFields(
                scheduleMode = PlanScheduleMode.SPAN,
                dayCount = clamped,
                actionError = null
            )
        }
    }

    fun onSelectTodayPreset() {
        val today = currentToday()
        _uiState.update { state ->
            state.withUpdatedFields(
                startDate = today,
                dayCount = 1,
                actionError = null
            )
        }
    }

    fun onSelectTomorrowPreset() {
        val tomorrow = currentToday().plusDays(1)
        _uiState.update { state ->
            state.withUpdatedFields(
                startDate = tomorrow,
                dayCount = 1,
                actionError = null
            )
        }
    }

    fun onSelectNextDaysPreset(days: Int) {
        if (_uiState.value.isEditMode) return
        val now = LocalDateTime.ofInstant(clock.instant(), zoneId)
        val clamped = PlanScheduleResolver.clampDayCount(days)
        _uiState.update { state ->
            val start = PlanScheduleResolver.defaultStartDateForNextDays(
                slot = state.slot,
                slotTime = state.effectiveTime,
                now = now
            )
            state.withUpdatedFields(
                scheduleMode = PlanScheduleMode.SPAN,
                startDate = start,
                dayCount = clamped,
                actionError = null
            )
        }
    }

    fun onToggleWeekday(dayOfWeek: DayOfWeek) {
        if (_uiState.value.isEditMode) return
        _uiState.update { state ->
            val next = if (dayOfWeek in state.selectedWeekdays) {
                state.selectedWeekdays - dayOfWeek
            } else {
                state.selectedWeekdays + dayOfWeek
            }
            state.withUpdatedFields(
                scheduleMode = PlanScheduleMode.WEEKDAYS,
                selectedWeekdays = next,
                actionError = null
            )
        }
    }

    fun onSelectMonFriPreset() {
        if (_uiState.value.isEditMode) return
        _uiState.update { state ->
            state.withUpdatedFields(
                scheduleMode = PlanScheduleMode.WEEKDAYS,
                selectedWeekdays = PlanMealUiState.DEFAULT_WEEKDAYS,
                actionError = null
            )
        }
    }

    fun onWeekCountChange(weekCount: Int) {
        if (_uiState.value.isEditMode) return
        val clamped = PlanScheduleResolver.clampWeekCount(weekCount)
        _uiState.update { state ->
            state.withUpdatedFields(
                scheduleMode = PlanScheduleMode.WEEKDAYS,
                weekCount = clamped,
                actionError = null
            )
        }
    }

    fun save() {
        var snapshot: PlanMealUiState? = null
        _uiState.update { state ->
            if (!state.canSave) {
                state
            } else {
                snapshot = state
                state.copy(isSaving = true, actionError = null)
            }
        }
        val current = snapshot ?: return

        val itemInputs = current.items.map { item ->
            PlannedItemInput(type = item.itemType, description = item.description.trim())
        }

        viewModelScope.launch {
            try {
                if (plannedEntryId != null) {
                    plannedEntryRepository.updatePlannedEntry(
                        plannedEntryId = plannedEntryId,
                        plannedDate = current.startDate,
                        slot = current.slot,
                        plannedTime = current.customTime,
                        items = itemInputs
                    )
                    _events.send(PlanMealEvent.Updated)
                } else {
                    val result = plannedEntryRepository.createPlannedEntries(
                        dates = current.resolvedDates,
                        slot = current.slot,
                        plannedTime = current.customTime,
                        items = itemInputs
                    )
                    _events.send(
                        PlanMealEvent.BatchCreated(
                            batchId = result.batchId,
                            count = result.plannedEntryIds.size
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = PlanMealActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun delete() {
        val targetId = plannedEntryId ?: return
        var started = false
        _uiState.update { state ->
            if (state.isSaving || state.isLoading || state.loadError) {
                state
            } else {
                started = true
                state.copy(isSaving = true, actionError = null)
            }
        }
        if (!started) return

        viewModelScope.launch {
            try {
                val deleted = plannedEntryRepository.deletePlannedEntry(targetId)
                if (deleted != null) {
                    _events.send(PlanMealEvent.Deleted(deleted))
                } else {
                    _events.send(PlanMealEvent.NotFound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = PlanMealActionError.DeleteFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    private fun currentToday(): LocalDate = clock.instant().atZone(zoneId).toLocalDate()

    private fun defaultTimeFor(slot: EntrySlot): LocalTime = slotReminderTimes[slot] ?: slot.defaultTime

    private fun PlanMealUiState.withUpdatedFields(
        items: List<PlanMealItemUiState> = this.items,
        activeItemIndex: Int = this.activeItemIndex,
        slot: EntrySlot = this.slot,
        defaultSlotTime: LocalTime = this.defaultSlotTime,
        customTime: LocalTime? = this.customTime,
        scheduleMode: PlanScheduleMode = this.scheduleMode,
        startDate: LocalDate = this.startDate,
        dayCount: Int = this.dayCount,
        selectedWeekdays: Set<DayOfWeek> = this.selectedWeekdays,
        weekCount: Int = this.weekCount,
        quickInputApplied: Boolean = this.quickInputApplied,
        actionError: PlanMealActionError? = this.actionError
    ): PlanMealUiState {
        val resolved = PlanScheduleResolver.resolveDates(
            isEditMode = isEditMode,
            mode = scheduleMode,
            startDate = startDate,
            dayCount = dayCount,
            selectedWeekdays = selectedWeekdays,
            weekCount = weekCount
        )
        val updated = copy(
            items = items,
            activeItemIndex = activeItemIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            slot = slot,
            defaultSlotTime = defaultSlotTime,
            customTime = customTime,
            scheduleMode = scheduleMode,
            startDate = startDate,
            dayCount = dayCount,
            selectedWeekdays = selectedWeekdays,
            weekCount = weekCount,
            resolvedDates = resolved,
            quickInputApplied = quickInputApplied,
            actionError = actionError
        )
        return updated.copy(hasUnsavedChanges = computeHasUnsavedChanges(updated))
    }

    private fun computeHasUnsavedChanges(state: PlanMealUiState): Boolean =
        PlanScheduleResolver.hasUnsavedChanges(state, editBaseline)

    companion object {
        fun factory(
            plannedEntryId: Long?,
            initialDate: LocalDate?,
            initialSlot: EntrySlot?,
            plannedEntryRepository: PlannedEntryRepository,
            mealReminderStore: MealReminderStore,
            mealPlanAiParser: MealPlanAiParser? = null,
            foodAutocompleteRepository: FoodAutocompleteRepository? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            savedMealRepository: SavedMealRepository? = null,
            savedMealId: Long? = null,
            prefillDescription: String? = null,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                PlanMealViewModel(
                    plannedEntryId = plannedEntryId,
                    initialDate = initialDate,
                    initialSlot = initialSlot,
                    plannedEntryRepository = plannedEntryRepository,
                    mealReminderStore = mealReminderStore,
                    mealPlanAiParser = mealPlanAiParser,
                    foodAutocompleteRepository = foodAutocompleteRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    savedMealRepository = savedMealRepository,
                    savedMealId = savedMealId,
                    prefillDescription = prefillDescription,
                    clock = clock,
                    zoneId = zoneId
                )
            }
        }
    }
}
