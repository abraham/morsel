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
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MealDaySection(val date: LocalDate, val header: DayHeaderLabel, val meals: List<Meal>)

data class PendingUndoDelete(val eventId: Long, val meal: Meal)

data class LogUiState(
    val isLoading: Boolean = true,
    val sections: List<MealDaySection> = emptyList(),
    val pendingUndo: PendingUndoDelete? = null
)

class LogViewModel(
    private val mealRepository: MealRepository,
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val locale: Locale = Locale.getDefault(),
    private val onFinalizeDelete: suspend (Meal) -> Unit = {}
) : ViewModel() {
    private var nextUndoEventId = 0L
    private val pendingUndo = MutableStateFlow<PendingUndoDelete?>(null)

    val uiState: StateFlow<LogUiState> = combine(
        mealRepository.observeMeals(),
        pendingUndo
    ) { meals, undo ->
        val today = clock.instant().atZone(zoneId).toLocalDate()
        LogUiState(
            isLoading = false,
            sections = groupMealsByDay(meals, today),
            pendingUndo = undo
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LogUiState(isLoading = true)
    )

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

    private fun groupMealsByDay(meals: List<Meal>, today: LocalDate): List<MealDaySection> {
        if (meals.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<LocalDate, MutableList<Meal>>()
        for (meal in meals) {
            val localDate = meal.eatenAt.atZone(zoneId).toLocalDate()
            grouped.getOrPut(localDate) { ArrayList() }.add(meal)
        }

        return grouped.entries.map { (date, dayMeals) ->
            MealDaySection(
                date = date,
                header = DateTimeFormatting.dayHeader(date = date, today = today, locale = locale),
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
