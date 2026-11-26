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
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalBaseline
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.goals.GoalTextParser
import fyi.morsel.data.goals.GoalTitleGenerator
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.goals.PlateBalanceGoalRuleType
import fyi.morsel.data.goals.PlateBalanceGoalSpec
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
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class EatingWindowRuleType {
    BEFORE_CUTOFF,
    MAX_SPAN
}

enum class GoalDurationPreset {
    ONGOING,
    FOUR_WEEKS,
    NINETY_DAYS,
    CUSTOM
}

sealed interface GoalEditorEvent {
    data object Saved : GoalEditorEvent
    data object NotFound : GoalEditorEvent
    data class Deleted(val goal: Goal) : GoalEditorEvent
}

enum class GoalEditorActionError {
    SaveFailed,
    DeleteFailed
}

/**
 * In-memory SMART goal editor state. Never written to `SavedStateHandle`.
 */
data class GoalEditorUiState(
    val isEditMode: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val quickInput: String = "",
    val quickInputConfidence: ParseConfidence? = null,
    val canParseWithAi: Boolean = false,
    val isParsingWithAi: Boolean = false,
    val aiParseError: Boolean = false,
    val category: GoalCategory = GoalCategory.PREPARATION,
    val operator: GoalOperator = GoalOperator.AT_MOST,
    val targetCount: Int = 2,
    val targetUnit: GoalTargetUnit = GoalTargetUnit.ENTRIES,
    val period: GoalPeriod = GoalPeriod.WEEKLY,
    val preparations: Set<Preparation> = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
    val slot: EntrySlot = EntrySlot.BREAKFAST,
    val maxDriftMinutes: Int? = null,
    val eatingWindowRuleType: EatingWindowRuleType = EatingWindowRuleType.BEFORE_CUTOFF,
    val cutoffMinute: Int = 21 * 60,
    val maxWindowMinutes: Int = 10 * 60,
    val keyword: String = "",
    val keywordSuggestions: List<FoodAutocompleteSuggestion> = emptyList(),
    val itemTypeFilter: ItemType? = null,
    val requireFlag: Boolean = false,
    val plateBalanceRuleType: PlateBalanceGoalRuleType = PlateBalanceGoalRuleType.BALANCED_MEALS,
    val plateBalanceCategory: PlateCategory = PlateCategory.VEGETABLES,
    val plateBalanceSlot: EntrySlot? = null,
    val durationPreset: GoalDurationPreset = GoalDurationPreset.ONGOING,
    val startDate: LocalDate = LocalDate.EPOCH,
    val endDate: LocalDate? = null,
    val title: String = "",
    val titleManuallyEdited: Boolean = false,
    val motivationNote: String = "",
    val status: GoalStatus = GoalStatus.ACTIVE,
    val pinnedToHome: Boolean = false,
    val canPinMore: Boolean = true,
    val baseline: GoalBaseline? = null,
    val actionError: GoalEditorActionError? = null,
    val hasUnsavedChanges: Boolean = false
) {
    val canSave: Boolean
        get() {
            if (isLoading || isSaving) return false
            val trimmedTitle = title.trim()
            if (trimmedTitle.isEmpty() || trimmedTitle.length > GoalRepository.MAX_TITLE_LENGTH) return false
            if (motivationNote.trim().length > GoalRepository.MAX_MOTIVATION_LENGTH) return false
            if (targetCount !in GoalRepository.MIN_TARGET_COUNT..GoalRepository.MAX_TARGET_COUNT) return false
            if (targetUnit !in category.allowedUnits()) return false
            if (endDate != null && endDate.isBefore(startDate)) return false
            return when (category) {
                GoalCategory.PREPARATION -> preparations.isNotEmpty()

                GoalCategory.MEAL_SLOT_CONSISTENCY -> true

                GoalCategory.EATING_WINDOW -> true

                GoalCategory.KEYWORD_FREQUENCY ->
                    keyword.trim().length in GoalRepository.MIN_KEYWORD_LENGTH..GoalRepository.MAX_KEYWORD_LENGTH

                GoalCategory.LOGGING_HABIT,
                GoalCategory.PLAN_ADHERENCE -> true

                GoalCategory.PLATE_BALANCE -> targetUnit in plateBalanceRuleType.allowedUnits()
            }
        }

    val effectiveAllowedUnits: List<GoalTargetUnit>
        get() = if (category == GoalCategory.PLATE_BALANCE) {
            plateBalanceRuleType.allowedUnits()
        } else {
            category.allowedUnits()
        }
}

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
    private var aiJob: Job? = null
    private var baselineJob: Job? = null
    private var initialSnapshot: GoalInput? = null

    private val _uiState = MutableStateFlow(
        if (goalId == null) {
            val defaultTitle = GoalTitleGenerator.generate(
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_MOST,
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT)
            )
            GoalEditorUiState(
                isEditMode = false,
                isLoading = false,
                startDate = initialToday,
                title = defaultTitle
            ).also { initialSnapshot = it.toGoalInput() }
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
        viewModelScope.launch {
            val pinnedCount = goalRepository.countPinnedActiveGoals()
            val aiReady = try {
                goalAiParser?.isAvailable() == true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (goalId != null) {
                val loaded = goalRepository.getGoal(goalId)
                if (loaded == null) {
                    _events.send(GoalEditorEvent.NotFound)
                    return@launch
                }
                val durationPreset = resolveDurationPreset(loaded.startDate, loaded.endDate)
                val parsedPlateSpec = if (loaded.category == GoalCategory.PLATE_BALANCE) {
                    PlateBalanceGoalSpec.parse(loaded.keyword)
                } else {
                    null
                }
                val loadedState = GoalEditorUiState(
                    isEditMode = true,
                    isLoading = false,
                    canParseWithAi = aiReady,
                    category = loaded.category,
                    operator = loaded.operator,
                    targetCount = loaded.targetCount,
                    targetUnit = loaded.targetUnit,
                    period = loaded.period,
                    preparations = loaded.preparations.ifEmpty { setOf(Preparation.DINING_OUT) },
                    slot = loaded.slot ?: EntrySlot.BREAKFAST,
                    maxDriftMinutes = loaded.maxDriftMinutes,
                    eatingWindowRuleType = if (loaded.maxWindowMinutes != null && loaded.cutoffMinute == null) {
                        EatingWindowRuleType.MAX_SPAN
                    } else {
                        EatingWindowRuleType.BEFORE_CUTOFF
                    },
                    cutoffMinute = loaded.cutoffMinute ?: (21 * 60),
                    maxWindowMinutes = loaded.maxWindowMinutes ?: (10 * 60),
                    keyword = if (loaded.category == GoalCategory.KEYWORD_FREQUENCY) loaded.keyword.orEmpty() else "",
                    itemTypeFilter = loaded.itemTypeFilter,
                    requireFlag = loaded.requireFlag,
                    plateBalanceRuleType = parsedPlateSpec?.ruleType ?: PlateBalanceGoalRuleType.BALANCED_MEALS,
                    plateBalanceCategory = parsedPlateSpec?.category ?: PlateCategory.VEGETABLES,
                    plateBalanceSlot = if (loaded.category == GoalCategory.PLATE_BALANCE) loaded.slot else null,
                    durationPreset = durationPreset,
                    startDate = loaded.startDate,
                    endDate = loaded.endDate,
                    title = loaded.title,
                    titleManuallyEdited = true,
                    motivationNote = loaded.motivationNote.orEmpty(),
                    status = loaded.status,
                    pinnedToHome = loaded.pinnedToHome,
                    canPinMore = loaded.pinnedToHome || pinnedCount < GoalRepository.MAX_PINNED_GOALS,
                    hasUnsavedChanges = false
                )
                initialSnapshot = loadedState.toGoalInput()
                _uiState.value = loadedState
            } else {
                _uiState.update {
                    it.copy(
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
        aiJob = viewModelScope.launch {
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
                _uiState.update { it.copy(isParsingWithAi = false) }
            }
        }
    }

    fun cancelAiParse() {
        aiJob?.cancel()
        aiJob = null
        _uiState.update { it.copy(isParsingWithAi = false) }
    }

    fun onCategoryChange(category: GoalCategory) {
        updateRuleState { state ->
            val allowedUnits = if (category == GoalCategory.PLATE_BALANCE) {
                state.plateBalanceRuleType.allowedUnits()
            } else {
                category.allowedUnits()
            }
            val nextUnit = if (state.targetUnit in allowedUnits) state.targetUnit else allowedUnits.first()
            val nextOperator = when (category) {
                GoalCategory.PREPARATION -> if (Preparation.HOMEMADE in state.preparations) {
                    GoalOperator.AT_LEAST
                } else {
                    GoalOperator.AT_MOST
                }

                GoalCategory.MEAL_SLOT_CONSISTENCY,
                GoalCategory.EATING_WINDOW,
                GoalCategory.LOGGING_HABIT,
                GoalCategory.PLAN_ADHERENCE -> GoalOperator.AT_LEAST

                GoalCategory.KEYWORD_FREQUENCY -> state.operator

                GoalCategory.PLATE_BALANCE -> state.plateBalanceRuleType.defaultOperator()
            }
            val nextCount = when (category) {
                GoalCategory.PREPARATION -> 2

                GoalCategory.MEAL_SLOT_CONSISTENCY,
                GoalCategory.EATING_WINDOW -> if (state.period == GoalPeriod.WEEKLY) 5 else 1

                GoalCategory.KEYWORD_FREQUENCY -> 1

                GoalCategory.LOGGING_HABIT,
                GoalCategory.PLAN_ADHERENCE -> 5

                GoalCategory.PLATE_BALANCE -> when (state.plateBalanceRuleType) {
                    PlateBalanceGoalRuleType.BALANCED_MEALS -> if (state.period == GoalPeriod.DAILY) 2 else 10
                    PlateBalanceGoalRuleType.BALANCED_DAYS -> if (state.period == GoalPeriod.DAILY) 1 else 5
                    PlateBalanceGoalRuleType.INCLUDE_CATEGORY -> if (state.period == GoalPeriod.DAILY) 1 else 5
                    PlateBalanceGoalRuleType.LIMIT_CATEGORY -> 1
                }
            }
            state.copy(
                category = category,
                operator = nextOperator,
                targetUnit = nextUnit,
                targetCount = nextCount
            )
        }
    }

    fun onPlateBalanceRuleTypeChange(ruleType: PlateBalanceGoalRuleType) {
        updateRuleState { state ->
            val allowedUnits = ruleType.allowedUnits()
            val nextUnit = if (state.targetUnit in allowedUnits) state.targetUnit else allowedUnits.first()
            val nextCategory = when (ruleType) {
                PlateBalanceGoalRuleType.INCLUDE_CATEGORY ->
                    if (state.plateBalanceCategory.isModeration) {
                        PlateCategory.VEGETABLES
                    } else {
                        state.plateBalanceCategory
                    }

                PlateBalanceGoalRuleType.LIMIT_CATEGORY ->
                    if (!state.plateBalanceCategory.isModeration) {
                        PlateCategory.SUGARY_DRINK
                    } else {
                        state.plateBalanceCategory
                    }

                else -> state.plateBalanceCategory
            }
            val nextCount = when (ruleType) {
                PlateBalanceGoalRuleType.BALANCED_MEALS -> if (state.period == GoalPeriod.DAILY) 2 else 10
                PlateBalanceGoalRuleType.BALANCED_DAYS -> if (state.period == GoalPeriod.DAILY) 1 else 5
                PlateBalanceGoalRuleType.INCLUDE_CATEGORY -> if (state.period == GoalPeriod.DAILY) 1 else 5
                PlateBalanceGoalRuleType.LIMIT_CATEGORY -> 1
            }
            state.copy(
                plateBalanceRuleType = ruleType,
                plateBalanceCategory = nextCategory,
                operator = ruleType.defaultOperator(),
                targetUnit = nextUnit,
                targetCount = nextCount
            )
        }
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
            repo.observeSuggestionsFor(requestFlow).collect { suggestions ->
                _uiState.update { state ->
                    if (state.keywordSuggestions == suggestions) state else state.copy(keywordSuggestions = suggestions)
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
            val endDate = when (preset) {
                GoalDurationPreset.ONGOING -> null
                GoalDurationPreset.FOUR_WEEKS -> state.startDate.plusWeeks(4).minusDays(1)
                GoalDurationPreset.NINETY_DAYS -> state.startDate.plusDays(89)
                GoalDurationPreset.CUSTOM -> state.endDate ?: state.startDate.plusWeeks(4).minusDays(1)
            }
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
        val state = _uiState.value
        if (!state.canSave) return

        aiJob?.cancel()
        _uiState.update { it.copy(isSaving = true, actionError = null) }
        val input = state.toGoalInput()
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
        val nextStatus = if (_uiState.value.status == GoalStatus.PAUSED) GoalStatus.ACTIVE else GoalStatus.PAUSED
        viewModelScope.launch {
            if (goalRepository.setStatus(targetId, nextStatus)) {
                val action = if (nextStatus == GoalStatus.PAUSED) {
                    GoalStatusChangeAction.PAUSED
                } else {
                    GoalStatusChangeAction.RESUMED
                }
                signalEventCollector.record(SignalEventDraft.goalStatusChanged(action))
                initialSnapshot = initialSnapshot?.copy(
                    status = nextStatus,
                    pinnedToHome = if (nextStatus == GoalStatus.ACTIVE) {
                        initialSnapshot?.pinnedToHome == true
                    } else {
                        false
                    }
                )
                updateEditorState {
                    it.copy(
                        status = nextStatus,
                        pinnedToHome = if (nextStatus == GoalStatus.ACTIVE) it.pinnedToHome else false
                    )
                }
            }
        }
    }

    fun archive() {
        val targetId = goalId ?: return
        viewModelScope.launch {
            if (goalRepository.setStatus(targetId, GoalStatus.ARCHIVED)) {
                signalEventCollector.record(SignalEventDraft.goalStatusChanged(GoalStatusChangeAction.ARCHIVED))
                _events.send(GoalEditorEvent.Saved)
            }
        }
    }

    fun delete() {
        val targetId = goalId ?: return
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isSaving = true, actionError = null) }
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
            val preset = resolveDurationPreset(input.startDate, input.endDate)
            state.copy(
                quickInputConfidence = confidence,
                aiParseError = false,
                category = input.category,
                operator = input.operator,
                targetCount = input.targetCount,
                targetUnit = input.targetUnit,
                period = input.period,
                preparations = if (input.preparations.isNotEmpty()) input.preparations else state.preparations,
                slot = input.slot ?: state.slot,
                eatingWindowRuleType = if (input.maxWindowMinutes != null && input.cutoffMinute == null) {
                    EatingWindowRuleType.MAX_SPAN
                } else {
                    EatingWindowRuleType.BEFORE_CUTOFF
                },
                cutoffMinute = input.cutoffMinute ?: state.cutoffMinute,
                maxWindowMinutes = input.maxWindowMinutes ?: state.maxWindowMinutes,
                keyword = input.keyword ?: state.keyword,
                itemTypeFilter = input.itemTypeFilter,
                requireFlag = input.requireFlag,
                durationPreset = preset,
                startDate = input.startDate,
                endDate = input.endDate,
                title = input.title,
                titleManuallyEdited = false
            )
        }
        refreshBaseline()
    }

    private fun updateRuleState(transform: (GoalEditorUiState) -> GoalEditorUiState) {
        updateEditorState { current ->
            val updated = transform(current)
            if (updated.titleManuallyEdited) {
                updated
            } else {
                updated.copy(title = autoTitleFor(updated))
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
        return state.quickInput.isNotBlank() || state.toGoalInput() != baseline
    }

    private fun autoTitleFor(state: GoalEditorUiState): String = GoalTitleGenerator.generate(
        category = state.category,
        operator = state.operator,
        targetCount = state.targetCount,
        targetUnit = state.targetUnit,
        period = state.period,
        preparations = state.preparations,
        slot = if (state.category == GoalCategory.PLATE_BALANCE) state.plateBalanceSlot else state.slot,
        cutoffMinute = if (state.eatingWindowRuleType == EatingWindowRuleType.BEFORE_CUTOFF) {
            state.cutoffMinute
        } else {
            null
        },
        maxWindowMinutes = if (state.eatingWindowRuleType == EatingWindowRuleType.MAX_SPAN) {
            state.maxWindowMinutes
        } else {
            null
        },
        keyword = if (state.category == GoalCategory.PLATE_BALANCE) {
            PlateBalanceGoalSpec(state.plateBalanceRuleType, state.plateBalanceCategory).encode()
        } else {
            state.keyword
        },
        requireFlag = state.requireFlag
    )

    private fun refreshBaseline() {
        baselineJob?.cancel()
        val snapshot = _uiState.value
        val candidateInput = snapshot.toGoalInput()
        baselineJob = viewModelScope.launch {
            val baseline = try {
                val now = clock.instant()
                val today = now.atZone(zoneId).toLocalDate()
                val startInstant = today.minusDays(29).atStartOfDay(zoneId).toInstant()
                val endInstant = today.plusDays(2).atStartOfDay(zoneId).toInstant()
                val entries = entryRepository.observeEntriesBetween(startInstant, endInstant).first()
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

    private fun GoalEditorUiState.toGoalInput(): GoalInput = GoalInput(
        title = title.trim(),
        motivationNote = motivationNote.trim().takeIf { it.isNotEmpty() },
        category = category,
        operator = operator,
        targetCount = targetCount,
        targetUnit = targetUnit,
        period = period,
        preparations = if (category == GoalCategory.PREPARATION) preparations else emptySet(),
        slot = when (category) {
            GoalCategory.MEAL_SLOT_CONSISTENCY -> slot

            GoalCategory.PLATE_BALANCE ->
                if (plateBalanceRuleType.requiresCategory()) plateBalanceSlot else null

            else -> null
        },
        maxDriftMinutes = if (category == GoalCategory.MEAL_SLOT_CONSISTENCY) maxDriftMinutes else null,
        cutoffMinute = if (category == GoalCategory.EATING_WINDOW &&
            eatingWindowRuleType == EatingWindowRuleType.BEFORE_CUTOFF
        ) {
            cutoffMinute
        } else {
            null
        },
        maxWindowMinutes = if (category == GoalCategory.EATING_WINDOW &&
            eatingWindowRuleType == EatingWindowRuleType.MAX_SPAN
        ) {
            maxWindowMinutes
        } else {
            null
        },
        keyword = when (category) {
            GoalCategory.KEYWORD_FREQUENCY -> keyword.trim()
            GoalCategory.PLATE_BALANCE -> PlateBalanceGoalSpec(plateBalanceRuleType, plateBalanceCategory).encode()
            else -> null
        },
        itemTypeFilter = if (category == GoalCategory.PREPARATION || category == GoalCategory.KEYWORD_FREQUENCY) {
            itemTypeFilter
        } else {
            null
        },
        requireFlag = if (category == GoalCategory.LOGGING_HABIT || category == GoalCategory.PLAN_ADHERENCE) {
            requireFlag
        } else {
            false
        },
        startDate = startDate,
        endDate = endDate,
        status = status,
        pinnedToHome = pinnedToHome
    )

    private fun resolveDurationPreset(startDate: LocalDate, endDate: LocalDate?): GoalDurationPreset {
        if (endDate == null) return GoalDurationPreset.ONGOING
        val spanDays = ChronoUnit.DAYS.between(startDate, endDate) + 1
        return when (spanDays) {
            28L -> GoalDurationPreset.FOUR_WEEKS
            90L -> GoalDurationPreset.NINETY_DAYS
            else -> GoalDurationPreset.CUSTOM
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
