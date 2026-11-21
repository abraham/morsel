package fyi.morsel.ui.log

import fyi.morsel.data.FakeMealDao
import fyi.morsel.data.MealRepository
import fyi.morsel.data.MutableClock
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.ui.MainDispatcherRule
import fyi.morsel.ui.common.DayHeaderLabel
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LogViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val chicagoZone = ZoneId.of("America/Chicago")
    private lateinit var clock: MutableClock
    private lateinit var repository: MealRepository
    private lateinit var viewModel: LogViewModel

    @Before
    fun setUp() {
        // 2026-11-21 14:00 Chicago (CST, UTC-6) == 2026-11-21T20:00:00Z
        clock = MutableClock(Instant.parse("2026-11-21T20:00:00Z"))
        repository = MealRepository(FakeMealDao(), RecordingTransactionRunner(), clock)
        viewModel = LogViewModel(
            mealRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US
        )
    }

    @Test
    fun uiState_groupsMealsByLocalDayWithExpectedHeaders() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        // 2026-11-21 10:00 local (Today)
        repository.createMeal("Oatmeal", eatenAt = Instant.parse("2026-11-21T16:00:00Z"))
        // 2026-11-20 22:30 local == 2026-11-21T04:30:00Z (Yesterday in Chicago even though UTC is Nov 21!)
        repository.createMeal("Late snack", eatenAt = Instant.parse("2026-11-21T04:30:00Z"))
        // 2026-11-17 12:00 local (Same year)
        repository.createMeal("Ramen", eatenAt = Instant.parse("2026-11-17T18:00:00Z"))
        // 2025-12-31 12:00 local (Previous year)
        repository.createMeal("New Year Eve soup", eatenAt = Instant.parse("2025-12-31T18:00:00Z"))

        val state = viewModel.uiState.value
        assertEquals(4, state.sections.size)
        assertEquals(DayHeaderLabel.Today, state.sections[0].header)
        assertEquals(listOf("Oatmeal"), state.sections[0].meals.map { it.description })

        assertEquals(DayHeaderLabel.Yesterday, state.sections[1].header)
        assertEquals(listOf("Late snack"), state.sections[1].meals.map { it.description })

        assertEquals(DayHeaderLabel.Formatted("Tue, Nov 17"), state.sections[2].header)
        assertEquals(DayHeaderLabel.Formatted("Wed, Dec 31, 2025"), state.sections[3].header)

        collector.cancel()
    }

    @Test
    fun deleteAndUndo_removesAndRestoresMeal() = runTest {
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect {}
        }

        val mealId = repository.createMeal("Sourdough toast")
        assertEquals(1, viewModel.uiState.value.sections.size)

        viewModel.deleteMeal(mealId)
        assertTrue(viewModel.uiState.value.sections.isEmpty())
        assertNotNull(viewModel.uiState.value.pendingUndo)

        viewModel.undoDelete()
        assertEquals(1, viewModel.uiState.value.sections.size)
        assertEquals("Sourdough toast", viewModel.uiState.value.sections.first().meals.first().description)
        assertNull(viewModel.uiState.value.pendingUndo)

        collector.cancel()
    }

    @Test
    fun dismissUndo_ignoresStaleEventIdAndFinalizesDeletedPhotosOnlyAfterWindow() = runTest {
        val finalizedMeals = ArrayList<Long>()
        val vm = LogViewModel(
            mealRepository = repository,
            clock = clock,
            zoneId = chicagoZone,
            locale = Locale.US,
            onFinalizeDelete = { meal -> finalizedMeals.add(meal.id) }
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect {}
        }

        val firstId = repository.createMeal("First", photoFileNames = listOf("a.enc"))
        val secondId = repository.createMeal("Second", photoFileNames = listOf("b.enc"))

        vm.deleteMeal(firstId)
        val firstEventId = vm.uiState.value.pendingUndo!!.eventId
        assertTrue(finalizedMeals.isEmpty())

        // Superseding the first undo finalizes the first meal's photo deletion.
        vm.deleteMeal(secondId)
        val secondEventId = vm.uiState.value.pendingUndo!!.eventId
        assertEquals(listOf(firstId), finalizedMeals)

        // Dismissing the stale event ID does not clear or finalize the second meal.
        vm.dismissUndo(firstEventId)
        assertEquals(secondEventId, vm.uiState.value.pendingUndo?.eventId)
        assertEquals(listOf(firstId), finalizedMeals)

        // Dismissing the active event finalizes the second meal.
        vm.dismissUndo(secondEventId)
        assertNull(vm.uiState.value.pendingUndo)
        assertEquals(listOf(firstId, secondId), finalizedMeals)

        collector.cancel()
    }
}
