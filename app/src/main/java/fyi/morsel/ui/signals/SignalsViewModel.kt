package fyi.morsel.ui.signals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.goals.GoalsSummarySnapshot
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalsCalculator
import fyi.morsel.data.signals.SignalsPreferences
import fyi.morsel.data.signals.SignalsPreferencesStore
import fyi.morsel.data.signals.SignalsSnapshot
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class SignalsTimeContext(val zoneId: ZoneId, val locale: Locale, val revision: Long)

/**
 * In-memory Signals UI state. Never persisted to disk or `SavedStateHandle`.
 */
data class SignalsUiState(
    val isLoading: Boolean = true,
    val preferences: SignalsPreferences = SignalsPreferences(),
    val snapshot: SignalsSnapshot? = null,
    val goalsSummary: GoalsSummarySnapshot? = null,
    val hasAnyEntriesEver: Boolean = false,
    val isClearingActions: Boolean = false
)

class SignalsViewModel(
    private val entryRepository: EntryRepository,
    private val signalEventRepository: SignalEventRepository? = null,
    private val savedPlaceRepository: SavedPlaceRepository? = null,
    private val mealReminderStore: MealReminderStore,
    private val signalsPreferencesStore: SignalsPreferencesStore,
    private val goalRepository: GoalRepository? = null,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    initialZoneId: ZoneId = ZoneId.systemDefault(),
    initialLocale: Locale = Locale.getDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val prefsLoaded = MutableStateFlow(false)
    private val timeContext = MutableStateFlow(SignalsTimeContext(initialZoneId, initialLocale, revision = 0L))
    private val isClearingActions = MutableStateFlow(false)

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<SignalsUiState> = combine(
        prefsLoaded,
        signalsPreferencesStore.preferences,
        timeContext
    ) { loaded, prefs, time ->
        Triple(loaded, prefs, time)
    }.flatMapLatest { (loaded, prefs, time) ->
        if (!loaded) {
            return@flatMapLatest flowOf(SignalsUiState(isLoading = true, preferences = prefs))
        }
        val now = clock.instant()
        val bounds = SignalsCalculator.queryBounds(
            now = now,
            zoneId = time.zoneId,
            windowDays = prefs.selectedWindowDays
        )
        val entriesFlow = entryRepository.observeEntriesBetween(
            startInclusive = bounds.entryStartInclusive,
            endInclusive = bounds.entryEndInclusive
        )
        val hasAnyEntriesEverFlow = entryRepository.observeHasAnyEntries()
        val eventsFlow = signalEventRepository?.observeEventsBetween(
            startInclusive = bounds.eventStartInclusive,
            endInclusive = bounds.eventEndInclusive
        ) ?: flowOf(emptyList())
        val savedPlacesFlow = savedPlaceRepository?.observeSavedPlaces() ?: flowOf(emptyList())
        val activeGoalsFlow = goalRepository?.observeActiveGoals() ?: flowOf(emptyList())
        val plannedEntriesFlow = plannedEntryRepository?.observeAllPlannedEntries() ?: flowOf(emptyList())
        val balanceFlow = combine(
            mealBalanceEngine?.parser ?: flowOf(MealBalanceParser()),
            mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides())
        ) { parser, storedOverrides -> parser to storedOverrides }

        combine(
            combine(entriesFlow, hasAnyEntriesEverFlow) { entries, hasAnyEver -> entries to hasAnyEver },
            combine(eventsFlow, activeGoalsFlow, plannedEntriesFlow) { events, goals, plans ->
                Triple(events, goals, plans)
            },
            combine(savedPlacesFlow, balanceFlow) { places, balance -> places to balance },
            mealReminderStore.schedule,
            isClearingActions
        ) {
                (entries, hasAnyEver),
                (events, activeGoals, plannedEntries),
                (savedPlaces, balancePair),
                reminderSchedule,
                clearing
            ->
            val (balanceParser, storedOverrides) = balancePair
            val loggedOverrides = storedOverrides.forLoggedItems(
                entries.flatMap { it.items }.associate { it.id to it.description }
            )
            val currentNow = clock.instant()
            val snapshot = SignalsCalculator.calculate(
                entries = entries,
                events = events,
                reminderSchedule = reminderSchedule,
                savedPlaces = savedPlaces,
                preferences = prefs,
                zoneId = time.zoneId,
                now = currentNow,
                balanceParser = balanceParser,
                balanceOverrides = loggedOverrides
            )
            val goalsSummary = GoalsEvaluator.summarizeForSignals(
                activeGoals = activeGoals,
                entries = entries,
                plannedEntries = plannedEntries,
                reminderSchedule = reminderSchedule,
                zoneId = time.zoneId,
                locale = time.locale,
                now = currentNow,
                windowStartDate = snapshot.windowStartDate,
                balanceParser = balanceParser,
                balanceOverrides = loggedOverrides
            )
            SignalsUiState(
                isLoading = false,
                preferences = prefs,
                snapshot = snapshot,
                goalsSummary = goalsSummary,
                hasAnyEntriesEver = hasAnyEver,
                isClearingActions = clearing
            )
        }.flowOn(computationDispatcher)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = SignalsUiState(
            isLoading = true,
            preferences = signalsPreferencesStore.preferences.value
        )
    )

    init {
        viewModelScope.launch {
            signalsPreferencesStore.getPreferences()
            mealReminderStore.getSchedule()
            mealBalanceEngine?.warmUp()
            prefsLoaded.value = true
        }
    }

    fun selectWindowDays(windowDays: Int) {
        viewModelScope.launch {
            signalsPreferencesStore.setSelectedWindowDays(windowDays)
        }
    }

    fun setActionCollectionEnabled(enabled: Boolean) {
        viewModelScope.launch {
            signalsPreferencesStore.setActionCollectionEnabled(enabled)
        }
    }

    fun setLateNightHour(hour: Int) {
        viewModelScope.launch {
            signalsPreferencesStore.setLateNightHour(hour)
        }
    }

    fun clearRecordedActions() {
        val repo = signalEventRepository ?: return
        if (isClearingActions.value) return
        isClearingActions.value = true
        viewModelScope.launch {
            try {
                repo.clearAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort clear; keep UI responsive if storage is unavailable.
            } finally {
                isClearingActions.value = false
            }
        }
    }

    /** Re-evaluates date windows when wall-clock time or device time zone changes. */
    fun onTimeChanged(zoneId: ZoneId, locale: Locale = timeContext.value.locale) {
        timeContext.update { SignalsTimeContext(zoneId = zoneId, locale = locale, revision = it.revision + 1L) }
    }

    companion object {
        private const val STOP_TIMEOUT_MILLIS = 5_000L

        fun factory(
            entryRepository: EntryRepository,
            signalEventRepository: SignalEventRepository?,
            savedPlaceRepository: SavedPlaceRepository?,
            mealReminderStore: MealReminderStore,
            signalsPreferencesStore: SignalsPreferencesStore,
            goalRepository: GoalRepository? = null,
            plannedEntryRepository: PlannedEntryRepository? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault()
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SignalsViewModel(
                    entryRepository = entryRepository,
                    signalEventRepository = signalEventRepository,
                    savedPlaceRepository = savedPlaceRepository,
                    mealReminderStore = mealReminderStore,
                    signalsPreferencesStore = signalsPreferencesStore,
                    goalRepository = goalRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    clock = clock,
                    initialZoneId = zoneId,
                    initialLocale = locale
                )
            }
        }
    }
}
