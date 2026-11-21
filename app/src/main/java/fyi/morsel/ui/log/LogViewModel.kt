package fyi.morsel.ui.log

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import fyi.morsel.data.Meal
import fyi.morsel.data.MealRepository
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

data class MealDaySection(val date: LocalDate, val header: DayHeaderLabel, val meals: List<Meal>)

private data class TimeContext(val zoneId: ZoneId, val revision: Long)

data class PendingUndoDelete(val eventId: Long, val meal: Meal)

data class LogUiState(
    val isLoading: Boolean = true,
    val sections: List<MealDaySection> = emptyList(),
    val pendingUndo: PendingUndoDelete? = null
)

class LogViewModel(
    private val mealRepository: MealRepository,
    private val clock: Clock = Clock.systemUTC(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    private val onFinalizeDelete: suspend (Meal) -> Unit = {}
) : ViewModel() {
    private var nextUndoEventId = 0L
    private val pendingUndo = MutableStateFlow<PendingUndoDelete?>(null)

    // A new value (even with the same zone) re-evaluates "today", e.g. after midnight.
    private val timeContext = MutableStateFlow(TimeContext(zoneId, revision = 0))

    val uiState: StateFlow<LogUiState> = combine(
        mealRepository.observeMeals(),
        pendingUndo,
        timeContext
    ) { meals, undo, time ->
        val today = clock.instant().atZone(time.zoneId).toLocalDate()
        LogUiState(
            isLoading = false,
            sections = groupMealsByDay(meals, today, time.zoneId),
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

    fun deleteMeal(mealId: Long) {
        viewModelScope.launch {
            val deleted = mealRepository.deleteMeal(mealId) ?: return@launch
            showUndo(deleted)
        }
    }

    fun onMealDeletedExternally(meal: Meal) {
        showUndo(meal)
    }

    fun undoDelete() {
        val current = pendingUndo.value ?: return
        pendingUndo.value = null
        viewModelScope.launch {
            mealRepository.restoreMeal(current.meal)
        }
    }

    fun dismissUndo(eventId: Long) {
        val current = pendingUndo.value
        if (current != null && current.eventId == eventId) {
            pendingUndo.value = null
            finalizeDelete(current.meal)
        }
    }

    private fun showUndo(meal: Meal) {
        val superseded = pendingUndo.value
        nextUndoEventId += 1
        pendingUndo.value = PendingUndoDelete(eventId = nextUndoEventId, meal = meal)
        if (superseded != null) {
            finalizeDelete(superseded.meal)
        }
    }

    private fun finalizeDelete(meal: Meal) {
        if (meal.photos.isEmpty()) return
        viewModelScope.launch {
            onFinalizeDelete(meal)
        }
    }

    private fun groupMealsByDay(meals: List<Meal>, today: LocalDate, zoneId: ZoneId): List<MealDaySection> {
        if (meals.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<LocalDate, MutableList<Meal>>()
        for (meal in meals) {
            val localDate = meal.eatenAt.atZone(zoneId).toLocalDate()
            grouped.getOrPut(localDate) { ArrayList() }.add(meal)
        }

        return grouped.entries.map { (date, dayMeals) ->
            MealDaySection(
                date = date,
                header = DateTimeFormatting.dayHeader(date = date, today = today),
                meals = dayMeals
            )
        }
    }

    companion object {
        fun factory(
            mealRepository: MealRepository,
            clock: Clock = Clock.systemUTC(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            onFinalizeDelete: suspend (Meal) -> Unit = {}
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LogViewModel(
                mealRepository = mealRepository,
                clock = clock,
                zoneId = zoneId,
                onFinalizeDelete = onFinalizeDelete
            ) as T
        }
    }
}
