package fyi.morsel.navigation

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.MutableClock
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.RecordingTransactionRunner
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderDestinationResolverTest {
    @Test
    fun resolvesCaptureWithMatchedPlannedEntryWhenPhotoStoreAvailable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-22T12:00:00Z"), ZoneOffset.UTC)
        val (plannedRepo) = createRepositories(clock)
        val batch = plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.LUNCH,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Turkey wrap"))
        )
        val resolver = ReminderDestinationResolver(
            plannedEntryRepository = plannedRepo,
            hasPhotoStore = true,
            clock = clock,
            ioDispatcher = dispatcher
        )

        val result = resolver.resolve(slot = EntrySlot.LUNCH, zoneId = ZoneOffset.UTC)

        assertTrue(result is ReminderDestination.Capture)
        val route = (result as ReminderDestination.Capture).route
        assertEquals(ItemType.FOOD, route.itemType)
        assertEquals(EntrySlot.LUNCH, route.initialSlot)
        assertEquals(batch.plannedEntryIds.single(), route.plannedEntryId)
        assertEquals(EntryRepository.MAX_PHOTOS_PER_ITEM, route.maxPhotos)
        assertEquals(false, route.returnToEditor)
    }

    @Test
    fun resolvesEditorWithoutPhotoStoreAndUsesZoneLocalDateForPlanLookup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // 2026-11-23T02:30Z is still 2026-11-22 at 20:30 in America/Chicago (UTC-6).
        val clock = MutableClock(Instant.parse("2026-11-23T02:30:00Z"), ZoneOffset.UTC)
        val (plannedRepo) = createRepositories(clock)
        val batch = plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.DINNER,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Roast chicken"))
        )
        val resolver = ReminderDestinationResolver(
            plannedEntryRepository = plannedRepo,
            hasPhotoStore = false,
            clock = clock,
            ioDispatcher = dispatcher
        )

        val result = resolver.resolve(slot = EntrySlot.DINNER, zoneId = ZoneId.of("America/Chicago"))

        assertTrue(result is ReminderDestination.Editor)
        val route = (result as ReminderDestination.Editor).route
        assertNull(route.entryId)
        assertEquals(ItemType.FOOD, route.initialItemType)
        assertEquals(EntrySlot.DINNER, route.initialSlot)
        assertEquals(batch.plannedEntryIds.single(), route.plannedEntryId)
    }

    @Test
    fun returnsNullPlannedEntryIdWhenSlotOrRepositoryIsMissing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val clock = MutableClock(Instant.parse("2026-11-22T08:00:00Z"), ZoneOffset.UTC)
        val (plannedRepo) = createRepositories(clock)
        plannedRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
        )

        val nullSlotResult = ReminderDestinationResolver(
            plannedEntryRepository = plannedRepo,
            hasPhotoStore = false,
            clock = clock,
            ioDispatcher = dispatcher
        ).resolve(slot = null, zoneId = ZoneOffset.UTC) as ReminderDestination.Editor
        assertNull(nullSlotResult.route.initialSlot)
        assertNull(nullSlotResult.route.plannedEntryId)

        val nullRepoResult = ReminderDestinationResolver(
            plannedEntryRepository = null,
            hasPhotoStore = true,
            clock = clock,
            ioDispatcher = dispatcher
        ).resolve(slot = EntrySlot.BREAKFAST, zoneId = ZoneOffset.UTC) as ReminderDestination.Capture
        assertEquals(EntrySlot.BREAKFAST, nullRepoResult.route.initialSlot)
        assertNull(nullRepoResult.route.plannedEntryId)
    }

    private fun createRepositories(clock: MutableClock): Pair<PlannedEntryRepository, EntryRepository> {
        lateinit var plannedDaoRef: FakePlannedEntryDao
        val entryDao = FakeEntryDao(onEntryDeleted = { plannedDaoRef.onLoggedEntryDeleted(it) })
        val plannedDao = FakePlannedEntryDao(entryDao).also { plannedDaoRef = it }
        val txRunner = RecordingTransactionRunner()
        val entryRepo = EntryRepository(entryDao, txRunner, clock)
        val plannedRepo = PlannedEntryRepository(plannedDao, entryRepo, txRunner, clock)
        return plannedRepo to entryRepo
    }
}
