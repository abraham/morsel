package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.ui.MainDispatcherRule
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelPlanningTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var clock: MutableClock
    private lateinit var entryDao: FakeEntryDao
    private lateinit var plannedDao: FakePlannedEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var entryRepository: EntryRepository
    private lateinit var plannedRepository: PlannedEntryRepository

    private val today = LocalDate.of(2026, 11, 22)

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-22T08:15:00Z"), ZoneOffset.UTC)
        lateinit var plannedDaoRef: FakePlannedEntryDao
        entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        txRunner = RecordingTransactionRunner()
        entryRepository = EntryRepository(entryDao, txRunner, clock)
        plannedRepository = PlannedEntryRepository(plannedDao, entryRepository, txRunner, clock)
    }

    @Test
    fun prefilledFromPlan_savesUnchangedWithLoggedAsPlannedTrueAndNoSavedStatePlaintext() = runTest {
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Granola, frozen blueberries, and greek yogurt"),
                PlannedItemInput(ItemType.DRINK, "Black coffee")
            )
        ).plannedEntryIds.single()

        val savedState = SavedStateHandle()
        val vm = EditorViewModel(
            entryId = null,
            initialItemType = ItemType.FOOD,
            initialSlot = EntrySlot.BREAKFAST,
            entryRepository = entryRepository,
            initialPhotoFileNames = listOf("breakfast.enc"),
            clock = clock,
            savedStateHandle = savedState,
            plannedEntryId = planId,
            plannedEntryRepository = plannedRepository,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertFalse(state.isEditMode)
        assertEquals(EntrySlot.BREAKFAST, state.slot)
        assertEquals(clock.instant(), state.consumedAt)
        assertEquals(2, state.items.size)
        assertEquals("Granola, frozen blueberries, and greek yogurt", state.items[0].description)
        assertEquals(listOf("breakfast.enc"), state.items[0].photoFileNames)
        assertEquals("Black coffee", state.items[1].description)
        assertEquals(ItemType.DRINK, state.items[1].itemType)
        assertNotNull(state.plannedBanner)
        assertTrue(state.hasUnsavedChanges) // Photo attached from capture counts as unsaved change.

        // SavedStateHandle must never contain plaintext descriptions.
        val allSavedValues = savedState.keys().map { savedState.get<Any>(it).toString() }.joinToString(" ")
        assertFalse(allSavedValues.contains("Granola", ignoreCase = true))
        assertFalse(allSavedValues.contains("coffee", ignoreCase = true))

        vm.save()
        advanceUntilIdle()

        assertEquals(EditorEvent.SavedFromPlan(planId), vm.events.first())

        val updatedPlan = plannedRepository.getPlannedEntry(planId)!!
        assertEquals(PlannedEntryStatus.LOGGED, updatedPlan.status)
        assertEquals(true, updatedPlan.loggedAsPlanned)
        assertNotNull(updatedPlan.loggedEntryId)

        val savedEntry = entryRepository.getEntry(updatedPlan.loggedEntryId!!)!!
        assertEquals(EntrySlot.BREAKFAST, savedEntry.slot)
        assertEquals(listOf("breakfast.enc"), savedEntry.allPhotoFileNames)
    }

    @Test
    fun prefilledFromPlan_editingDescriptionMarksLoggedAsPlannedFalse() = runTest {
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Chicken salad"))
        ).plannedEntryIds.single()

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = entryRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            plannedEntryRepository = plannedRepository,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()

        assertFalse(vm.uiState.value.hasUnsavedChanges)
        vm.onDescriptionChange("Roasted chicken grain bowl", itemIndex = 0)
        vm.onPreparationChange(Preparation.HOMEMADE, itemIndex = 0)
        assertTrue(vm.uiState.value.hasUnsavedChanges)

        vm.save()
        advanceUntilIdle()

        assertEquals(EditorEvent.SavedFromPlan(planId), vm.events.first())
        val updatedPlan = plannedRepository.getPlannedEntry(planId)!!
        assertEquals(PlannedEntryStatus.LOGGED, updatedPlan.status)
        assertEquals(false, updatedPlan.loggedAsPlanned)
        val loggedEntry = entryRepository.getEntry(updatedPlan.loggedEntryId!!)!!
        assertEquals("Roasted chicken grain bowl", loggedEntry.items.single().description)
        assertEquals(Preparation.HOMEMADE, loggedEntry.items.single().preparation)
    }

    @Test
    fun prefilledFromPlan_discardLeavesPlanPlannedAndYesterdayUsesPlannedTime() = runTest {
        val yesterday = today.minusDays(1)
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(yesterday),
            slot = EntrySlot.DINNER,
            plannedTime = LocalTime.of(19, 0),
            items = listOf(PlannedItemInput(ItemType.FOOD, "Pasta"))
        ).plannedEntryIds.single()

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = entryRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            plannedEntryRepository = plannedRepository,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()

        assertEquals(yesterday.atTime(19, 0).atZone(ZoneOffset.UTC).toInstant(), vm.uiState.value.consumedAt)

        vm.onDescriptionChange("Spaghetti")
        vm.discardDraft()
        advanceUntilIdle()

        val stillPlanned = plannedRepository.getPlannedEntry(planId)!!
        assertEquals(PlannedEntryStatus.PLANNED, stillPlanned.status)
        assertNull(stillPlanned.loggedEntryId)
        assertTrue(entryRepository.observeEntries().first().isEmpty())
    }

    @Test
    fun logPlannedEntryNow_logsAsPlannedAndEmitsSavedFromPlan() = runTest {
        val planId = plannedRepository.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
        ).plannedEntryIds.single()

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = entryRepository,
            clock = clock,
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            plannedEntryRepository = plannedRepository,
            zoneId = ZoneOffset.UTC
        )
        advanceUntilIdle()

        vm.logPlannedEntryNow()
        advanceUntilIdle()

        assertEquals(EditorEvent.SavedFromPlan(planId), vm.events.first())
        val updated = plannedRepository.getPlannedEntry(planId)!!
        assertEquals(PlannedEntryStatus.LOGGED, updated.status)
        assertEquals(true, updated.loggedAsPlanned)
    }

    @Test
    fun prefilledFromPlan_saveUsesLocalZoneIdForReminderDismissal() = runTest {
        val chicago = ZoneId.of("America/Chicago")
        // 19:00 local on Nov 22 is already 01:00 UTC on Nov 23.
        val utcClock = MutableClock(Instant.parse("2026-11-23T01:00:00Z"), ZoneOffset.UTC)
        val dismissedSlots = mutableListOf<EntrySlot>()
        val repoWithCallback = PlannedEntryRepository(
            plannedEntryDao = plannedDao,
            entryRepository = entryRepository,
            transactionRunner = txRunner,
            clock = utcClock,
            onPlannedSlotLogged = { dismissedSlots += it }
        )
        val planId = repoWithCallback.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Tacos"))
        ).plannedEntryIds.single()

        val vm = EditorViewModel(
            entryId = null,
            entryRepository = entryRepository,
            clock = utcClock,
            savedStateHandle = SavedStateHandle(),
            plannedEntryId = planId,
            plannedEntryRepository = repoWithCallback,
            zoneId = chicago
        )
        advanceUntilIdle()

        vm.save()
        advanceUntilIdle()

        assertEquals(listOf(EntrySlot.DINNER), dismissedSlots)
    }
}
