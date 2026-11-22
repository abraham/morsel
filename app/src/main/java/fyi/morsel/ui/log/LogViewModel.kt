package fyi.morsel.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.LogItem
import fyi.morsel.ui.common.DateTimeFormatting
import fyi.morsel.ui.common.DayHeaderLabel
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ItemDaySection(val date: LocalDate, val header: DayHeaderLabel, val items: List<LogItem>)

private data class TimeContext(val zoneId: ZoneId, val revision: Long)

data class PendingUndoDelete(val eventId: Long, val item: LogItem)

data class LogUiState(
    val isLoading: Boolean = true,
    val sections: List<ItemDaySection> = emptyList(),
    val pendingUndo: PendingUndoDelete? = null
)

class LogViewModel(
    private val itemRepository: ItemRepository,
    private val clock: Clock = Clock.systemUTC(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    private val onFinalizeDelete: suspend (LogItem) -> Unit = {}
) : ViewModel() {
    private var nextUndoEventId = 0L
    private val pendingUndo = MutableStateFlow<PendingUndoDelete?>(null)

    // A new value (even with the same zone) re-evaluates "today", e.g. after midnight.
    private val timeContext = MutableStateFlow(TimeContext(zoneId, revision = 0))

    val uiState: StateFlow<LogUiState> = combine(
        itemRepository.observeItems(),
        pendingUndo,
        timeContext
    ) { items, undo, time ->
        val today = clock.instant().atZone(time.zoneId).toLocalDate()
        LogUiState(
            isLoading = false,
            sections = groupItemsByDay(items, today, time.zoneId),
            pendingUndo = undo
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LogUiState(isLoading = true)
    )

    /** Call when the date, wall-clock time, or time zone changes so day headers stay correct. */
    fun onTimeChanged(zoneId: ZoneId) {
        timeContext.update { TimeContext(zoneId, it.revision + 1) }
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

    private fun groupItemsByDay(items: List<LogItem>, today: LocalDate, zoneId: ZoneId): List<ItemDaySection> {
        if (items.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<LocalDate, MutableList<LogItem>>()
        for (item in items) {
            val localDate = item.consumedAt.atZone(zoneId).toLocalDate()
            grouped.getOrPut(localDate) { ArrayList() }.add(item)
        }

        return grouped.entries.map { (date, dayItems) ->
            ItemDaySection(
                date = date,
                header = DateTimeFormatting.dayHeader(date = date, today = today),
                items = dayItems
            )
        }
    }

    companion object {
        fun factory(
            itemRepository: ItemRepository,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            onFinalizeDelete: suspend (LogItem) -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LogViewModel(
                itemRepository = itemRepository,
                clock = clock,
                zoneId = zoneId,
                onFinalizeDelete = onFinalizeDelete
            ) as T
        }
    }
}
