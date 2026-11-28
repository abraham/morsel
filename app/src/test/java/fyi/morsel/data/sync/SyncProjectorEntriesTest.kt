package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.goals.FakeGoalDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncProjectorEntriesTest {
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var entryDao: FakeEntryDao
    private lateinit var projector: SyncProjector

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val entryUuid = "550e8400-e29b-41d4-a716-446655440000"
    private val itemUuid1 = "6ba7b810-9dad-41d1-80b4-00c04fd43001"
    private val itemUuid2 = "6ba7b810-9dad-41d1-80b4-00c04fd43002"
    private val itemUuid3 = "6ba7b810-9dad-41d1-80b4-00c04fd43003"

    @Before
    fun setUp() {
        syncRecordDao = FakeSyncRecordDao()
        entryDao = FakeEntryDao()
        projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = FakePlannedEntryDao(entryDao),
            savedPlaceDao = FakeSavedPlaceDao(entryDao),
            goalDao = FakeGoalDao(),
            mealBalanceDao = FakeMealBalanceDao()
        )
    }

    @Test
    fun childrenArrivingBeforeParents_areRetainedAndProjectedOnceParentArrives() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val photoUuid = "f47ac10b-58cc-4372-a567-0e02b2c3d401"
        val blobId = "a".repeat(64)

        // 1. Photo arrives first (neither ITEM nor ENTRY exists yet) -> retained, not projected.
        val photoResult = mergeAndProject(
            photoRecord(
                photoUuid,
                itemUuid1,
                blobId,
                position = 0,
                createdAt = 1000L,
                fieldsHlc = t1,
                lifecycleHlc = t1
            )
        )
        assertTrue(entryDao.observeEntriesWithItemsAndPhotos().first().isEmpty())
        assertTrue(photoResult.pendingPhotoDownloads.isEmpty())

        // 2. Item arrives second (ENTRY still missing) -> retained, not projected.
        mergeAndProject(
            itemRecord(
                itemUuid1,
                entryUuid,
                "Ramen",
                position = 0,
                createdAt = 1000L,
                fieldsHlc = t1,
                lifecycleHlc = t1
            )
        )
        assertTrue(entryDao.observeEntriesWithItemsAndPhotos().first().isEmpty())

        // 3. Entry arrives last -> entry, child item, and pending photo all project together!
        val entryResult = mergeAndProject(
            entryRecord(entryUuid, EntrySlot.DINNER, headerHlc = t1, lifecycleHlc = t1, deleted = false)
        )
        val projected = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)
        assertNotNull(projected)
        assertEquals(1, projected!!.items.size)
        assertEquals("Ramen", projected.items.single().item.description)
        val projectedPhoto = projected.items.single().photos.single()
        assertEquals(photoUuid, projectedPhoto.uuid)
        assertEquals(blobId, projectedPhoto.blobId)
        assertNull(projectedPhoto.fileName)
        assertEquals(setOf(PendingPhotoDownload(photoUuid, blobId)), entryResult.pendingPhotoDownloads)
    }

    @Test
    fun newerChildItemEdit_restoresDeletedEntryWithRetainedHeader() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2DeleteEntry = Hlc(2000L, 0L, devA).encode()
        val t3ConcurrentItemEdit = Hlc(2000L, 0L, devB).encode() // > t2DeleteEntry
        val t4DeleteEntryAfterEdit = Hlc(3000L, 0L, devA).encode()

        // Create entry + item at t1.
        mergeAndProject(entryRecord(entryUuid, EntrySlot.LUNCH, headerHlc = t1, lifecycleHlc = t1, deleted = false))
        mergeAndProject(
            itemRecord(
                itemUuid1,
                entryUuid,
                "Salad",
                position = 0,
                createdAt = 1000L,
                fieldsHlc = t1,
                lifecycleHlc = t1
            )
        )
        assertNotNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid))

        // Device A deletes entry at t2 -> entry & item hidden.
        mergeAndProject(
            entryRecord(entryUuid, EntrySlot.LUNCH, headerHlc = t1, lifecycleHlc = t2DeleteEntry, deleted = true)
        )
        assertNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid))

        // Device B concurrently edited child item at t3 > t2 -> restores entry with retained header + edited item!
        mergeAndProject(
            itemRecord(
                itemUuid1,
                entryUuid,
                "Greek salad",
                position = 0,
                createdAt = 1000L,
                fieldsHlc = t3ConcurrentItemEdit,
                lifecycleHlc = t1
            )
        )
        val restored = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)
        assertNotNull(restored)
        assertEquals(EntrySlot.LUNCH.name, restored!!.entry.slot)
        assertEquals(listOf("Greek salad"), restored.items.map { it.item.description })

        // Reproject from scratch preserves restored entry.
        projector.reprojectAllFromScratch()
        assertEquals(
            listOf("Greek salad"),
            entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)!!.items.map { it.item.description }
        )

        // Device A observes edit and deletes entry at t4 > t3 -> stays deleted.
        mergeAndProject(
            entryRecord(
                entryUuid,
                EntrySlot.LUNCH,
                headerHlc = t1,
                lifecycleHlc = t4DeleteEntryAfterEdit,
                deleted = true
            )
        )
        assertNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid))
    }

    @Test
    fun positionCompaction_ordersByPositionCreatedAtUuidAndRetainsMoreThanFivePhotos() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        mergeAndProject(entryRecord(entryUuid, null, headerHlc = t1, lifecycleHlc = t1, deleted = false))

        // Three items with colliding/sparse positions: (pos=5, created=100, uuid3), (pos=0, created=200, uuid2),
        // (pos=0, created=100, uuid1) -> deterministic compacted positions 0, 1, 2.
        mergeAndProject(
            itemRecord(itemUuid3, entryUuid, "Third", position = 5, createdAt = 100L, fieldsHlc = t1, lifecycleHlc = t1)
        )
        mergeAndProject(
            itemRecord(
                itemUuid2,
                entryUuid,
                "Second",
                position = 0,
                createdAt = 200L,
                fieldsHlc = t1,
                lifecycleHlc = t1
            )
        )
        mergeAndProject(
            itemRecord(itemUuid1, entryUuid, "First", position = 0, createdAt = 100L, fieldsHlc = t1, lifecycleHlc = t1)
        )

        val projectedEntry = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)!!
        assertEquals(listOf(itemUuid1, itemUuid2, itemUuid3), projectedEntry.items.map { it.item.uuid })
        assertEquals(listOf(0, 1, 2), projectedEntry.items.map { it.item.position })

        // Concurrent additions leave 7 photos on itemUuid1 (> EntryRepository.MAX_PHOTOS_PER_ITEM = 5) with
        // colliding positions (two at pos=0, five at pos=1) -> all 7 retained and compacted 0..6.
        val photoUuids = (1..7).map { "f47ac10b-58cc-4372-a567-0e02b2c3d40$it" }
        photoUuids.forEachIndexed { idx, pUuid ->
            mergeAndProject(
                photoRecord(
                    uuid = pUuid,
                    itemUuid = itemUuid1,
                    blobId = "%064x".format(idx + 1),
                    position = if (idx < 2) 0 else 1,
                    createdAt = 1000L + idx,
                    fieldsHlc = t1,
                    lifecycleHlc = t1
                )
            )
        }

        val photos = entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid)!!.items.first().photos.sortedBy {
            it.position
        }
        assertEquals(7, photos.size)
        assertEquals(photoUuids, photos.map { it.uuid })
        assertEquals((0..6).toList(), photos.map { it.position })
        assertTrue(photos.all { it.fileName == null })
    }

    @Test
    fun photoFilePreservationAndRemoval_tracksDownloadedFilesAcrossUpdatesAndDeletes() = runTest {
        val t1 = Hlc(1000L, 0L, devA).encode()
        val t2 = Hlc(2000L, 0L, devA).encode()
        val p1 = "f47ac10b-58cc-4372-a567-0e02b2c3d401"
        val p2 = "f47ac10b-58cc-4372-a567-0e02b2c3d402"
        val b1 = "1".repeat(64)
        val b2 = "2".repeat(64)

        mergeAndProject(entryRecord(entryUuid, EntrySlot.BREAKFAST, headerHlc = t1, lifecycleHlc = t1, deleted = false))
        mergeAndProject(
            itemRecord(itemUuid1, entryUuid, "Oats", position = 0, createdAt = 1000L, fieldsHlc = t1, lifecycleHlc = t1)
        )
        mergeAndProject(
            photoRecord(p1, itemUuid1, b1, position = 0, createdAt = 1000L, fieldsHlc = t1, lifecycleHlc = t1)
        )
        mergeAndProject(
            photoRecord(p2, itemUuid1, b2, position = 1, createdAt = 1001L, fieldsHlc = t1, lifecycleHlc = t1)
        )

        // Simulate both photos downloaded locally.
        entryDao.updatePhoto(entryDao.getPhotoByUuid(p1)!!.copy(fileName = "local-1.enc"))
        entryDao.updatePhoto(entryDao.getPhotoByUuid(p2)!!.copy(fileName = "local-2.enc"))

        // Updating item description preserves downloaded file_names and does not re-enqueue downloads.
        val afterItemUpdate = mergeAndProject(
            itemRecord(
                itemUuid1,
                entryUuid,
                "Oats & fruit",
                position = 0,
                createdAt = 1000L,
                fieldsHlc = t2,
                lifecycleHlc = t1
            )
        )
        assertTrue(afterItemUpdate.pendingPhotoDownloads.isEmpty())
        assertTrue(afterItemUpdate.removedPhotoFileNames.isEmpty())
        assertEquals("local-1.enc", entryDao.getPhotoByUuid(p1)!!.fileName)
        assertEquals("local-2.enc", entryDao.getPhotoByUuid(p2)!!.fileName)

        // Deleting p2 reports local-2.enc for cleanup while keeping local-1.enc intact.
        val afterPhotoDelete = mergeAndProject(
            photoRecord(
                p2,
                itemUuid1,
                b2,
                position = 1,
                createdAt = 1001L,
                fieldsHlc = t1,
                lifecycleHlc = t2,
                deleted = true
            )
        )
        assertEquals(setOf("local-2.enc"), afterPhotoDelete.removedPhotoFileNames)
        assertEquals("local-1.enc", entryDao.getPhotoByUuid(p1)!!.fileName)
        assertNull(entryDao.getPhotoByUuid(p2))

        // Reproject from scratch preserves local-1.enc for surviving photo p1.
        val reprojected = projector.reprojectAllFromScratch()
        assertTrue(reprojected.removedPhotoFileNames.isEmpty())
        assertEquals("local-1.enc", entryDao.getPhotoByUuid(p1)!!.fileName)

        // Deleting the parent entry reports remaining cascaded photo file local-1.enc for cleanup.
        val afterEntryDelete = mergeAndProject(
            entryRecord(entryUuid, EntrySlot.BREAKFAST, headerHlc = t1, lifecycleHlc = t2, deleted = true)
        )
        assertEquals(setOf("local-1.enc"), afterEntryDelete.removedPhotoFileNames)
        assertNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryUuid))
    }

    private suspend fun mergeAndProject(incoming: SyncRecord): SyncProjectionResult {
        val existing = syncRecordDao.getRecord(incoming.entityType, incoming.entityKey)?.toDomain()
        val (merged, _) = SyncRecordMerger.mergeInto(existing, incoming)
        syncRecordDao.upsertRecord(merged.toEntity())
        return projector.projectKey(merged.entityType, merged.entityKey)
    }

    private fun entryRecord(
        uuid: String,
        slot: EntrySlot?,
        headerHlc: String,
        lifecycleHlc: String,
        deleted: Boolean
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ENTRY.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.HEADER to SyncGroupRegister(
                headerHlc,
                SyncRecordMappers.encodeEntryHeader(
                    EntryEntity(
                        uuid = uuid,
                        slot = slot?.name,
                        consumedAt = 1_795_717_748_254L,
                        localDate = "2026-11-27",
                        createdAt = 1000L,
                        updatedAt = 1000L
                    )
                )
            )
        )
    )

    private fun itemRecord(
        uuid: String,
        parentEntryUuid: String,
        description: String,
        position: Int,
        createdAt: Long,
        fieldsHlc: String,
        lifecycleHlc: String,
        deleted: Boolean = false
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                fieldsHlc,
                SyncRecordMappers.encodeItemFields(
                    ItemEntity(
                        uuid = uuid,
                        entryId = 0L,
                        position = position,
                        type = ItemType.FOOD.name,
                        origin = Preparation.HOMEMADE.name,
                        description = description,
                        createdAt = createdAt,
                        updatedAt = createdAt
                    ),
                    entryUuid = parentEntryUuid
                )
            )
        )
    )

    private fun photoRecord(
        uuid: String,
        itemUuid: String,
        blobId: String,
        position: Int,
        createdAt: Long,
        fieldsHlc: String,
        lifecycleHlc: String,
        deleted: Boolean = false
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM_PHOTO.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(lifecycleHlc, SyncRecordMappers.encodeLifecycle(deleted)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                fieldsHlc,
                SyncRecordMappers.encodeItemPhotoFields(
                    ItemPhotoEntity(
                        uuid = uuid,
                        itemId = 0L,
                        fileName = null,
                        blobId = blobId,
                        position = position,
                        createdAt = createdAt
                    ),
                    itemUuid = itemUuid
                )
            )
        )
    )
}
