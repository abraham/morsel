package fyi.morsel.ui.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStarterTemplate
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.goals.PinGoalResult
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.signals.GoalCreationSource
import fyi.morsel.data.signals.GoalStatusChangeAction
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class GoalsTimeContext(val zoneId: ZoneId, val locale: Locale, val revision: Long)

private data class GoalsTransientState(
    val pausedSectionExpanded: Boolean = false,
    val pinLimitReached: Boolean = false,
    val isCreatingTemplate: Boolean = false,
    val actionError: Boolean = false,
    val pendingUndoDelete: PendingGoalUndo? = null
)

data class PendingGoalUndo(val eventId: Long, val goal: Goal)

/**
 * In-memory Goals screen state. Never written to `SavedStateHandle` or `SharedPreferences`.
 */
data class GoalsUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val actionError: Boolean = false,
    val activeGoals: List<GoalEvaluation> = emptyList(),
    val pausedAndCompletedGoals: List<GoalEvaluation> = emptyList(),
    val pausedSectionExpanded: Boolean = false,
    val pinLimitReached: Boolean = false,
    val pendingUndoDelete: PendingGoalUndo? = null
) {
    val isEmpty: Boolean
        get() = activeGoals.isEmpty() && pausedAndCompletedGoals.isEmpty()
}

class GoalsViewModel(
    private val goalRepository: GoalRepository,
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val mealReminderStore: MealReminderStore,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    private val clock: Clock = Clock.systemUTC(),
    initialZoneId: ZoneId = ZoneId.systemDefault(),
    initialLocale: Locale = Locale.getDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val timeContext = MutableStateFlow(GoalsTimeContext(initialZoneId, initialLocale, revision = 0L))
    private val transientState = MutableStateFlow(GoalsTransientState())
    private val retryTrigger = MutableStateFlow(0L)
    private var nextUndoEventId = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<GoalsUiState> = retryTrigger.flatMapLatest {
        combine(
            combine(
                goalRepository.observeAllGoals(),
                entryRepository.observeEntries(),
                plannedEntryRepository?.observeAllPlannedEntries() ?: flowOf(emptyList())
            ) { goals, entries, plans -> Triple(goals, entries, plans) },
            combine(
                mealReminderStore.schedule,
                mealBalanceEngine?.parser ?: flowOf(MealBalanceParser()),
                mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides())
            ) { reminderSchedule, balanceParser, storedOverrides ->
                Triple(reminderSchedule, balanceParser, storedOverrides)
            },
            transientState,
            timeContext
        ) { (goals, entries, plans), (reminderSchedule, balanceParser, storedOverrides), transient, time ->
            val now = clock.instant()
            val loggedOverrides = storedOverrides.forLoggedItems(
                entries.flatMap { it.items }.associate { it.id to it.description }
            )
            val evaluated = goals.map { goal ->
                GoalsEvaluator.evaluate(
                    goal = goal,
                    entries = entries,
                    plannedEntries = plans,
                    reminderSchedule = reminderSchedule,
                    zoneId = time.zoneId,
                    locale = time.locale,
                    now = now,
                    balanceParser = balanceParser,
                    balanceOverrides = loggedOverrides
                )
            }
            val active = evaluated.filter { it.goal.status == GoalStatus.ACTIVE && !it.isCompleted }
            val pausedAndCompleted = evaluated.filter { it.goal.status != GoalStatus.ACTIVE || it.isCompleted }

            GoalsUiState(
                isLoading = false,
                loadError = false,
                actionError = transient.actionError,
                activeGoals = active,
                pausedAndCompletedGoals = pausedAndCompleted,
                pausedSectionExpanded = transient.pausedSectionExpanded,
                pinLimitReached = transient.pinLimitReached,
                pendingUndoDelete = transient.pendingUndoDelete
            )
        }
            .flowOn(computationDispatcher)
            .catch { e ->
                if (e is CancellationException) throw e
                emit(GoalsUiState(isLoading = false, loadError = true))
            }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = GoalsUiState(isLoading = true)
    )

    init {
        viewModelScope.launch {
            try {
                mealReminderStore.getSchedule()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort schedule warm-up; goals still evaluate with defaults.
            }
        }
    }

    fun retryLoad() {
        retryTrigger.update { it + 1L }
    }

    fun dismissActionError() {
        transientState.update { it.copy(actionError = false) }
    }

    fun createFromTemplate(template: GoalStarterTemplate) {
        var started = false
        transientState.update { state ->
            if (state.isCreatingTemplate) {
                state
            } else {
                started = true
                state.copy(isCreatingTemplate = true, actionError = false)
            }
        }
        if (!started) return

        val today = clock.instant().atZone(timeContext.value.zoneId).toLocalDate()
        val input = template.input(today)
        viewModelScope.launch {
            try {
                goalRepository.createGoal(input)
                signalEventCollector.record(
                    SignalEventDraft.goalCreated(
                        source = GoalCreationSource.TEMPLATE,
                        targetCount = input.targetCount
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            } finally {
                transientState.update { it.copy(isCreatingTemplate = false) }
            }
        }
    }

    fun togglePinned(goalId: Long, pinned: Boolean) {
        viewModelScope.launch {
            try {
                when (goalRepository.setPinned(goalId, pinned)) {
                    PinGoalResult.LimitReached -> transientState.update { it.copy(pinLimitReached = true) }

                    PinGoalResult.Updated,
                    PinGoalResult.NotFound -> transientState.update { it.copy(pinLimitReached = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun setStatus(goalId: Long, status: GoalStatus) {
        viewModelScope.launch {
            try {
                if (goalRepository.setStatus(goalId, status)) {
                    val action = when (status) {
                        GoalStatus.ACTIVE -> GoalStatusChangeAction.RESUMED
                        GoalStatus.PAUSED -> GoalStatusChangeAction.PAUSED
                        GoalStatus.ARCHIVED -> GoalStatusChangeAction.ARCHIVED
                    }
                    signalEventCollector.record(SignalEventDraft.goalStatusChanged(action))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun deleteGoal(goalId: Long) {
        viewModelScope.launch {
            try {
                val deleted = goalRepository.deleteGoal(goalId) ?: return@launch
                signalEventCollector.record(SignalEventDraft.goalStatusChanged(GoalStatusChangeAction.DELETED))
                nextUndoEventId += 1L
                transientState.update { it.copy(pendingUndoDelete = PendingGoalUndo(nextUndoEventId, deleted)) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun onGoalDeletedExternally(goal: Goal) {
        nextUndoEventId += 1L
        transientState.update { it.copy(pendingUndoDelete = PendingGoalUndo(nextUndoEventId, goal)) }
    }

    fun undoDelete() {
        val pending = transientState.value.pendingUndoDelete ?: return
        transientState.update { it.copy(pendingUndoDelete = null) }
        viewModelScope.launch {
            try {
                goalRepository.restoreGoal(pending.goal)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transientState.update { it.copy(actionError = true) }
            }
        }
    }

    fun dismissUndo(eventId: Long) {
        transientState.update { state ->
            if (state.pendingUndoDelete?.eventId == eventId) state.copy(pendingUndoDelete = null) else state
        }
    }

    fun dismissPinLimitMessage() {
        transientState.update { it.copy(pinLimitReached = false) }
    }

    fun togglePausedSectionExpanded() {
        transientState.update { it.copy(pausedSectionExpanded = !it.pausedSectionExpanded) }
    }

    fun onTimeChanged(zoneId: ZoneId, locale: Locale) {
        timeContext.update { GoalsTimeContext(zoneId, locale, it.revision + 1L) }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            goalRepository: GoalRepository,
            entryRepository: EntryRepository,
            plannedEntryRepository: PlannedEntryRepository?,
            mealReminderStore: MealReminderStore,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            signalEventCollector: SignalEventCollector,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                GoalsViewModel(
                    goalRepository = goalRepository,
                    entryRepository = entryRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    mealReminderStore = mealReminderStore,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    signalEventCollector = signalEventCollector,
                    clock = clock,
                    initialZoneId = zoneId,
                    initialLocale = locale
                )
            }
        }
    }
}
