package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SyncEntryProjectorTest {
    private lateinit var syncRecordDao: FakeSyncRecordDao
    private lateinit var entryDao: FakeEntryDao
    private lateinit var mealBalanceDao: FakeMealBalanceDao
    private lateinit var projector: SyncEntryProjector
    private val reprojectedPlanEntryUuids = mutableListOf<Set<String>>()

    private val devA = "123e4567-e89b-42d3-a456-426614174000"
    private val devB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val entryA = "550e8400-e29b-41d4-a716-446655440001"
    private val entryB = "550e8400-e29b-41d4-a716-446655440002"
    private val itemA = "6ba7b810-9dad-41d1-80b4-00c04fd43001"
    private val itemB = "6ba7b810-9dad-41d1-80b4-00c04fd43002"
    private val photoA = "f47ac10b-58cc-4372-a567-0e02b2c3d401"
    private val blob1 = "a".repeat(64)
    private val blob2 = "b".repeat(64)

    @Before
    fun setUp() {
        syncRecordDao = FakeSyncRecordDao()
        entryDao = FakeEntryDao()
        mealBalanceDao = FakeMealBalanceDao()
        reprojectedPlanEntryUuids.clear()
        projector = SyncEntryProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            mealBalanceDao = mealBalanceDao,
            projectItemPlateOverride = { _, _ -> SyncProjectionResult() },
            reprojectDependentPlansForEntries = { entryUuids ->
                reprojectedPlanEntryUuids += entryUuids
                SyncProjectionResult()
            }
        )
    }

    @Test
    fun snapshotAllPhotoFiles_onlyCapturesDownloadedPhotos() = runTest {
        val entryId = entryDao.insertEntry(
            EntryEntity(
                uuid = entryA,
                slot = EntrySlot.DINNER.name,
                consumedAt = 1_000L,
                localDate = "2026-11-28",
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        val itemId = entryDao.insertItem(
            ItemEntity(
                uuid = itemA,
                entryId = entryId,
                type = ItemType.FOOD.name,
                description = "Pasta",
                position = 0,
                createdAt = 1_000L,
                updatedAt = 1_000L
            )
        )
        entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = photoA,
                    itemId = itemId,
                    fileName = "photo_a.jpg",
                    blobId = blob1,
                    position = 0,
                    createdAt = 1_000L
                ),
                ItemPhotoEntity(
                    uuid = "f47ac10b-58cc-4372-a567-0e02b2c3d402",
                    itemId = itemId,
                    fileName = null,
                    blobId = blob2,
                    position = 1,
                    createdAt = 2_000L
                )
            )
        )

        val snapshot = projector.snapshotAllPhotoFiles()
        assertEquals(mapOf(photoA to PreservedPhotoFile(blobId = blob1, fileName = "photo_a.jpg")), snapshot)
    }

    @Test
    fun projectEntryKey_preservesPhotoAcrossSlotCollisionMergeAndRequeuesOnBlobChange() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devB).encode()
        val t3 = Hlc(3_000L, 0L, devB).encode()

        val recB = entryRecord(entryB, EntrySlot.LUNCH, "2026-11-28", createdAt = 2_000L, location = "Cafe", hlc = t2)
        val recItemB = itemRecord(itemB, entryB, "Sandwich", position = 0, createdAt = 2_000L, hlc = t2)
        val recPhoto = photoRecord(photoA, itemB, blob1, position = 0, createdAt = 2_000L, hlc = t2)
        syncRecordDao.upsertRecord(recB.toEntity())
        syncRecordDao.upsertRecord(recItemB.toEntity())
        syncRecordDao.upsertRecord(recPhoto.toEntity())

        projector.projectEntryKey(entryB, recB, previousGroupKey = null)
        val initialPhoto = checkNotNull(entryDao.getPhotoByUuid(photoA))
        entryDao.updatePhoto(initialPhoto.copy(fileName = "local_b.jpg"))

        // Earlier entry arrives for the same (date, slot) -> becomes canonical while preserving local_b.jpg.
        val recA = entryRecord(entryA, EntrySlot.LUNCH, "2026-11-28", createdAt = 1_000L, location = null, hlc = t1)
        val recItemA = itemRecord(itemA, entryA, "Soup", position = 0, createdAt = 1_000L, hlc = t1)
        syncRecordDao.upsertRecord(recA.toEntity())
        syncRecordDao.upsertRecord(recItemA.toEntity())

        val mergeResult = projector.projectEntryKey(entryA, recA, previousGroupKey = null)
        assertTrue(mergeResult.removedPhotoFileNames.isEmpty())
        assertTrue(mergeResult.pendingPhotoDownloads.isEmpty())
        val mergedEntry = checkNotNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryA))
        assertEquals("Cafe", mergedEntry.entry.locationLabel)
        assertEquals("local_b.jpg", checkNotNull(entryDao.getPhotoByUuid(photoA)).fileName)
        assertTrue(reprojectedPlanEntryUuids.any { entryA in it && entryB in it })

        // Updating the photo record to a new blobId marks the old file for removal and enqueues a new download.
        val updatedPhoto = photoRecord(photoA, itemB, blob2, position = 0, createdAt = 2_000L, hlc = t3)
        syncRecordDao.upsertRecord(updatedPhoto.toEntity())
        val photoChangeResult = projector.projectItemPhotoKey(photoA, updatedPhoto)
        assertEquals(setOf("local_b.jpg"), photoChangeResult.removedPhotoFileNames)
        assertEquals(setOf(PendingPhotoDownload(photoA, blob2)), photoChangeResult.pendingPhotoDownloads)
        assertNull(checkNotNull(entryDao.getPhotoByUuid(photoA)).fileName)
    }

    @Test
    fun projectSlotlessEntryAndUnsupportedItemFields_handleDeletesAndUnsupportedFlags() = runTest {
        val t1 = Hlc(1_000L, 0L, devA).encode()
        val t2 = Hlc(2_000L, 0L, devA).encode()

        val slotless = entryRecord(entryA, slot = null, "2026-11-28", createdAt = 1_000L, location = null, hlc = t1)
        syncRecordDao.upsertRecord(slotless.toEntity())
        val projected = projector.projectSlotlessEntry(
            entryUuid = entryA,
            entryRecord = slotless,
            preservedPhotoFiles = emptyMap(),
            projectDependents = true
        )
        assertEquals(1, projected.projectedCount)
        assertNull(checkNotNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryA)).entry.slot)

        val unsupportedItem = SyncRecord(
            entityType = SyncEntityType.ITEM.name,
            entityKey = itemA,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.FIELDS to SyncGroupRegister(t2, JsonObject(mapOf("type" to JsonPrimitive("UNKNOWN"))))
            )
        )
        syncRecordDao.upsertRecord(unsupportedItem.toEntity())
        assertTrue(projector.projectItemKey(itemA, unsupportedItem).hasUnsupportedRecords)

        val unsupportedHeader = SyncRecord(
            entityType = SyncEntityType.ENTRY.name,
            entityKey = entryA,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(t1, SyncRecordMappers.encodeLifecycle(false)),
                SyncGroupNames.HEADER to SyncGroupRegister(
                    t2,
                    JsonObject(mapOf("slot" to JsonPrimitive("FUTURE_SLOT")))
                )
            )
        )
        val headerResult = projector.projectSlotlessEntry(
            entryUuid = entryA,
            entryRecord = unsupportedHeader,
            preservedPhotoFiles = emptyMap(),
            projectDependents = false
        )
        assertTrue(headerResult.hasUnsupportedRecords)
        assertEquals(1, headerResult.deletedCount)
        assertNull(entryDao.getEntryWithItemsAndPhotosByUuid(entryA))
    }

    private fun entryRecord(
        uuid: String,
        slot: EntrySlot?,
        localDate: String,
        createdAt: Long,
        location: String?,
        hlc: String
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ENTRY.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
            SyncGroupNames.HEADER to SyncGroupRegister(
                hlc,
                SyncRecordMappers.encodeEntryHeader(
                    EntryEntity(
                        uuid = uuid,
                        slot = slot?.name,
                        consumedAt = createdAt,
                        localDate = localDate,
                        locationLabel = location,
                        locationSource = location?.let { LocationSource.MANUAL.name },
                        createdAt = createdAt,
                        updatedAt = createdAt
                    )
                )
            )
        )
    )

    private fun itemRecord(
        uuid: String,
        entryUuid: String,
        description: String,
        position: Int,
        createdAt: Long,
        hlc: String
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                hlc,
                SyncRecordMappers.encodeItemFields(
                    ItemEntity(
                        uuid = uuid,
                        entryId = 0L,
                        type = ItemType.FOOD.name,
                        description = description,
                        position = position,
                        createdAt = createdAt,
                        updatedAt = createdAt
                    ),
                    entryUuid = entryUuid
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
        hlc: String
    ): SyncRecord = SyncRecord(
        entityType = SyncEntityType.ITEM_PHOTO.name,
        entityKey = uuid,
        groups = mapOf(
            SyncGroupNames.LIFECYCLE to SyncGroupRegister(hlc, SyncRecordMappers.encodeLifecycle(false)),
            SyncGroupNames.FIELDS to SyncGroupRegister(
                hlc,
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
