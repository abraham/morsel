package fyi.morsel.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.ai.MealBalanceAiParser
import fyi.morsel.data.ai.MealBalanceAiResult
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.goals.Goal
import fyi.morsel.data.goals.GoalEvaluation
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalsEvaluator
import fyi.morsel.data.notifications.MealReminderSchedule
import fyi.morsel.data.notifications.MealReminderStore
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.goals.PendingGoalUndo
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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

private data class TimeContext(val zoneId: ZoneId, val locale: Locale, val revision: Long)

private data class BalanceComputationInputs(
    val parser: MealBalanceParser?,
    val overrides: StoredMealBalanceOverrides,
    val canAnalyzeWithGemma: Boolean,
    val isAnalyzingWithGemma: Boolean,
    val gemmaError: Boolean
)

private data class LogDataInputs(
    val entries: List<LogEntry>,
    val plannedEntries: List<PlannedEntry>,
    val uncheckedShoppingCount: Int,
    val pinnedGoalInputs: Triple<List<Goal>, List<PlannedEntry>, MealReminderSchedule>,
    val balance: BalanceComputationInputs
)

private data class CalendarViewState(
    val zoomLevel: CalendarZoomLevel = CalendarZoomLevel.DAY,
    val anchorDate: LocalDate,
    val scrollCommand: CalendarScrollCommand? = null
)

data class PendingUndoDelete(val eventId: Long, val entry: LogEntry)

sealed interface PendingPlanUndo {
    val eventId: Long

    data class BatchCreated(override val eventId: Long, val batchId: String, val count: Int) : PendingPlanUndo

    data class LoggedPlannedEntry(override val eventId: Long, val plannedEntryId: Long) : PendingPlanUndo

    data class SkippedPlannedEntry(override val eventId: Long, val plannedEntryId: Long) : PendingPlanUndo

    data class DeletedPlannedEntry(override val eventId: Long, val entry: PlannedEntry) : PendingPlanUndo

    data class WeekPlanReplaced(
        override val eventId: Long,
        val batchId: String,
        val savedCount: Int,
        val previousPlans: List<PlannedEntry>
    ) : PendingPlanUndo
}

data class LogUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val actionError: Boolean = false,
    val today: LocalDate = LocalDate.EPOCH,
    val zoomLevel: CalendarZoomLevel = CalendarZoomLevel.DAY,
    val anchorDate: LocalDate = LocalDate.EPOCH,
    val daySections: List<CalendarDaySection> = emptyList(),
    val weekSections: List<CalendarWeekSection> = emptyList(),
    val monthSections: List<CalendarMonthSection> = emptyList(),
    val selectedFilter: ItemType? = null,
    val showTypeFilter: Boolean = false,
    val hasAnyItems: Boolean = false,
    val activeShoppingListUncheckedCount: Int = 0,
    val pinnedGoals: List<GoalEvaluation> = emptyList(),
    val pendingUndo: PendingUndoDelete? = null,
    val pendingPlanUndo: PendingPlanUndo? = null,
    val pendingGoalUndo: PendingGoalUndo? = null,
    val pendingPhotoStates: Map<String, PendingPhotoUiStatus> = emptyMap(),
    val pendingPhotoDownloadError: PendingPhotoDownloadError? = null,
    val scrollCommand: CalendarScrollCommand? = null,
    val canAnalyzeBalanceWithGemma: Boolean = false,
    val isAnalyzingBalanceWithGemma: Boolean = false,
    val gemmaBalanceError: Boolean = false
)

class LogViewModel(
    private val entryRepository: EntryRepository,
    private val plannedEntryRepository: PlannedEntryRepository? = null,
    private val shoppingListRepository: ShoppingListRepository? = null,
    private val goalRepository: GoalRepository? = null,
    private val mealReminderStore: MealReminderStore? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
    private val mealBalanceAiParser: MealBalanceAiParser? = null,
    private val clock: Clock = Clock.systemUTC(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
    private val onFinalizeDelete: suspend (LogEntry) -> Unit = {},
    downloadPendingPhotoNow: (suspend (String) -> SinglePhotoDownloadResult)? = null
) : ViewModel() {
    private val pendingPhotoController = LogPendingPhotoController(
        scope = viewModelScope,
        downloadPhotoNow = downloadPendingPhotoNow
    )
    private var nextUndoEventId = 0L
    private var nextScrollCommandId = 0L
    private var gemmaBalanceJob: Job? = null
    private val initialToday = clock.instant().atZone(zoneId).toLocalDate()
    private val pendingUndo = MutableStateFlow<PendingUndoDelete?>(null)
    private val pendingPlanUndo = MutableStateFlow<PendingPlanUndo?>(null)
    private val pendingGoalUndo = MutableStateFlow<PendingGoalUndo?>(null)
    private val selectedFilter = MutableStateFlow<ItemType?>(null)
    private val calendarState = MutableStateFlow(CalendarViewState(anchorDate = initialToday))
    private val canAnalyzeBalanceWithGemma = MutableStateFlow(false)
    private val isAnalyzingBalanceWithGemma = MutableStateFlow(false)
    private val gemmaBalanceError = MutableStateFlow(false)
    private val actionError = MutableStateFlow(false)
    private val retryTrigger = MutableStateFlow(0L)

    // A new value (even with the same zone) re-evaluates "today", e.g. after midnight.
    private val timeContext = MutableStateFlow(TimeContext(zoneId, locale, revision = 0))

    @OptIn(ExperimentalCoroutinesApi::class)
    private val visiblePlannedEntries = timeContext.flatMapLatest { time ->
        val today = clock.instant().atZone(time.zoneId).toLocalDate()
        plannedEntryRepository?.observeVisiblePlannedEntries(today) ?: flowOf(emptyList())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val pinnedGoalInputs = (goalRepository?.observePinnedActiveGoals() ?: flowOf(emptyList()))
        .flatMapLatest { pinnedGoals ->
            if (pinnedGoals.isEmpty()) {
                flowOf(Triple(emptyList(), emptyList<PlannedEntry>(), MealReminderSchedule.default()))
            } else {
                combine(
                    plannedEntryRepository?.observeAllPlannedEntries() ?: flowOf(emptyList()),
                    mealReminderStore?.schedule ?: flowOf(MealReminderSchedule.default())
                ) { allPlans, reminderSchedule ->
                    Triple(pinnedGoals, allPlans, reminderSchedule)
                }
            }
        }

    private val activeBalanceParser = if (mealBalanceEngine != null) {
        combine(
            mealBalancePreferencesStore.preferences,
            mealBalanceEngine.parser
        ) { prefs, parser ->
            if (prefs.highlightsEnabled) parser else null
        }
    } else {
        flowOf(null)
    }

    private val balanceInputs = combine(
        activeBalanceParser,
        mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides()),
        canAnalyzeBalanceWithGemma,
        isAnalyzingBalanceWithGemma,
        gemmaBalanceError
    ) { parser, overrides, canAi, analyzing, aiError ->
        BalanceComputationInputs(
            parser = parser,
            overrides = overrides,
            canAnalyzeWithGemma = canAi,
            isAnalyzingWithGemma = analyzing,
            gemmaError = aiError
        )
    }

    init {
        if (mealBalanceEngine != null) {
            viewModelScope.launch {
                try {
                    mealBalancePreferencesStore.getPreferences()
                    mealBalanceEngine.warmUp()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Best-effort balance warm-up; log stays functional without highlights.
                }
            }
        }
        val aiParser = mealBalanceAiParser
        if (aiParser != null) {
            viewModelScope.launch {
                canAnalyzeBalanceWithGemma.value = try {
                    aiParser.isAvailable()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<LogUiState> = retryTrigger.flatMapLatest {
        combine(
            combine(
                entryRepository.observeEntries(),
                visiblePlannedEntries,
                shoppingListRepository?.observeUncheckedCount() ?: flowOf(0),
                pinnedGoalInputs,
                balanceInputs
            ) { entries, planned, uncheckedShoppingCount, goalInputs, balance ->
                LogDataInputs(entries, planned, uncheckedShoppingCount, goalInputs, balance)
            },
            selectedFilter,
            calendarState,
            combine(pendingUndo, pendingPlanUndo, pendingGoalUndo) { entryUndo, planUndo, goalUndo ->
                Triple(entryUndo, planUndo, goalUndo)
            },
            timeContext
        ) { inputs, filter, calendar, undos, time ->
            val entries = inputs.entries
            val plannedEntries = inputs.plannedEntries
            val uncheckedShoppingCount = inputs.uncheckedShoppingCount
            val (pinnedGoals, allPlannedEntries, reminderSchedule) = inputs.pinnedGoalInputs
            val (undo, planUndo, goalUndo) = undos
            val now = clock.instant()
            val today = now.atZone(time.zoneId).toLocalDate()
            val firstDayOfWeek = WeekFields.of(time.locale).firstDayOfWeek
            val balanceParserForGoals = inputs.balance.parser ?: MealBalanceParser()
            val loggedDescriptionsForGoals = entries.flatMap { it.items }.associate { it.id to it.description }
            val loggedOverridesForGoals = inputs.balance.overrides.forLoggedItems(loggedDescriptionsForGoals)
            val evaluatedPinnedGoals = if (pinnedGoals.isEmpty()) {
                emptyList()
            } else {
                pinnedGoals.map { goal ->
                    GoalsEvaluator.evaluate(
                        goal = goal,
                        entries = entries,
                        plannedEntries = allPlannedEntries,
                        reminderSchedule = reminderSchedule,
                        zoneId = time.zoneId,
                        locale = time.locale,
                        now = now,
                        balanceParser = balanceParserForGoals,
                        balanceOverrides = loggedOverridesForGoals
                    )
                }
            }
            val hasFood = entries.any { it.hasFood } || plannedEntries.any { it.hasFood }
            val hasDrink = entries.any { it.hasDrink } || plannedEntries.any { it.hasDrink }
            val filteredEntries = if (filter == null) {
                entries
            } else {
                entries.mapNotNull { entry ->
                    val matchingItems = entry.items.filter { it.type == filter }
                    if (matchingItems.isEmpty()) null else entry.copy(items = matchingItems)
                }
            }
            val filteredPlanned = if (filter == null) {
                plannedEntries
            } else {
                plannedEntries.mapNotNull { plan ->
                    val matchingItems = plan.items.filter { it.type == filter }
                    if (matchingItems.isEmpty()) null else plan.copy(items = matchingItems)
                }
            }
            val includeEmptyToday = filteredEntries.isNotEmpty() || filteredPlanned.isNotEmpty()
            val rawDaySections = CalendarProjector.buildDaySections(
                entries = filteredEntries,
                today = today,
                zoneId = time.zoneId,
                includeEmptyTodayAnchor = includeEmptyToday,
                plannedEntries = filteredPlanned
            )
            val balanceParser = inputs.balance.parser
            val storedOverrides = inputs.balance.overrides
            val enrichedDaySections = if (balanceParser == null) {
                rawDaySections
            } else {
                val allLoggedDescriptions = entries.flatMap { it.items }.associate { it.id to it.description }
                val loggedOverrides = storedOverrides.forLoggedItems(allLoggedDescriptions)
                val allPlannedDescriptions = filteredPlanned.flatMap { it.items }.associate { it.id to it.description }
                val plannedOverrides = storedOverrides.forPlannedItems(allPlannedDescriptions)
                val allEntriesByDate = entries.groupBy { it.localDate }
                rawDaySections.map { section ->
                    val fullDayEntries = allEntriesByDate[section.date].orEmpty()
                    val dayBalance = if (fullDayEntries.isNotEmpty()) {
                        MealBalanceCalculator.evaluateDayEntries(
                            date = section.date,
                            dayEntries = fullDayEntries,
                            parser = balanceParser,
                            overrides = loggedOverrides
                        )
                    } else {
                        null
                    }
                    val entryBalances = section.entries.associate { entry ->
                        entry.id to MealBalanceCalculator.evaluateEntry(entry, balanceParser, loggedOverrides)
                    }
                    val plannedBalances = section.plannedEntries.associate { plan ->
                        plan.id to MealBalanceCalculator.evaluatePlannedEntry(plan, balanceParser, plannedOverrides)
                    }
                    section.copy(
                        dayBalance = dayBalance,
                        entryBalances = entryBalances,
                        plannedBalances = plannedBalances
                    )
                }
            }
            LogUiState(
                isLoading = false,
                today = today,
                zoomLevel = calendar.zoomLevel,
                anchorDate = calendar.anchorDate,
                daySections = enrichedDaySections,
                weekSections = CalendarProjector.buildWeekSections(
                    entries = filteredEntries,
                    today = today,
                    zoneId = time.zoneId,
                    firstDayOfWeek = firstDayOfWeek,
                    includeEmptyCurrentWeek = includeEmptyToday,
                    plannedEntries = filteredPlanned
                ),
                monthSections = CalendarProjector.buildMonthSections(
                    entries = filteredEntries,
                    today = today,
                    zoneId = time.zoneId,
                    firstDayOfWeek = firstDayOfWeek,
                    plannedEntries = filteredPlanned
                ),
                selectedFilter = filter,
                showTypeFilter = (hasFood && hasDrink) || filter != null,
                hasAnyItems = entries.isNotEmpty() || plannedEntries.isNotEmpty(),
                activeShoppingListUncheckedCount = uncheckedShoppingCount,
                pinnedGoals = evaluatedPinnedGoals,
                pendingUndo = undo,
                pendingPlanUndo = planUndo,
                pendingGoalUndo = goalUndo,
                scrollCommand = calendar.scrollCommand,
                canAnalyzeBalanceWithGemma = inputs.balance.canAnalyzeWithGemma,
                isAnalyzingBalanceWithGemma = inputs.balance.isAnalyzingWithGemma,
                gemmaBalanceError = inputs.balance.gemmaError
            )
        }
            .flowOn(computationDispatcher)
            .catch { e ->
                if (e is CancellationException) throw e
                emit(LogUiState(isLoading = false, loadError = true, today = initialToday, anchorDate = initialToday))
            }
            .combine(pendingPhotoController.state) { state, pendingPhotos ->
                state.copy(
                    pendingPhotoStates = pendingPhotos.states,
                    pendingPhotoDownloadError = pendingPhotos.error
                )
            }
            .combine(actionError) { state, hasActionError ->
                state.copy(actionError = hasActionError)
            }
    }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LogUiState(isLoading = true, today = initialToday, anchorDate = initialToday)
        )

    fun retryLoad() {
        retryTrigger.update { it + 1L }
    }

    fun dismissActionError() {
        actionError.value = false
    }

    fun downloadPendingPhoto(photoUuid: String) {
        pendingPhotoController.download(photoUuid)
    }

    fun dismissPendingPhotoError(eventId: Long) {
        pendingPhotoController.dismissError(eventId)
    }

    fun onFilterChange(filter: ItemType?) {
        selectedFilter.value = filter
    }

    /** Switches zoom level while anchoring the new view on [focalDate] (or the current anchor date). */
    fun onZoomLevelChange(
        level: CalendarZoomLevel,
        focalDate: LocalDate? = null,
        focalFraction: Float = 0f,
        animate: Boolean = false
    ) {
        calendarState.update { current ->
            val targetDate = focalDate ?: current.anchorDate
            if (current.zoomLevel == level && focalDate == null) return@update current
            nextScrollCommandId += 1
            current.copy(
                zoomLevel = level,
                anchorDate = targetDate,
                scrollCommand = CalendarScrollCommand(
                    id = nextScrollCommandId,
                    level = level,
                    targetDate = targetDate,
                    focalFraction = focalFraction,
                    animate = animate
                )
            )
        }
    }

    /** Updates the visible anchor date while scrolling, without issuing a jump scroll command. */
    fun onAnchorDateChange(date: LocalDate) {
        calendarState.update { current ->
            if (current.anchorDate == date) current else current.copy(anchorDate = date)
        }
    }

    /** Opens [date] directly in Day view (e.g. when tapping a Month day cell or Week date gutter). */
    fun onOpenDateInDayView(date: LocalDate) {
        onZoomLevelChange(level = CalendarZoomLevel.DAY, focalDate = date, focalFraction = 0f, animate = false)
    }

    /**
     * Scrolls to today in the active zoom level. If already viewing today's week/month in Week or Month
     * view (i.e. [isTodayVisible] is true), zooms into Day view on today.
     */
    fun onJumpToToday(isTodayVisible: Boolean) {
        val today = clock.instant().atZone(timeContext.value.zoneId).toLocalDate()
        calendarState.update { current ->
            val targetLevel = if (current.zoomLevel != CalendarZoomLevel.DAY && isTodayVisible) {
                CalendarZoomLevel.DAY
            } else {
                current.zoomLevel
            }
            nextScrollCommandId += 1
            current.copy(
                zoomLevel = targetLevel,
                anchorDate = today,
                scrollCommand = CalendarScrollCommand(
                    id = nextScrollCommandId,
                    level = targetLevel,
                    targetDate = today,
                    focalFraction = 0f,
                    animate = targetLevel == current.zoomLevel
                )
            )
        }
    }

    /** Call when the date, wall-clock time, time zone, or locale changes so headers and buckets stay correct. */
    fun onTimeChanged(zoneId: ZoneId, locale: Locale = timeContext.value.locale) {
        timeContext.update { TimeContext(zoneId, locale, it.revision + 1) }
    }

    fun deleteEntry(entryId: Long) {
        launchMutation {
            val deleted = entryRepository.deleteEntry(entryId) ?: return@launchMutation
            signalEventCollector.record(
                SignalEventDraft.entryDeleted(
                    primaryItemType = deleted.items.firstOrNull()?.type ?: ItemType.FOOD,
                    slot = deleted.slot,
                    itemCount = deleted.items.size
                )
            )
            showUndo(deleted)
        }
    }

    fun onEntryDeletedExternally(entry: LogEntry) {
        showUndo(entry)
    }

    fun undoDelete() {
        val current = pendingUndo.value ?: return
        pendingUndo.value = null
        launchMutation {
            entryRepository.restoreEntry(current.entry)
            signalEventCollector.record(
                SignalEventDraft.entryDeleteUndone(
                    primaryItemType = current.entry.items.firstOrNull()?.type ?: ItemType.FOOD,
                    slot = current.entry.slot,
                    itemCount = current.entry.items.size
                )
            )
        }
    }

    fun dismissUndo(eventId: Long) {
        val current = pendingUndo.value
        if (current != null && current.eventId == eventId) {
            pendingUndo.value = null
            finalizeDelete(current.entry)
        }
    }

    fun logPlannedEntry(plannedEntryId: Long) {
        val repo = plannedEntryRepository ?: return
        val zone = timeContext.value.zoneId
        launchMutation {
            try {
                val result = repo.logPlannedEntry(plannedEntryId = plannedEntryId, zoneId = zone)
                val loggedEntry = entryRepository.getEntry(result.entryId)
                if (loggedEntry != null) {
                    signalEventCollector.record(
                        SignalEventDraft.entrySaved(
                            primaryItemType = loggedEntry.items.firstOrNull()?.type ?: ItemType.FOOD,
                            entrySource = SignalEntrySource.TEXT_FIRST,
                            slot = loggedEntry.slot,
                            logDelayMs = Duration.between(loggedEntry.consumedAt, loggedEntry.createdAt).toMillis(),
                            itemCount = loggedEntry.items.size,
                            hasLocation = loggedEntry.location != null
                        )
                    )
                }
                nextUndoEventId += 1
                pendingPlanUndo.value = PendingPlanUndo.LoggedPlannedEntry(
                    eventId = nextUndoEventId,
                    plannedEntryId = plannedEntryId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoSuchElementException) {
                // Already deleted concurrently.
            } catch (_: IllegalStateException) {
                // Already logged or skipped concurrently.
            }
        }
    }

    fun skipPlannedEntry(plannedEntryId: Long) {
        val repo = plannedEntryRepository ?: return
        launchMutation {
            if (repo.skipPlannedEntry(plannedEntryId)) {
                nextUndoEventId += 1
                pendingPlanUndo.value = PendingPlanUndo.SkippedPlannedEntry(
                    eventId = nextUndoEventId,
                    plannedEntryId = plannedEntryId
                )
            }
        }
    }

    fun deletePlannedEntry(plannedEntryId: Long) {
        val repo = plannedEntryRepository ?: return
        launchMutation {
            val deleted = repo.deletePlannedEntry(plannedEntryId) ?: return@launchMutation
            onPlannedEntryDeletedExternally(deleted)
        }
    }

    fun onPlanBatchCreated(batchId: String, count: Int) {
        nextUndoEventId += 1
        pendingPlanUndo.value = PendingPlanUndo.BatchCreated(
            eventId = nextUndoEventId,
            batchId = batchId,
            count = count
        )
    }

    fun onPlannedEntryLoggedExternally(plannedEntryId: Long) {
        nextUndoEventId += 1
        pendingPlanUndo.value = PendingPlanUndo.LoggedPlannedEntry(
            eventId = nextUndoEventId,
            plannedEntryId = plannedEntryId
        )
    }

    fun onPlannedEntryDeletedExternally(entry: PlannedEntry) {
        nextUndoEventId += 1
        pendingPlanUndo.value = PendingPlanUndo.DeletedPlannedEntry(
            eventId = nextUndoEventId,
            entry = entry
        )
    }

    fun onWeekPlanReplaced(batchId: String, savedCount: Int, previousPlans: List<PlannedEntry>) {
        nextUndoEventId += 1
        pendingPlanUndo.value = PendingPlanUndo.WeekPlanReplaced(
            eventId = nextUndoEventId,
            batchId = batchId,
            savedCount = savedCount,
            previousPlans = previousPlans
        )
    }

    fun undoPlanAction() {
        val current = pendingPlanUndo.value ?: return
        val repo = plannedEntryRepository ?: return
        pendingPlanUndo.value = null
        launchMutation {
            when (current) {
                is PendingPlanUndo.BatchCreated -> repo.deleteBatch(current.batchId)

                is PendingPlanUndo.LoggedPlannedEntry -> {
                    val deleted = repo.undoLogPlannedEntry(current.plannedEntryId)
                    if (deleted != null) finalizeDelete(deleted)
                }

                is PendingPlanUndo.SkippedPlannedEntry -> repo.unskipPlannedEntry(current.plannedEntryId)

                is PendingPlanUndo.DeletedPlannedEntry -> repo.restorePlannedEntry(current.entry)

                is PendingPlanUndo.WeekPlanReplaced -> repo.undoReplaceWeekPlan(current.batchId, current.previousPlans)
            }
        }
    }

    fun dismissPlanUndo(eventId: Long) {
        val current = pendingPlanUndo.value
        if (current != null && current.eventId == eventId) {
            pendingPlanUndo.value = null
        }
    }

    fun onGoalDeletedExternally(goal: Goal) {
        nextUndoEventId += 1
        pendingGoalUndo.value = PendingGoalUndo(eventId = nextUndoEventId, goal = goal)
    }

    fun undoGoalDelete() {
        val current = pendingGoalUndo.value ?: return
        val repo = goalRepository ?: return
        pendingGoalUndo.value = null
        launchMutation {
            repo.restoreGoal(current.goal)
        }
    }

    fun dismissGoalUndo(eventId: Long) {
        val current = pendingGoalUndo.value
        if (current != null && current.eventId == eventId) {
            pendingGoalUndo.value = null
        }
    }

    fun applyBalanceSpanOverride(
        isPlanned: Boolean,
        item: ParsedItemBalance,
        startIndex: Int,
        endIndex: Int,
        phrase: String,
        categories: List<PlateCategory>,
        rememberForPhrase: Boolean
    ) {
        val repo = mealBalanceOverrideRepository ?: return
        launchMutation {
            if (rememberForPhrase) {
                repo.savePhraseOverride(phrase = phrase, categories = categories)
                // Clear any existing per-item override if user opted into a global phrase rule
                // only if no other custom spans exist; otherwise update the item override too.
            }
            val targetId = item.itemId ?: return@launchMutation
            if (!rememberForPhrase) {
                val safeStart = startIndex.coerceIn(0, item.description.length)
                val safeEnd = endIndex.coerceIn(safeStart, item.description.length)
                val remaining = item.spans.filterNot { it.startIndex < safeEnd && it.endIndex > safeStart }
                val updatedSpans = if (categories.isEmpty() || safeStart >= safeEnd) {
                    remaining
                } else {
                    val actualText = item.description.substring(safeStart, safeEnd)
                    (
                        remaining + ParsedFoodSpan(
                            startIndex = safeStart,
                            endIndex = safeEnd,
                            text = actualText,
                            normalizedPhrase = TextNormalizer.normalize(actualText),
                            categories = categories,
                            source = ParseSource.USER_OVERRIDE
                        )
                        ).sortedBy { it.startIndex }
                }
                if (isPlanned) {
                    repo.savePlannedItemOverride(
                        plannedItemId = targetId,
                        description = item.description,
                        spans = updatedSpans,
                        source = ParseSource.USER_OVERRIDE
                    )
                } else {
                    repo.saveLoggedItemOverride(
                        itemId = targetId,
                        description = item.description,
                        spans = updatedSpans,
                        source = ParseSource.USER_OVERRIDE
                    )
                }
            }
        }
    }

    fun resetBalanceItemOverride(isPlanned: Boolean, itemId: Long) {
        val repo = mealBalanceOverrideRepository ?: return
        launchMutation {
            if (isPlanned) {
                repo.clearPlannedItemOverride(itemId)
            } else {
                repo.clearLoggedItemOverride(itemId)
            }
        }
    }

    fun analyzeSlotBalanceWithGemma(isPlanned: Boolean, items: List<ParsedItemBalance>) {
        val aiParser = mealBalanceAiParser ?: return
        val repo = mealBalanceOverrideRepository ?: return
        if (items.isEmpty()) return

        gemmaBalanceJob?.cancel()
        gemmaBalanceError.value = false
        isAnalyzingBalanceWithGemma.value = true
        var job: Job? = null
        job = viewModelScope.launch {
            try {
                var anySuccess = false
                for (item in items) {
                    val itemId = item.itemId ?: continue
                    when (val result = aiParser.parse(item.description, item.itemType)) {
                        is MealBalanceAiResult.Success -> {
                            anySuccess = true
                            if (isPlanned) {
                                repo.savePlannedItemOverride(
                                    plannedItemId = itemId,
                                    description = item.description,
                                    spans = result.spans,
                                    source = ParseSource.ON_DEVICE_AI
                                )
                            } else {
                                repo.saveLoggedItemOverride(
                                    itemId = itemId,
                                    description = item.description,
                                    spans = result.spans,
                                    source = ParseSource.ON_DEVICE_AI
                                )
                            }
                        }

                        MealBalanceAiResult.Unavailable,
                        MealBalanceAiResult.Failed -> Unit
                    }
                }
                if (!anySuccess) {
                    gemmaBalanceError.value = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                gemmaBalanceError.value = true
            } finally {
                if (gemmaBalanceJob === job) {
                    gemmaBalanceJob = null
                    isAnalyzingBalanceWithGemma.value = false
                }
            }
        }
        gemmaBalanceJob = job
    }

    fun cancelGemmaBalanceAnalysis() {
        gemmaBalanceJob?.cancel()
        gemmaBalanceJob = null
        isAnalyzingBalanceWithGemma.value = false
    }

    fun clearGemmaBalanceError() {
        gemmaBalanceError.value = false
    }

    private fun showUndo(entry: LogEntry) {
        val superseded = pendingUndo.value
        nextUndoEventId += 1
        pendingUndo.value = PendingUndoDelete(eventId = nextUndoEventId, entry = entry)
        if (superseded != null) {
            finalizeDelete(superseded.entry)
        }
    }

    private fun launchMutation(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                actionError.value = true
            }
        }
    }

    private fun finalizeDelete(entry: LogEntry) {
        if (entry.allPhotoFileNames.isEmpty()) return
        viewModelScope.launch {
            try {
                onFinalizeDelete(entry)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort photo cleanup; orphan sweep retries on next launch.
            }
        }
    }

    companion object {
        fun factory(
            entryRepository: EntryRepository,
            plannedEntryRepository: PlannedEntryRepository? = null,
            shoppingListRepository: ShoppingListRepository? = null,
            goalRepository: GoalRepository? = null,
            mealReminderStore: MealReminderStore? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            mealBalanceOverrideRepository: MealBalanceOverrideRepository? = null,
            mealBalanceAiParser: MealBalanceAiParser? = null,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
            signalEventCollector: SignalEventCollector = NoOpSignalEventCollector,
            onFinalizeDelete: suspend (LogEntry) -> Unit = {},
            syncEngine: SyncEngine? = null
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                LogViewModel(
                    entryRepository = entryRepository,
                    plannedEntryRepository = plannedEntryRepository,
                    shoppingListRepository = shoppingListRepository,
                    goalRepository = goalRepository,
                    mealReminderStore = mealReminderStore,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    mealBalanceOverrideRepository = mealBalanceOverrideRepository,
                    mealBalanceAiParser = mealBalanceAiParser,
                    clock = clock,
                    zoneId = zoneId,
                    locale = locale,
                    signalEventCollector = signalEventCollector,
                    onFinalizeDelete = onFinalizeDelete,
                    downloadPendingPhotoNow = syncEngine?.let { engine -> { uuid -> engine.downloadPhotoNow(uuid) } }
                )
            }
        }
    }
}
