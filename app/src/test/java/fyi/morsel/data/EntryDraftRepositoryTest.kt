package fyi.morsel.data

import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EntryDraftRepositoryTest {
    private lateinit var draftDao: FakeEntryDraftDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var clock: MutableClock
    private lateinit var repository: EntryDraftRepository

    @Before
    fun setUp() {
        draftDao = FakeEntryDraftDao()
        txRunner = RecordingTransactionRunner()
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        repository = EntryDraftRepository(draftDao, txRunner, clock)
    }

    @Test
    fun draft_persistsSlotLocationMultiItemsAndSweepDeletesOnlyExpiredDrafts() = runTest {
        val location =
            EntryLocation(label = "Park", latitude = 40.78, longitude = -73.96, source = LocationSource.OSM_MAP_PIN)
        val draft = EntryDraft(
            id = "old",
            entryId = null,
            slot = EntrySlot.LUNCH,
            consumedAt = clock.instant(),
            initialConsumedAt = clock.instant(),
            location = location,
            items = listOf(
                EntryDraftItem(type = ItemType.FOOD, preparation = Preparation.HOMEMADE, description = "Sandwich"),
                EntryDraftItem(type = ItemType.DRINK, description = "Tea", photoFileNames = listOf("tea.enc"))
            )
        )
        repository.saveDraft(draft)
        clock.advance(EntryDraftRepository.ABANDONED_DRAFT_MIN_AGE)
        repository.saveDraft(draft.copy(id = "recent"))

        assertEquals(1, repository.sweepAbandonedDrafts())

        assertNull(repository.getDraft("old"))
        val kept = repository.getDraft("recent")!!
        assertEquals(EntrySlot.LUNCH, kept.slot)
        assertEquals(location, kept.location)
        assertEquals(2, kept.items.size)
        assertEquals(Preparation.HOMEMADE, kept.items[0].preparation)
        assertEquals(listOf("tea.enc"), kept.items[1].photoFileNames)
    }

    @Test
    fun discardDraft_deletesDraftAndItems() = runTest {
        val scopedRepo = EntryDraftRepository(draftDao, txRunner, clock, externalScope = this)
        val draft = EntryDraft(
            id = "d1",
            entryId = null,
            consumedAt = clock.instant(),
            initialConsumedAt = clock.instant(),
            items = listOf(EntryDraftItem(description = "Soup"))
        )
        scopedRepo.saveDraft(draft)
        assertEquals(1, draftDao.drafts.size)

        scopedRepo.discardDraft("d1").join()

        assertTrue(draftDao.drafts.isEmpty())
        assertTrue(draftDao.draftItems.isEmpty())
    }
}
