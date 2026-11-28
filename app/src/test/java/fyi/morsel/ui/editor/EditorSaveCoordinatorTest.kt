package fyi.morsel.ui.editor

import androidx.lifecycle.SavedStateHandle
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.signals.NoOpSignalEventCollector
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventCollector
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.signals.SignalEventType
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorSaveCoordinatorTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val today = LocalDate.of(2026, 11, 22)

    @Test
    fun saveNewEntryAndDeleteEntry_emitEventsAndRecordSignals() = runTest {
        val (entryRepo, plannedRepo, clock) = createRepos()
        val recordedSignals = mutableListOf<SignalEventDraft>()
        val signalCollector = object : SignalEventCollector {
            override fun record(event: SignalEventDraft) {
                recordedSignals += event
            }
        }
        val events = mutableListOf<EditorEvent>()
        val state = MutableStateFlow(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = EntrySlot.LUNCH,
                consumedAt = now,
                items = listOf(EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "Tacos"))
            )
        )
        val draftController = EditorDraftController(
            entryId = null,
            entryDraftRepository = null,
            savedStateHandle = SavedStateHandle(),
            initialPhotoFileNames = emptyList(),
            scope = backgroundScope
        )
        val photoAnalysis = EditorPhotoAnalysisCoordinator(
            scope = backgroundScope,
            photoAnalyzer = null,
            aiPreferencesStore = null,
            locale = Locale.US,
            savedStateHandle = SavedStateHandle(),
            isEditMode = false,
            currentState = { state.value },
            updateState = { state.update(it) },
            withUnsavedChanges = { it },
            onDraftDirty = {},
            clock = clock,
            signalEventCollector = signalCollector
        )
        val saveCoordinator = EditorSaveCoordinator(
            entryId = null,
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            photoStore = null,
            draftController = draftController,
            photoAnalysisCoordinator = photoAnalysis,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            entrySource = SignalEntrySource.TEXT_FIRST,
            signalEventCollector = signalCollector,
            scope = this,
            currentState = { state.value },
            activePlannedEntryId = { null },
            baselineConsumedAt = { now },
            updateState = { state.update(it) },
            sendEvent = { events += it }
        )

        saveCoordinator.save()
        advanceUntilIdle()

        assertEquals(listOf<EditorEvent>(EditorEvent.Saved), events)
        assertFalse(state.value.isSaving)
        assertTrue(recordedSignals.any { it.eventType == SignalEventType.ENTRY_SAVED })

        // Deleting an existing entry emits Deleted and records ENTRY_DELETED.
        val existingId = entryRepo.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = now,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Soup"))
        )
        val deleteEvents = mutableListOf<EditorEvent>()
        val deleteCoordinator = EditorSaveCoordinator(
            entryId = existingId,
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            photoStore = null,
            draftController = draftController,
            photoAnalysisCoordinator = photoAnalysis,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            entrySource = SignalEntrySource.TEXT_FIRST,
            signalEventCollector = signalCollector,
            scope = this,
            currentState = { state.value },
            activePlannedEntryId = { null },
            baselineConsumedAt = { now },
            updateState = { state.update(it) },
            sendEvent = { deleteEvents += it }
        )

        deleteCoordinator.delete()
        advanceUntilIdle()

        assertTrue(deleteEvents.single() is EditorEvent.Deleted)
        assertTrue(recordedSignals.any { it.eventType == SignalEventType.ENTRY_DELETED })
    }

    @Test
    fun logPlannedEntryNow_logsPlanAndEmitsSavedFromPlan() = runTest {
        val (entryRepo, plannedRepo, clock) = createRepos()
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(today),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Avocado toast"))
        ).plannedEntryIds.single()
        val events = mutableListOf<EditorEvent>()
        val state = MutableStateFlow(
            EditorUiState(
                isEditMode = false,
                isLoading = false,
                slot = EntrySlot.BREAKFAST,
                consumedAt = now,
                items = listOf(EditorItemUiState(localId = 0, itemType = ItemType.FOOD, description = "Avocado toast"))
            )
        )
        val draftController = EditorDraftController(
            entryId = null,
            entryDraftRepository = null,
            savedStateHandle = SavedStateHandle(),
            initialPhotoFileNames = emptyList(),
            scope = backgroundScope
        )
        val photoAnalysis = EditorPhotoAnalysisCoordinator(
            scope = backgroundScope,
            photoAnalyzer = null,
            aiPreferencesStore = null,
            locale = Locale.US,
            savedStateHandle = SavedStateHandle(),
            isEditMode = false,
            currentState = { state.value },
            updateState = { state.update(it) },
            withUnsavedChanges = { it },
            onDraftDirty = {},
            clock = clock
        )
        val coordinator = EditorSaveCoordinator(
            entryId = null,
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            photoStore = null,
            draftController = draftController,
            photoAnalysisCoordinator = photoAnalysis,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            entrySource = SignalEntrySource.TEXT_FIRST,
            signalEventCollector = NoOpSignalEventCollector,
            scope = this,
            currentState = { state.value },
            activePlannedEntryId = { planId },
            baselineConsumedAt = { now },
            updateState = { state.update(it) },
            sendEvent = { events += it }
        )

        coordinator.logPlannedEntryNow()
        advanceUntilIdle()

        assertEquals(listOf<EditorEvent>(EditorEvent.SavedFromPlan(planId)), events)
    }

    private fun createRepos(): Triple<EntryRepository, PlannedEntryRepository, MutableClock> {
        val clock = MutableClock(now, ZoneOffset.UTC)
        lateinit var plannedDaoRef: FakePlannedEntryDao
        val entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        val plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        return Triple(entryRepo, plannedRepo, clock)
    }
}
