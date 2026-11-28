package fyi.morsel.data.sync

import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.MutableClock
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.UpdateItemInput
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.goals.FakeGoalDao
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCaptureEntriesAndPlansTest {
    private class Replica(val deviceId: String, val clock: MutableClock, syncEnabledInitial: Boolean = true) {
        var syncEnabled: Boolean = syncEnabledInitial
        val txRunner = RecordingTransactionRunner()
        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        private var plannedEntryDaoRef: FakePlannedEntryDao? = null
        val entryDao = FakeEntryDao(onEntryDeleted = { entryId -> plannedEntryDaoRef?.onLoggedEntryDeleted(entryId) })
        val plannedEntryDao = FakePlannedEntryDao(entryDao).also { plannedEntryDaoRef = it }
        val savedPlaceDao = FakeSavedPlaceDao(entryDao)
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()

        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val writer = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = hlcClock,
            isSyncEnabled = { syncEnabled },
            selfDeviceIdProvider = { deviceId }
        )
        val projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
        val entryRepo = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            plannedEntryDao = plannedEntryDao,
            syncRecordWriter = writer,
            photoBlobIdResolver = { fileName ->
                SyncCrypto.encodeHex(SyncCrypto.sha256(fileName.toByteArray(Charsets.UTF_8)))
            }
        )
        val planRepo = PlannedEntryRepository(
            plannedEntryDao = plannedEntryDao,
            entryRepository = entryRepo,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )

        suspend fun pullFrom(other: Replica) {
            val remoteRecords = other.syncRecordDao.getAllRecords().map { it.toDomain() }
            val observedHlcs = ArrayList<Hlc>()
            val changedKeys = ArrayList<Triple<String, String, String?>>()
            for (remote in remoteRecords) {
                val prevEntity = syncRecordDao.getRecord(remote.entityType, remote.entityKey)
                val (merged, changed) = SyncRecordMerger.mergeInto(prevEntity?.toDomain(), remote)
                if (changed) {
                    syncRecordDao.upsertRecord(merged.toEntity())
                    changedKeys += Triple(merged.entityType, merged.entityKey, prevEntity?.groupKey)
                }
                observedHlcs += remote.groups.values.map { it.parsedHlc }
            }
            if (observedHlcs.isNotEmpty()) {
                hlcClock.observeRemote(observedHlcs)
            }
            // Project in dependency order: entries/items/photos first, then plans.
            for ((type, key, prevGroup) in changedKeys.filter { it.first != SyncEntityType.PLANNED_ENTRY.name }) {
                projector.projectKey(type, key, previousGroupKey = prevGroup)
            }
            for ((type, key, prevGroup) in changedKeys.filter { it.first == SyncEntityType.PLANNED_ENTRY.name }) {
                projector.projectKey(type, key, previousGroupKey = prevGroup)
            }
        }

        suspend fun snapshotNormalized(): ReplicaSnapshot {
            val entries = entryDao.observeEntriesWithItemsAndPhotos().first()
                .map { e ->
                    e.entry.copy(id = 0L, updatedAt = 0L) to e.items.sortedBy { it.item.position }.map { i ->
                        i.item.copy(id = 0L, entryId = 0L, updatedAt = 0L) to
                            i.photos.sortedBy { it.position }.map { p -> p.copy(id = 0L, itemId = 0L, fileName = null) }
                    }
                }
                .sortedBy { it.first.uuid }
            val plans = plannedEntryDao.observeAllPlannedEntries().first()
                .map { p ->
                    val linkedUuid = p.plannedEntry.loggedEntryId?.let { id ->
                        entryDao.getEntryWithItemsAndPhotos(id)?.entry?.uuid
                    }
                    Triple(
                        p.plannedEntry.copy(id = 0L, loggedEntryId = null, updatedAt = 0L),
                        linkedUuid,
                        p.items.sortedBy { it.position }.map { it.copy(id = 0L, plannedEntryId = 0L) }
                    )
                }
                .sortedBy { it.first.uuid }
            return ReplicaSnapshot(entries = entries, plans = plans)
        }
    }

    private data class ReplicaSnapshot(val entries: List<Any>, val plans: List<Any>)

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"

    @Test
    fun whenSyncDisabled_entryAndPlanWritesAccumulateZeroSyncRows() = runTest {
        val replica = Replica(devA, MutableClock(Instant.parse("2026-11-27T08:00:00Z")), syncEnabledInitial = false)
        val batch = replica.planRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 27)),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
        )
        replica.planRepo.logPlannedEntry(batch.plannedEntryIds.single(), zoneId = ZoneOffset.UTC)
        replica.planRepo.undoLogPlannedEntry(batch.plannedEntryIds.single())
        replica.planRepo.deletePlannedEntry(batch.plannedEntryIds.single())

        assertTrue(replica.syncRecordDao.getAllRecords().isEmpty())
        assertTrue(replica.syncBucketStateDao.getAllBuckets().isEmpty())
        assertNull(replica.syncLocalStateDao.row)
    }

    @Test
    fun mergedEntryActions_moveClearLocationAndDeleteAbsorbAllMembersAndUndoRestores() = runTest {
        val start = Instant.parse("2026-11-27T08:00:00Z")
        val a = Replica(devA, MutableClock(start))
        val b = Replica(devB, MutableClock(start.plusSeconds(10)))

        // Concurrent Breakfast entries created offline on A and B.
        a.entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = start,
            location = EntryLocation(label = "Home", source = LocationSource.MANUAL),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Oatmeal", photoFileNames = listOf("oats.enc"))),
            zoneId = ZoneOffset.UTC
        )
        b.entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = start.plusSeconds(10),
            location = EntryLocation(label = "Tartine", source = LocationSource.MANUAL),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Croissant")),
            zoneId = ZoneOffset.UTC
        )

        // Exchange so A has a merged Breakfast entry (canonical = A's entry, location = "Tartine" from B).
        a.pullFrom(b)
        val mergedBefore = a.entryRepo.observeEntries().first().single()
        assertEquals("Tartine", mergedBefore.location?.label)
        assertEquals(listOf("Oatmeal", "Croissant"), mergedBefore.items.map { it.description })

        // Local edit on A clears location AND moves the merged entry to LUNCH -> absorbs B's member!
        a.clock.advance(Duration.ofMinutes(5))
        a.entryRepo.updateEntry(
            entryId = mergedBefore.id,
            slot = EntrySlot.LUNCH,
            consumedAt = start.plus(Duration.ofHours(4)),
            location = null,
            items = mergedBefore.items.map { item ->
                UpdateItemInput(
                    id = item.id,
                    type = item.type,
                    description = item.description,
                    photoFileNames = item.photos.map { it.fileName }
                )
            },
            zoneId = ZoneOffset.UTC
        )

        // Sync A -> B: B must converge to ONE LUNCH entry with null location and both items!
        b.pullFrom(a)
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())
        val onB = b.entryRepo.observeEntries().first().single()
        assertEquals(EntrySlot.LUNCH, onB.slot)
        assertNull(onB.location)
        assertEquals(listOf("Oatmeal", "Croissant"), onB.items.map { it.description })

        // Delete on B and sync back -> both empty; Undo (restoreEntry) on B -> both restored!
        b.clock.advance(Duration.ofMinutes(5))
        val deleted = b.entryRepo.deleteEntry(onB.id)!!
        a.pullFrom(b)
        assertTrue(a.entryRepo.observeEntries().first().isEmpty())

        b.clock.advance(Duration.ofMinutes(1))
        b.entryRepo.restoreEntry(deleted)
        a.pullFrom(b)
        assertEquals(1, a.entryRepo.observeEntries().first().size)
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())
    }

    @Test
    fun mergedPlanActions_absorbMembersAndPropagateLogUndoAndSkipUndo() = runTest {
        val start = Instant.parse("2026-11-27T07:00:00Z")
        val a = Replica(devA, MutableClock(start))
        val b = Replica(devB, MutableClock(start.plusSeconds(10)))
        val date = LocalDate.of(2026, 11, 27)

        // Concurrent Breakfast plans created offline on A and B.
        a.planRepo.createPlannedEntries(
            dates = listOf(date),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.FOOD, "Oatmeal"))
        )
        b.planRepo.createPlannedEntries(
            dates = listOf(date),
            slot = EntrySlot.BREAKFAST,
            items = listOf(PlannedItemInput(ItemType.DRINK, "Coffee"))
        )

        // Merge onto A -> single PLANNED entry with both items (no false SKIPPED).
        a.pullFrom(b)
        val mergedPlan = a.planRepo.observeAllPlannedEntries().first().single()
        assertEquals(PlannedEntryStatus.PLANNED, mergedPlan.status)
        assertEquals(listOf("Oatmeal", "Coffee"), mergedPlan.items.map { it.description })

        // 1. Log the merged plan on A -> absorbs B's member & sets status = LOGGED.
        a.clock.advance(Duration.ofMinutes(10))
        a.planRepo.logPlannedEntry(mergedPlan.id, zoneId = ZoneOffset.UTC)
        b.pullFrom(a)
        assertEquals(PlannedEntryStatus.LOGGED, b.planRepo.observeAllPlannedEntries().first().single().status)
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())

        // 2. Undo logging on A (LOGGED -> PLANNED) -> propagates to B!
        a.clock.advance(Duration.ofMinutes(1))
        a.planRepo.undoLogPlannedEntry(mergedPlan.id)
        b.pullFrom(a)
        val afterLogUndoOnB = b.planRepo.observeAllPlannedEntries().first().single()
        assertEquals(PlannedEntryStatus.PLANNED, afterLogUndoOnB.status)
        assertNull(afterLogUndoOnB.loggedEntryId)
        assertTrue(b.entryRepo.observeEntries().first().isEmpty())
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())

        // 3. Skip on B (PLANNED -> SKIPPED), then Unskip on A (SKIPPED -> PLANNED) -> propagates!
        b.clock.advance(Duration.ofMinutes(1))
        b.planRepo.skipPlannedEntry(afterLogUndoOnB.id)
        a.pullFrom(b)
        assertEquals(PlannedEntryStatus.SKIPPED, a.planRepo.observeAllPlannedEntries().first().single().status)

        a.clock.advance(Duration.ofMinutes(1))
        a.planRepo.unskipPlannedEntry(a.planRepo.observeAllPlannedEntries().first().single().id)
        b.pullFrom(a)
        assertEquals(PlannedEntryStatus.PLANNED, b.planRepo.observeAllPlannedEntries().first().single().status)
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())
    }

    @Test
    fun property_mixedLocalWritesAndRemoteMergesPreserveProjectionInvariantAndConverge() = runTest {
        val rng = Random(20261127L)
        val start = Instant.parse("2026-11-27T08:00:00Z")
        val a = Replica(devA, MutableClock(start))
        val b = Replica(devB, MutableClock(start.plusSeconds(3)))
        val replicas = listOf(a, b)
        val dates = listOf(LocalDate.of(2026, 11, 27), LocalDate.of(2026, 11, 28))
        val slots = listOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)

        repeat(80) { step ->
            val target = replicas[rng.nextInt(replicas.size)]
            target.clock.advance(Duration.ofSeconds(rng.nextInt(1, 30).toLong()))
            val date = dates[rng.nextInt(dates.size)]
            val slot = slots[rng.nextInt(slots.size)]

            when (rng.nextInt(9)) {
                0 -> {
                    val chosenSlot = if (rng.nextInt(4) == 0) null else slot
                    val consumed = date.atTime(LocalTime.of(8 + rng.nextInt(12), rng.nextInt(60)))
                        .atZone(ZoneOffset.UTC)
                        .toInstant()
                    target.entryRepo.createEntry(
                        slot = chosenSlot,
                        consumedAt = consumed,
                        location = if (rng.nextBoolean()) {
                            EntryLocation(label = "Spot ${step % 4}", source = LocationSource.MANUAL)
                        } else {
                            null
                        },
                        items = listOf(
                            NewItemInput(
                                type = if (rng.nextBoolean()) ItemType.FOOD else ItemType.DRINK,
                                preparation = if (rng.nextBoolean()) Preparation.HOMEMADE else null,
                                description = "Meal $step"
                            )
                        ),
                        zoneId = ZoneOffset.UTC
                    )
                }

                1 -> {
                    val existing = target.entryRepo.observeEntries().first()
                    if (existing.isNotEmpty()) {
                        val pick = existing[rng.nextInt(existing.size)]
                        target.entryRepo.updateEntry(
                            entryId = pick.id,
                            slot = if (rng.nextInt(3) == 0) slot else pick.slot,
                            consumedAt = pick.consumedAt,
                            location = if (rng.nextBoolean()) {
                                EntryLocation(label = "Edited ${step % 3}", source = LocationSource.MANUAL)
                            } else {
                                null
                            },
                            items = pick.items.mapIndexed { idx, item ->
                                UpdateItemInput(
                                    id = item.id,
                                    type = item.type,
                                    preparation = item.preparation,
                                    description = if (idx == 0) "Edited $step" else item.description,
                                    photoFileNames = item.photos.map { it.fileName }
                                )
                            },
                            zoneId = ZoneOffset.UTC
                        )
                    }
                }

                2 -> {
                    val existing = target.entryRepo.observeEntries().first()
                    if (existing.isNotEmpty()) {
                        val pick = existing[rng.nextInt(existing.size)]
                        target.entryRepo.appendItemToEntry(
                            pick.id,
                            NewItemInput(ItemType.DRINK, description = "Drink $step")
                        )
                    }
                }

                3 -> {
                    val existing = target.entryRepo.observeEntries().first()
                    if (existing.isNotEmpty()) {
                        val pick = existing[rng.nextInt(existing.size)]
                        val deleted = target.entryRepo.deleteEntry(pick.id)
                        if (deleted != null && rng.nextInt(100) < 30) {
                            target.clock.advance(Duration.ofSeconds(1))
                            target.entryRepo.restoreEntry(deleted)
                        }
                    }
                }

                4 -> {
                    target.planRepo.createPlannedEntries(
                        dates = listOf(date),
                        slot = slot,
                        items = listOf(PlannedItemInput(ItemType.FOOD, "Plan $step"))
                    )
                }

                5 -> {
                    val planned = target.planRepo.observeAllPlannedEntries().first()
                        .filter { it.status == PlannedEntryStatus.PLANNED }
                    if (planned.isNotEmpty()) {
                        val pick = planned[rng.nextInt(planned.size)]
                        target.planRepo.logPlannedEntry(pick.id, zoneId = ZoneOffset.UTC)
                        if (rng.nextInt(100) < 40) {
                            target.clock.advance(Duration.ofSeconds(1))
                            target.planRepo.undoLogPlannedEntry(pick.id)
                        }
                    }
                }

                6 -> {
                    val plans = target.planRepo.observeAllPlannedEntries().first()
                    if (plans.isNotEmpty()) {
                        val pick = plans[rng.nextInt(plans.size)]
                        when (pick.status) {
                            PlannedEntryStatus.PLANNED -> target.planRepo.skipPlannedEntry(pick.id)
                            PlannedEntryStatus.SKIPPED -> target.planRepo.unskipPlannedEntry(pick.id)
                            PlannedEntryStatus.LOGGED -> target.planRepo.undoLogPlannedEntry(pick.id)
                        }
                    }
                }

                7 -> {
                    val plans = target.planRepo.observeAllPlannedEntries().first()
                    if (plans.isNotEmpty()) {
                        val pick = plans[rng.nextInt(plans.size)]
                        target.planRepo.deletePlannedEntry(pick.id)
                    }
                }

                else -> {
                    // Interleaved gossip merge between A and B.
                    val peer = if (target === a) b else a
                    target.pullFrom(peer)
                }
            }
        }

        // Verify projection invariant on each replica BEFORE final sync.
        for (replica in replicas) {
            val before = replica.snapshotNormalized()
            replica.projector.reprojectAllFromScratch()
            val after = replica.snapshotNormalized()
            assertEquals("Projection invariant failed for ${replica.deviceId}", before, after)
        }

        // Final bidirectional sync -> both replicas converge to identical canonical records and identical Room tables!
        a.pullFrom(b)
        b.pullFrom(a)

        val recordsA = a.syncRecordDao.getAllRecords().map { it.toDomain() }.sortedWith(SyncBuckets::compareRecordOrder)
        val recordsB = b.syncRecordDao.getAllRecords().map { it.toDomain() }.sortedWith(SyncBuckets::compareRecordOrder)
        assertEquals(recordsA.map { it.toCanonicalJson() }, recordsB.map { it.toCanonicalJson() })
        assertEquals(a.snapshotNormalized(), b.snapshotNormalized())

        // Reproject both from scratch after convergence -> identical!
        val converged = a.snapshotNormalized()
        a.projector.reprojectAllFromScratch()
        b.projector.reprojectAllFromScratch()
        assertEquals(converged, a.snapshotNormalized())
        assertEquals(converged, b.snapshotNormalized())
        assertFalse(a.syncRecordDao.getAllRecords().isEmpty())
    }
}
