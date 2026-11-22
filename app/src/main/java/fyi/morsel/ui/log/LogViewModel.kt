package fyi.morsel.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogItem
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private data class TimeContext(val zoneId: ZoneId, val locale: Locale, val revision: Long)

private data class CalendarViewState(
    val zoomLevel: CalendarZoomLevel = CalendarZoomLevel.DAY,
    val anchorDate: LocalDate,
    val scrollCommand: CalendarScrollCommand? = null
)

data class PendingUndoDelete(val eventId: Long, val item: LogItem)

data class LogUiState(
    val isLoading: Boolean = true,
    val today: LocalDate = LocalDate.EPOCH,
    val zoomLevel: CalendarZoomLevel = CalendarZoomLevel.DAY,
    val anchorDate: LocalDate = LocalDate.EPOCH,
    val daySections: List<CalendarDaySection> = emptyList(),
    val weekSections: List<CalendarWeekSection> = emptyList(),
    val monthSections: List<CalendarMonthSection> = emptyList(),
    val selectedFilter: ItemType? = null,
    val showTypeFilter: Boolean = false,
    val hasAnyItems: Boolean = false,
    val pendingUndo: PendingUndoDelete? = null,
    val scrollCommand: CalendarScrollCommand? = null
)

class LogViewModel(
    private val itemRepository: ItemRepository,
    private val clock: Clock = Clock.systemUTC(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val onFinalizeDelete: suspend (LogItem) -> Unit = {}
) : ViewModel() {
    private var nextUndoEventId = 0L
    private var nextScrollCommandId = 0L
    private val initialToday = clock.instant().atZone(zoneId).toLocalDate()
    private val pendingUndo = MutableStateFlow<PendingUndoDelete?>(null)
    private val selectedFilter = MutableStateFlow<ItemType?>(null)
    private val calendarState = MutableStateFlow(CalendarViewState(anchorDate = initialToday))

    // A new value (even with the same zone) re-evaluates "today", e.g. after midnight.
    private val timeContext = MutableStateFlow(TimeContext(zoneId, locale, revision = 0))

    val uiState: StateFlow<LogUiState> = combine(
        itemRepository.observeItems(),
        selectedFilter,
        calendarState,
        pendingUndo,
        timeContext
    ) { items, filter, calendar, undo, time ->
        val today = clock.instant().atZone(time.zoneId).toLocalDate()
        val firstDayOfWeek = WeekFields.of(time.locale).firstDayOfWeek
        val hasFood = items.any { it.type == ItemType.FOOD }
        val hasDrink = items.any { it.type == ItemType.DRINK }
        val filteredItems = if (filter == null) items else items.filter { it.type == filter }
        val includeEmptyToday = filteredItems.isNotEmpty()
        LogUiState(
            isLoading = false,
            today = today,
            zoomLevel = calendar.zoomLevel,
            anchorDate = calendar.anchorDate,
            daySections = CalendarProjector.buildDaySections(
                items = filteredItems,
                today = today,
                zoneId = time.zoneId,
                includeEmptyTodayAnchor = includeEmptyToday
            ),
            weekSections = CalendarProjector.buildWeekSections(
                items = filteredItems,
                today = today,
                zoneId = time.zoneId,
                firstDayOfWeek = firstDayOfWeek,
                includeEmptyCurrentWeek = includeEmptyToday
            ),
            monthSections = CalendarProjector.buildMonthSections(
                items = filteredItems,
                today = today,
                zoneId = time.zoneId,
                firstDayOfWeek = firstDayOfWeek
            ),
            selectedFilter = filter,
            showTypeFilter = (hasFood && hasDrink) || filter != null,
            hasAnyItems = items.isNotEmpty(),
            pendingUndo = undo,
            scrollCommand = calendar.scrollCommand
        )
    }
        .flowOn(computationDispatcher)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LogUiState(isLoading = true, today = initialToday, anchorDate = initialToday)
        )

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

    fun deleteItem(itemId: Long) {
        viewModelScope.launch {
            val deleted = itemRepository.deleteItem(itemId) ?: return@launch
            showUndo(deleted)
        }
    }

    fun onItemDeletedExternally(item: LogItem) {
        showUndo(item)
    }

    fun undoDelete() {
        val current = pendingUndo.value ?: return
        pendingUndo.value = null
        viewModelScope.launch {
            itemRepository.restoreItem(current.item)
        }
    }

    fun dismissUndo(eventId: Long) {
        val current = pendingUndo.value
        if (current != null && current.eventId == eventId) {
            pendingUndo.value = null
            finalizeDelete(current.item)
        }
    }

    private fun showUndo(item: LogItem) {
        val superseded = pendingUndo.value
        nextUndoEventId += 1
        pendingUndo.value = PendingUndoDelete(eventId = nextUndoEventId, item = item)
        if (superseded != null) {
            finalizeDelete(superseded.item)
        }
    }

    private fun finalizeDelete(item: LogItem) {
        if (item.photos.isEmpty()) return
        viewModelScope.launch {
            onFinalizeDelete(item)
        }
    }

    companion object {
        fun factory(
            itemRepository: ItemRepository,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.getDefault(),
            onFinalizeDelete: suspend (LogItem) -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LogViewModel(
                itemRepository = itemRepository,
                clock = clock,
                zoneId = zoneId,
                locale = locale,
                onFinalizeDelete = onFinalizeDelete
            ) as T
        }
    }
}
