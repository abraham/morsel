package fyi.morsel.ui.plan

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.notifications.InMemoryMealReminderStore
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.MainDispatcherRule
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlanMealViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var clock: MutableClock
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedDao: FakePlannedEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedRepository: PlannedEntryRepository
    private lateinit var reminderStore: InMemoryMealReminderStore

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-22T08:15:00Z"), ZoneOffset.UTC)
        lateinit var plannedDaoRef: FakePlannedEntryDao
        entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        txRunner = RecordingTransactionRunner()
        entryRepository = EntryRepository(entryDao, txRunner, clock)
        plannedRepository = PlannedEntryRepository(plannedDao, entryRepository, txRunner, clock)
        reminderStore = InMemoryMealReminderStore()
    }

    @Test
    fun createMultiItemMultiDayBatch_persistsSharedBatchIdAndEmitsBatchCreated() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.canSave)

        vm.onItemDescriptionChange(0, "Granola, frozen blueberries, and greek yogurt")
        vm.onAddItem(ItemType.DRINK)
        vm.onItemDescriptionChange(1, "Black coffee")
        vm.onSlotChange(EntrySlot.BREAKFAST)
        vm.onSelectNextDaysPreset(7)

        val state = vm.uiState.value
        assertTrue(state.canSave)
        assertEquals(7, state.saveCount)
        assertEquals(LocalDate.of(2026, 11, 22), state.startDate)

        vm.save()
        advanceUntilIdle()

        val event = vm.events.first() as PlanMealEvent.BatchCreated
        assertEquals(7, event.count)

        val batch = plannedRepository.getPlannedEntriesByBatch(event.batchId)
        assertEquals(7, batch.size)
        assertEquals(
            listOf("Granola, frozen blueberries, and greek yogurt", "Black coffee"),
            batch.first().items.map { it.description }
        )
        assertEquals(listOf(ItemType.FOOD, ItemType.DRINK), batch.first().items.map { it.type })
    }

    @Test
    fun validation_rejectsBlankItemsOverLimitDescriptionsAndEmptyWeekdays() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onItemDescriptionChange(0, "   ")
        assertFalse(vm.uiState.value.canSave)

        vm.onItemDescriptionChange(0, "x".repeat(PlannedEntryRepository.MAX_DESCRIPTION_LENGTH + 1))
        assertTrue(vm.uiState.value.items.single().isOverLimit)
        assertFalse(vm.uiState.value.canSave)

        vm.onItemDescriptionChange(0, "Oatmeal")
        assertTrue(vm.uiState.value.canSave)

        // Clearing all weekdays leaves zero resolved dates and disables Save.
        vm.onScheduleModeChange(PlanScheduleMode.WEEKDAYS)
        PlanMealUiState.DEFAULT_WEEKDAYS.forEach(vm::onToggleWeekday)
        assertTrue(vm.uiState.value.resolvedDates.isEmpty())
        assertFalse(vm.uiState.value.canSave)

        vm.onToggleWeekday(DayOfWeek.MONDAY)
        assertTrue(vm.uiState.value.resolvedDates.isNotEmpty())
        assertTrue(vm.uiState.value.canSave)
    }

    @Test
    fun quickInput_populatesFormWithoutAutoSaving() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onQuickInputChange("chicken salad for lunch Mon-Fri at 12:15pm")
        assertTrue(vm.applyQuickInput())

        val state = vm.uiState.value
        assertTrue(state.quickInputApplied)
        assertEquals("Chicken salad", state.items.single().description)
        assertEquals(EntrySlot.LUNCH, state.slot)
        assertEquals(LocalTime.of(12, 15), state.customTime)
        assertEquals(PlanScheduleMode.WEEKDAYS, state.scheduleMode)
        assertEquals(PlanMealUiState.DEFAULT_WEEKDAYS, state.selectedWeekdays)
        assertTrue(plannedRepository.observeAllPlannedEntries().first().isEmpty())
    }

    @Test
    fun reuseRecent_populatesActiveItemAndInfersSlotUnlessManuallyOverridden() = runTest {
        entryRepository.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = Instant.parse("2026-11-21T12:15:00Z"),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Ramen"))
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(1, vm.uiState.value.recentSuggestions.size)
        vm.onSelectRecentSuggestion(vm.uiState.value.recentSuggestions.single())
        assertEquals("Ramen", vm.uiState.value.items.single().description)
        assertEquals(EntrySlot.LUNCH, vm.uiState.value.slot)

        // After manual slot selection, choosing another recent suggestion keeps the chosen slot.
        vm.onSlotChange(EntrySlot.DINNER)
        vm.onSelectRecentSuggestion(RecentMealSuggestion("Iced matcha", ItemType.DRINK, EntrySlot.MORNING_SNACK))
        assertEquals("Iced matcha", vm.uiState.value.items.single().description)
        assertEquals(ItemType.DRINK, vm.uiState.value.items.single().itemType)
        assertEquals(EntrySlot.DINNER, vm.uiState.value.slot)
    }

    @Test
    fun usesConfiguredReminderTimeAsDefaultSlotTime() = runTest {
        reminderStore.setTime(MealReminderSlot.BREAKFAST, LocalTime.of(7, 15))
        reminderStore.setTime(MealReminderSlot.DINNER, LocalTime.of(19, 30))

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(LocalTime.of(7, 15), vm.uiState.value.defaultSlotTime)
        assertEquals(LocalTime.of(7, 15), vm.uiState.value.effectiveTime)
        assertNull(vm.uiState.value.customTime)

        vm.onSlotChange(EntrySlot.DINNER)
        assertEquals(LocalTime.of(19, 30), vm.uiState.value.defaultSlotTime)
        assertEquals(LocalTime.of(19, 30), vm.uiState.value.effectiveTime)
    }

    @Test
    fun editMode_loadsUpdatesAndDeletesSinglePlannedEntry() = runTest {
        val created = plannedRepository.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 23)),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(8, 30),
            items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
        )
        val targetId = created.plannedEntryIds[0]

        val vm = createViewModel(plannedEntryId = targetId)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isEditMode)
        assertFalse(vm.uiState.value.isLoading)
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertEquals("Oatmeal", vm.uiState.value.items.single().description)
        assertEquals(LocalTime.of(8, 30), vm.uiState.value.customTime)

        vm.onItemDescriptionChange(0, "Blueberry oatmeal")
        vm.onSlotChange(EntrySlot.LUNCH)
        assertTrue(vm.uiState.value.hasUnsavedChanges)

        vm.save()
        advanceUntilIdle()
        assertEquals(PlanMealEvent.Updated, vm.events.first())

        val updated = plannedRepository.getPlannedEntry(targetId)!!
        assertEquals("Blueberry oatmeal", updated.items.single().description)
        assertEquals(EntrySlot.LUNCH, updated.slot)
        // Sibling in batch remains untouched.
        assertEquals(
            "Oatmeal",
            plannedRepository.getPlannedEntry(created.plannedEntryIds[1])!!.items.single().description
        )

        val deleteVm = createViewModel(plannedEntryId = targetId)
        advanceUntilIdle()
        deleteVm.delete()
        advanceUntilIdle()
        val deleteEvent = deleteVm.events.first() as PlanMealEvent.Deleted
        assertEquals(targetId, deleteEvent.entry.id)
        assertNull(plannedRepository.getPlannedEntry(targetId))
    }

    private fun createViewModel(
        plannedEntryId: Long? = null,
        initialDate: LocalDate? = null,
        initialSlot: EntrySlot? = null
    ) = PlanMealViewModel(
        plannedEntryId = plannedEntryId,
        initialDate = initialDate,
        initialSlot = initialSlot,
        plannedEntryRepository = plannedRepository,
        mealReminderStore = reminderStore,
        clock = clock,
        zoneId = ZoneOffset.UTC,
        ioDispatcher = mainDispatcherRule.dispatcher
    )
}
