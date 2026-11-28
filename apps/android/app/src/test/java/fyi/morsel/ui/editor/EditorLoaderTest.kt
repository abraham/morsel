package fyi.morsel.ui.editor

import fyi.morsel.data.EntryDraft
import fyi.morsel.data.EntryDraftItem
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
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLoaderTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")
    private val today = LocalDate.of(2026, 11, 22)

    @Test
    fun loadEntry_returnsNotFoundWhenMissingAndHydratesStartWithNewItemAndCameraAdditions() = runTest {
        val (entryRepo, plannedRepo, clock) = createRepos()
        val entryId = entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = now,
            items = listOf(NewItemInput(ItemType.FOOD, description = "Oatmeal", photoFileNames = listOf("p1.enc")))
        )
        var nextId = 0
        val loader = EditorLoader(
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            initialItemType = ItemType.DRINK,
            initialSlot = null,
            startWithNewItem = true,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            loadRestoredDraft = { null },
            initialUncommittedPhotos = { emptyList() },
            nextLocalId = { nextId++ },
            canAnalyzePhotos = { it.isNotEmpty() }
        )

        assertEquals(EditorLoadResult.EntryNotFound, loader.loadEntry(999L, emptyList()))

        val loaded = loader.loadEntry(entryId, listOf(1 to listOf("cam.enc"))) as EditorLoadResult.Loaded
        assertTrue(loaded.uiState.isEditMode)
        assertFalse(loaded.uiState.isLoading)
        assertEquals(2, loaded.uiState.items.size)
        assertEquals("Oatmeal", loaded.uiState.items[0].description)
        assertEquals(ItemType.DRINK, loaded.uiState.items[1].itemType)
        assertEquals(listOf("cam.enc"), loaded.uiState.items[1].photoFileNames)
        assertTrue(loaded.uiState.items[1].canAnalyzePhotos)
        assertTrue(loaded.shouldPersistDraft)
        assertFalse(loaded.shouldAutoAnalyze)
    }

    @Test
    fun loadPlannedEntry_usesPlannedDateTimeForNonTodayAndFallsBackWhenMissing() = runTest {
        val (entryRepo, plannedRepo, clock) = createRepos()
        val tomorrow = today.plusDays(1)
        val planId = plannedRepo.createPlannedEntries(
            dates = listOf(tomorrow),
            slot = EntrySlot.DINNER,
            plannedTime = LocalTime.of(19, 15),
            items = listOf(PlannedItemInput(ItemType.FOOD, "Salmon bowl"))
        ).plannedEntryIds.single()

        var nextId = 0
        val loader = EditorLoader(
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            initialItemType = ItemType.FOOD,
            initialSlot = null,
            startWithNewItem = false,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            loadRestoredDraft = { null },
            initialUncommittedPhotos = { listOf("captured.enc") },
            nextLocalId = { nextId++ },
            canAnalyzePhotos = { it.isNotEmpty() }
        )
        val fallbackBaseline = EditorBaseline(null, now, null, emptyList())

        val loaded = loader.loadPlannedEntry(planId, fallbackBaseline, emptyList())
        assertEquals(planId, loaded.activePlannedEntryId)
        assertEquals(tomorrow.atTime(19, 15).toInstant(ZoneOffset.UTC), loaded.uiState.consumedAt)
        assertEquals(EntrySlot.DINNER, loaded.uiState.slot)
        assertEquals(listOf("captured.enc"), loaded.uiState.items.single().photoFileNames)
        assertEquals(planId, loaded.uiState.plannedBanner?.plannedEntryId)
        assertTrue(loaded.shouldPersistDraft)
        assertTrue(loaded.shouldAutoAnalyze)

        // Missing planned entry falls back cleanly to new-entry draft restoration.
        val fallback = loader.loadPlannedEntry(999L, fallbackBaseline, emptyList())
        assertNull(fallback.activePlannedEntryId)
        assertNull(fallback.uiState.plannedBanner)
        assertEquals(listOf("captured.enc"), fallback.uiState.items.single().photoFileNames)
    }

    @Test
    fun restoreNewEntryDraft_hydratesDraftItemsAndInitialConsumedAt() = runTest {
        val (entryRepo, plannedRepo, clock) = createRepos()
        val earlier = now.minusSeconds(600)
        val draft = EntryDraft(
            id = "draft-1",
            entryId = null,
            slot = EntrySlot.LUNCH,
            consumedAt = now,
            initialConsumedAt = earlier,
            location = null,
            items = listOf(
                EntryDraftItem(
                    itemId = null,
                    type = ItemType.FOOD,
                    preparation = null,
                    description = "Restored wrap",
                    photoFileNames = listOf("d1.enc")
                )
            )
        )
        var nextId = 0
        val loader = EditorLoader(
            entryRepository = entryRepo,
            plannedEntryRepository = plannedRepo,
            initialItemType = ItemType.FOOD,
            initialSlot = null,
            startWithNewItem = false,
            clock = clock,
            zoneId = ZoneOffset.UTC,
            loadRestoredDraft = { draft },
            initialUncommittedPhotos = { emptyList() },
            nextLocalId = { nextId++ },
            canAnalyzePhotos = { it.isNotEmpty() }
        )

        val restored = loader.restoreNewEntryDraft(EditorBaseline(null, now, null, emptyList()), emptyList())
        assertEquals(earlier, restored.baseline.consumedAt)
        assertEquals(EntrySlot.LUNCH, restored.uiState.slot)
        assertEquals("Restored wrap", restored.uiState.items.single().description)
        assertTrue(restored.uiState.hasUnsavedChanges)
        assertTrue(restored.shouldPersistDraft)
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
