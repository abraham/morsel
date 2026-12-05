package fyi.morsel.ui.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.Preparation
import fyi.morsel.data.ai.GoalAiParseResult
import fyi.morsel.data.ai.GoalAiParser
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSuggestion
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.GoalTextParser
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.parser.ItemTextPipeline
import fyi.morsel.data.signals.GoalCreationSource
import fyi.morsel.data.signals.GoalStatusChangeAction
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GoalEditorViewModel(
    private val goalId: Long?,
    private val goalRepository: GoalRepository,
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val mealReminderStore: MealReminderStore,
    private val goalAiParser: GoalAiParser? = null,
    private val foodAutocompleteRepository: FoodAutocompleteRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val initialToday = clock.instant().atZone(zoneId).toLocalDate()
    private var creationSource: GoalCreationSource = GoalCreationSource.FORM
    private var loadJob: Job? = null
    private var aiJob: Job? = null
    private var baselineJob: Job? = null
    private var initialSnapshot: GoalInput? = null

    private val _uiState = MutableStateFlow(
        if (goalId == null) {
            GoalRuleDefaults.initialCreateState(initialToday).also {
                initialSnapshot = GoalRuleDefaults.toGoalInput(it)
            }
        } else {
            GoalEditorUiState(
                isEditMode = true,
                isLoading = true,
                startDate = initialToday
            )
        }
    )
    val uiState: StateFlow<GoalEditorUiState> = _uiState.asStateFlow()

    private val _events = Channel<GoalEditorEvent>(Channel.BUFFERED)
    val events: Flow<GoalEditorEvent> = _events.receiveAsFlow()

    private val keywordFocused = MutableStateFlow(false)
    private val suppressedKeyword = MutableStateFlow<String?>(null)

    init {
        observeKeywordAutocomplete()
        loadInitialData()
    }

    fun retryLoad() {
        if (!_uiState.value.loadError) return
        _uiState.update { it.copy(isLoading = goalId != null, loadError = false) }
        loadInitialData()
    }

    private fun loadInitialData() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val pinnedCount = try {
                goalRepository.countPinnedActiveGoals()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                0
            }
            val aiReady = try {
                goalAiParser?.isAvailable() == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (goalId != null) {
                val loaded = try {
                    goalRepository.getGoal(goalId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _uiState.update { it.copy(isLoading = false, loadError = true) }
                    return@launch
                }
                if (loaded == null) {
                    _uiState.update { it.copy(isLoading = false, loadError = false) }
                    _events.send(GoalEditorEvent.NotFound)
                    return@launch
                }
                val loadedState = GoalRuleDefaults.fromLoadedGoal(
                    goal = loaded,
                    aiReady = aiReady,
                    pinnedCount = pinnedCount
                )
                initialSnapshot = GoalRuleDefaults.toGoalInput(loadedState)
                _uiState.value = loadedState
            } else {
                _uiState.update {
                    it.copy(
                        loadError = false,
                        canParseWithAi = aiReady,
                        canPinMore = pinnedCount < GoalRepository.MAX_PINNED_GOALS
                    )
                }
            }
            refreshBaseline()
        }
    }

    fun onQuickInputChange(text: String) {
        updateEditorState { it.copy(quickInput = text, quickInputConfidence = null, aiParseError = false) }
    }

    fun applyQuickInput() {
        val phrase = _uiState.value.quickInput.trim()
        if (phrase.isEmpty()) return
        val today = clock.instant().atZone(zoneId).toLocalDate()
        viewModelScope.launch {
            val parsed = withContext(computationDispatcher) {
                GoalTextParser.parse(
                    rawInput = phrase,
                    today = today,
                    pipeline = mealBalanceEngine?.pipeline ?: ItemTextPipeline()
                )
            }
            if (parsed.confidence == ParseConfidence.LOW) {
                _uiState.update { it.copy(quickInputConfidence = ParseConfidence.LOW) }
                return@launch
            }
            creationSource = GoalCreationSource.QUICK_INPUT_DETERMINISTIC
            applyParsedInput(parsed.input, parsed.confidence)
        }
    }

    fun parseWithGemma() {
        val parser = goalAiParser ?: return
        val phrase = _uiState.value.quickInput.trim()
        if (phrase.isEmpty() || !_uiState.value.canParseWithAi) return

        aiJob?.cancel()
        _uiState.update { it.copy(isParsingWithAi = true, aiParseError = false) }
        val today = clock.instant().atZone(zoneId).toLocalDate()
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                when (val result = parser.parse(phrase, today)) {
                    is GoalAiParseResult.Success -> {
                        creationSource = GoalCreationSource.QUICK_INPUT_AI
                        applyParsedInput(result.draft.input, result.draft.confidence)
                    }

                    GoalAiParseResult.Unavailable,
                    GoalAiParseResult.Failed -> {
                        _uiState.update { it.copy(aiParseError = true) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(aiParseError = true) }
            } finally {
                if (aiJob === job) {
                    aiJob = null
                    _uiState.update { it.copy(isParsingWithAi = false) }
                }
            }
        }
        aiJob = job
    }

    fun cancelAiParse() {
        aiJob?.cancel()
        aiJob = null
        _uiState.update { it.copy(isParsingWithAi = false) }
    }

    fun onCategoryChange(category: GoalCategory) = updateRuleState { state ->
        GoalRuleDefaults.applyCategoryChange(state, category)
    }

    fun onPlateBalanceRuleTypeChange(ruleType: PlateBalanceGoalRuleType) = updateRuleState { state ->
        GoalRuleDefaults.applyPlateBalanceRuleTypeChange(state, ruleType)
    }

    fun onPlateBalanceCategoryChange(category: PlateCategory) =
        updateRuleState { it.copy(plateBalanceCategory = category) }

    fun onPlateBalanceSlotChange(slot: EntrySlot?) = updateRuleState { it.copy(plateBalanceSlot = slot) }

    fun onOperatorChange(operator: GoalOperator) = updateRuleState { it.copy(operator = operator) }

    fun onTargetCountChange(count: Int) = updateRuleState {
        it.copy(targetCount = count.coerceIn(GoalRepository.MIN_TARGET_COUNT, GoalRepository.MAX_TARGET_COUNT))
    }

    fun onTargetUnitChange(unit: GoalTargetUnit) = updateRuleState { state ->
        if (unit in state.effectiveAllowedUnits) state.copy(targetUnit = unit) else state
    }

    fun onPeriodChange(period: GoalPeriod) = updateRuleState { it.copy(period = period) }

    fun onTogglePreparation(preparation: Preparation) = updateRuleState { state ->
        val next = if (preparation in state.preparations) {
            state.preparations - preparation
        } else {
            state.preparations + preparation
        }
        state.copy(preparations = next)
    }

    fun onSlotChange(slot: EntrySlot) = updateRuleState { it.copy(slot = slot) }

    fun onMaxDriftMinutesChange(maxDriftMinutes: Int?) = updateRuleState {
        it.copy(maxDriftMinutes = maxDriftMinutes?.coerceIn(5, 180))
    }

    fun onEatingWindowRuleTypeChange(type: EatingWindowRuleType) =
        updateRuleState { it.copy(eatingWindowRuleType = type) }

    fun onCutoffHourChange(hour: Int) = updateRuleState {
        val clamped = hour.coerceIn(18, 23)
        it.copy(cutoffMinute = clamped * 60)
    }

    fun onMaxWindowHoursChange(hours: Int) = updateRuleState {
        val clamped = hours.coerceIn(6, 16)
        it.copy(maxWindowMinutes = clamped * 60)
    }

    private fun observeKeywordAutocomplete() {
        val repo = foodAutocompleteRepository ?: return
        viewModelScope.launch {
            val requestFlow = combine(
                _uiState.map { Triple(it.category, it.keyword, it.itemTypeFilter) }.distinctUntilChanged(),
                keywordFocused,
                suppressedKeyword
            ) { (category, keyword, typeFilter), focused, suppressed ->
                if (category != GoalCategory.KEYWORD_FREQUENCY ||
                    !focused ||
                    keyword.isBlank() ||
                    (suppressed != null && suppressed == keyword)
                ) {
                    null
                } else {
                    FoodAutocompleteRequest(
                        query = keyword,
                        context = FoodAutocompleteQueryContext(
                            itemType = typeFilter,
                            slot = null,
                            surface = FoodAutocompleteSurface.GOAL_KEYWORD,
                            limit = FoodAutocompleteQueryContext.DEFAULT_LIMIT
                        )
                    )
                }
            }
            repo.observeSuggestionsFor(requestFlow)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(emptyList())
                }
                .collect { suggestions ->
                    _uiState.update { state ->
                        if (state.keywordSuggestions == suggestions) {
                            state
                        } else {
                            state.copy(keywordSuggestions = suggestions)
                        }
                    }
                }
        }
    }

    fun onKeywordFocusChanged(focused: Boolean) {
        keywordFocused.value = focused
    }

    fun onKeywordChange(keyword: String) {
        val clamped = keyword.take(GoalRepository.MAX_KEYWORD_LENGTH)
        if (suppressedKeyword.value != clamped) {
            suppressedKeyword.value = null
        }
        keywordFocused.value = true
        updateRuleState { it.copy(keyword = clamped) }
    }

    fun onSelectKeywordSuggestion(suggestion: FoodAutocompleteSuggestion) {
        val clamped = suggestion.displayText.trim().take(GoalRepository.MAX_KEYWORD_LENGTH)
        suppressedKeyword.value = clamped
        updateRuleState { it.copy(keyword = clamped, keywordSuggestions = emptyList()) }
    }

    fun onItemTypeFilterChange(filter: ItemType?) = updateRuleState { it.copy(itemTypeFilter = filter) }

    fun onRequireFlagChange(required: Boolean) = updateRuleState { it.copy(requireFlag = required) }

    fun onDurationPresetChange(preset: GoalDurationPreset) {
        updateEditorState { state ->
            val endDate = GoalRuleDefaults.endDateForPreset(
                startDate = state.startDate,
                preset = preset,
                currentEndDate = state.endDate
            )
            state.copy(durationPreset = preset, endDate = endDate)
        }
    }

    fun onCustomEndDateSelected(endDate: LocalDate) {
        updateEditorState { state ->
            val validEnd = if (endDate.isBefore(state.startDate)) state.startDate else endDate
            state.copy(durationPreset = GoalDurationPreset.CUSTOM, endDate = validEnd)
        }
    }

    fun onTitleChange(title: String) {
        updateEditorState {
            it.copy(
                title = title.take(GoalRepository.MAX_TITLE_LENGTH),
                titleManuallyEdited = true
            )
        }
    }

    fun onMotivationNoteChange(note: String) {
        updateEditorState { it.copy(motivationNote = note.take(GoalRepository.MAX_MOTIVATION_LENGTH)) }
    }

    fun onPinnedChange(pinned: Boolean) {
        updateEditorState { state ->
            if (pinned && !state.canPinMore) state else state.copy(pinnedToHome = pinned)
        }
    }

    fun save() {
        var snapshot: GoalEditorUiState? = null
        _uiState.update { current ->
            if (!current.canSave) {
                current
            } else {
                snapshot = current
                current.copy(isSaving = true, actionError = null)
            }
        }
        val state = snapshot ?: return

        aiJob?.cancel()
        val input = GoalRuleDefaults.toGoalInput(state)
        viewModelScope.launch {
            try {
                if (goalId == null) {
                    goalRepository.createGoal(input)
                    signalEventCollector.record(
                        SignalEventDraft.goalCreated(source = creationSource, targetCount = input.targetCount)
                    )
                } else {
                    val updated = goalRepository.updateGoal(goalId, input)
                    if (!updated) {
                        _events.send(GoalEditorEvent.NotFound)
                        return@launch
                    }
                }
                _events.send(GoalEditorEvent.Saved)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = GoalEditorActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun togglePauseResume() {
        val targetId = goalId ?: return
        var nextStatus: GoalStatus? = null
        _uiState.update { current ->
            if (current.isSaving || current.isLoading || current.loadError) {
                current
            } else {
                nextStatus = if (current.status == GoalStatus.PAUSED) GoalStatus.ACTIVE else GoalStatus.PAUSED
                current.copy(isSaving = true, actionError = null)
            }
        }
        val statusToApply = nextStatus ?: return

        viewModelScope.launch {
            try {
                if (goalRepository.setStatus(targetId, statusToApply)) {
                    val action = if (statusToApply == GoalStatus.PAUSED) {
                        GoalStatusChangeAction.PAUSED
                    } else {
                        GoalStatusChangeAction.RESUMED
                    }
                    signalEventCollector.record(SignalEventDraft.goalStatusChanged(action))
                    initialSnapshot = initialSnapshot?.copy(
                        status = statusToApply,
                        pinnedToHome = if (statusToApply == GoalStatus.ACTIVE) {
                            initialSnapshot?.pinnedToHome == true
                        } else {
                            false
                        }
                    )
                    updateEditorState {
                        it.copy(
                            status = statusToApply,
                            pinnedToHome = if (statusToApply == GoalStatus.ACTIVE) it.pinnedToHome else false
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = GoalEditorActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun archive() {
        val targetId = goalId ?: return
        var started = false
        _uiState.update { current ->
            if (current.isSaving || current.isLoading || current.loadError) {
                current
            } else {
                started = true
                current.copy(isSaving = true, actionError = null)
            }
        }
        if (!started) return

        viewModelScope.launch {
            try {
                if (goalRepository.setStatus(targetId, GoalStatus.ARCHIVED)) {
                    signalEventCollector.record(SignalEventDraft.goalStatusChanged(GoalStatusChangeAction.ARCHIVED))
                    _events.send(GoalEditorEvent.Saved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = GoalEditorActionError.SaveFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun delete() {
        val targetId = goalId ?: return
        var started = false
        _uiState.update { current ->
            if (current.isSaving || current.isLoading || current.loadError) {
                current
            } else {
                started = true
                current.copy(isSaving = true, actionError = null)
            }
        }
        if (!started) return

        viewModelScope.launch {
            try {
                val deleted = goalRepository.deleteGoal(targetId)
                if (deleted != null) {
                    signalEventCollector.record(SignalEventDraft.goalStatusChanged(GoalStatusChangeAction.DELETED))
                    _events.send(GoalEditorEvent.Deleted(deleted))
                } else {
                    _events.send(GoalEditorEvent.NotFound)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _uiState.update { it.copy(actionError = GoalEditorActionError.DeleteFailed) }
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    private fun applyParsedInput(input: GoalInput, confidence: ParseConfidence) {
        updateEditorState { state ->
            GoalRuleDefaults.applyParsedInput(state, input, confidence)
        }
        refreshBaseline()
    }

    private fun updateRuleState(transform: (GoalEditorUiState) -> GoalEditorUiState) {
        updateEditorState { current ->
            val updated = transform(current)
            if (updated.titleManuallyEdited) {
                updated
            } else {
                updated.copy(title = GoalRuleDefaults.autoTitleFor(updated))
            }
        }
        refreshBaseline()
    }

    private fun updateEditorState(transform: (GoalEditorUiState) -> GoalEditorUiState) {
        _uiState.update { current ->
            val updated = transform(current)
            updated.copy(hasUnsavedChanges = computeHasUnsavedChanges(updated))
        }
    }

    private fun computeHasUnsavedChanges(state: GoalEditorUiState): Boolean {
        val baseline = initialSnapshot ?: return false
        if (state.isLoading) return false
        return state.quickInput.isNotBlank() || GoalRuleDefaults.toGoalInput(state) != baseline
    }

    private fun refreshBaseline() {
        baselineJob?.cancel()
        val snapshot = _uiState.value
        val candidateInput = GoalRuleDefaults.toGoalInput(snapshot)
        baselineJob = viewModelScope.launch {
            val baseline = try {
                val now = clock.instant()
                val today = now.atZone(zoneId).toLocalDate()
                val entries = entryRepository.observeEntriesInDateRange(
                    startInclusive = today.minusDays(28),
                    endInclusive = today.plusDays(1)
                ).first()
                val plans = plannedEntryRepository?.observeAllPlannedEntries()?.first().orEmpty()
                val schedule = mealReminderStore.getSchedule()
                mealBalanceEngine?.warmUp()
                val balanceParser = mealBalanceEngine?.parser?.value ?: MealBalanceParser()
                val balanceOverrides = mealBalanceOverrideRepository?.observeOverrides()?.first()
                    ?.forLoggedItems(entries.flatMap { it.items }.associate { it.id to it.description })
                    ?: MealBalanceOverrides()
                withContext(computationDispatcher) {
                    GoalsEvaluator.computeBaseline(
                        input = candidateInput,
                        entries = entries,
                        plannedEntries = plans,
                        reminderSchedule = schedule,
                        zoneId = zoneId,
                        now = now,
                        balanceParser = balanceParser,
                        balanceOverrides = balanceOverrides
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            _uiState.update { it.copy(baseline = baseline) }
        }
    }

    companion object {
        fun factory(
            goalId: Long?,
            goalRepository: GoalRepository,
            entryRepository: EntryRepository,
            plannedEntryRepository: PlannedEntryRepository?,
            mealReminderStore: MealReminderStore,
            goalAiParser: GoalAiParser?,
            foodAutocompleteRepository: FoodAutocompleteRepository? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            signalEventCollector: SignalEventCollector,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                GoalEditorViewModel(
                    goalId = goalId,
                    goalRepository = goalRepository,
                    entryRepository = entryRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    mealReminderStore = mealReminderStore,
                    goalAiParser = goalAiParser,
                    foodAutocompleteRepository = foodAutocompleteRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    signalEventCollector = signalEventCollector,
                    clock = clock,
                    zoneId = zoneId
                )
            }
        }
    }
}
