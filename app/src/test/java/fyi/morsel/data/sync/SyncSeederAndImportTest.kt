package fyi.morsel.data.sync

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.OsmElementType
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.GoalEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.ItemPlateOverrideEntity
import fyi.morsel.data.db.PhrasePlateOverrideEntity
import fyi.morsel.data.db.PlannedEntryEntity
import fyi.morsel.data.db.PlannedEntryItemEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncSeederAndImportTest {

    private val selfDevice = "11111111-1111-4111-8111-111111111111"
    private val peerDevice = "22222222-2222-4222-8222-222222222222"

    private val entryUuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
    private val entryUuid2 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2"
    private val itemUuid1 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1"
    private val itemUuid2 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb2"
    private val photoUuid1 = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1"
    private val photoUuid2 = "cccccccc-cccc-4ccc-8ccc-ccccccccccc2"
    private val placeUuidLocal = "dddddddd-dddd-4ddd-8ddd-ddddddddddd1"
    private val placeUuidRemote = "dddddddd-dddd-4ddd-8ddd-ddddddddddd2"
    private val placeUuidDeleted = "dddddddd-dddd-4ddd-8ddd-ddddddddddd3"
    private val planUuid1 = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeee1"
    private val planItemUuid1 = "ffffffff-ffff-4fff-8fff-fffffffffff1"
    private val goalUuid1 = "12121212-1212-4121-8121-121212121212"

    private val blobId1 = "a".repeat(64)
    private val blobId2 = "b".repeat(64)

    private class Harness(wallMs: Long = 1_700_000_000_000L, syncEnabled: Boolean = true) {
        var enabled: Boolean = syncEnabled
        var nowMs: Long = wallMs
        private val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }

        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        val syncBlobQueueDao = FakeSyncBlobQueueDao()
        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao()
        val plannedEntryDao = FakePlannedEntryDao()
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()

        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val projector = SyncProjector(
            syncRecordDao = syncRecordDao,
            entryDao = entryDao,
            plannedEntryDao = plannedEntryDao,
            savedPlaceDao = savedPlaceDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao
        )
        val seeder = SyncSeeder(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = hlcClock,
            projector = projector,
            entryDao = entryDao,
            savedPlaceDao = savedPlaceDao,
            plannedEntryDao = plannedEntryDao,
            goalDao = goalDao,
            mealBalanceDao = mealBalanceDao,
            isSyncEnabled = { enabled }
        )
    }

    @Test
    fun seedFromLocalDatabase_seedsAllEightEntityTypesWithHistoricalHlcsAndAdvancesClock() = runTest {
        // Wall clock is deliberately earlier than the newest seeded row to prove clock advancement.
        val harness = Harness(wallMs = 1_700_000_000_000L)

        val entryId = harness.entryDao.insertEntry(
            EntryEntity(
                uuid = entryUuid1,
                slot = EntrySlot.LUNCH.name,
                consumedAt = 1_700_000_100_000L,
                localDate = "2026-06-15",
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_150_000L
            )
        )
        val itemId = harness.entryDao.insertItem(
            ItemEntity(
                uuid = itemUuid1,
                entryId = entryId,
                description = "Salmon bowl",
                position = 0,
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_200_000L
            )
        )
        harness.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = photoUuid1,
                    itemId = itemId,
                    fileName = "photo_1.enc",
                    blobId = null,
                    position = 0,
                    createdAt = 1_700_000_250_000L
                ),
                // Second photo sharing the same JPEG content / blobId tests queue deduplication.
                ItemPhotoEntity(
                    uuid = photoUuid2,
                    itemId = itemId,
                    fileName = "photo_1_dup.enc",
                    blobId = null,
                    position = 1,
                    createdAt = 1_700_000_260_000L
                )
            )
        )

        harness.savedPlaceDao.insertSavedPlace(
            SavedPlaceEntity(
                uuid = placeUuidLocal,
                label = "Cafe Sol",
                latitude = 37.7749,
                longitude = -122.4194,
                createdAt = 1_700_000_010_000L,
                updatedAt = 1_700_000_300_000L
            )
        )

        val planId = harness.plannedEntryDao.insertPlannedEntry(
            PlannedEntryEntity(
                uuid = planUuid1,
                plannedDate = "2026-06-15",
                slot = EntrySlot.DINNER.name,
                status = PlannedEntryStatus.LOGGED.name,
                loggedEntryId = entryId,
                createdAt = 1_700_000_050_000L,
                updatedAt = 1_700_000_350_000L
            )
        )
        harness.plannedEntryDao.insertPlannedEntryItems(
            listOf(
                PlannedEntryItemEntity(
                    uuid = planItemUuid1,
                    plannedEntryId = planId,
                    description = "Roast chicken",
                    position = 0
                )
            )
        )
        val planItemId = harness.plannedEntryDao.getPlannedEntryItemByUuid(planItemUuid1)!!.id

        harness.goalDao.insertGoal(
            GoalEntity(
                uuid = goalUuid1,
                title = "Cook at home",
                category = GoalCategory.PREPARATION.name,
                operator = GoalOperator.AT_LEAST.name,
                targetCount = 5,
                targetUnit = GoalTargetUnit.ENTRIES.name,
                period = GoalPeriod.WEEKLY.name,
                startDate = "2026-06-01",
                status = GoalStatus.ACTIVE.name,
                createdAt = 1_700_000_020_000L,
                updatedAt = 1_700_000_400_000L
            )
        )

        harness.mealBalanceDao.upsertItemOverride(
            ItemPlateOverrideEntity(
                itemId = itemId,
                plannedItemId = null,
                descriptionHash = "hash-1",
                spansJson = "[]",
                source = ParseSource.USER_OVERRIDE.name,
                updatedAt = 1_700_000_450_000L
            )
        )
        harness.mealBalanceDao.upsertItemOverride(
            ItemPlateOverrideEntity(
                itemId = null,
                plannedItemId = planItemId,
                descriptionHash = "hash-2",
                spansJson = "[]",
                source = ParseSource.USER_OVERRIDE.name,
                updatedAt = 1_700_000_460_000L
            )
        )
        harness.mealBalanceDao.upsertPhraseOverride(
            PhrasePlateOverrideEntity(
                normalizedPhrase = "salmon bowl",
                displayPhrase = "Salmon bowl",
                categoriesCsv = "HEALTHY_PROTEIN,WHOLE_GRAINS,VEGETABLES",
                updatedAt = 1_700_000_500_000L
            )
        )

        val result = harness.seeder.seedFromLocalDatabase(
            selfDeviceId = selfDevice,
            photoBlobIdResolver = { fileName ->
                when (fileName) {
                    "photo_1.enc", "photo_1_dup.enc" -> blobId1
                    else -> null
                }
            }
        )

        assertEquals(10, result.seededRecordCount)
        assertEquals(10, result.changedRecordCount)
        assertEquals(0, result.adoptedSavedPlaceCount)
        assertEquals(1, result.enqueuedPhotoUploadCount)
        val expectedGoalBucket = SyncBuckets.bucketFor(SyncEntityType.GOAL.name, goalUuid1)
        val expectedEntryBucket = SyncBuckets.bucketFor(SyncEntityType.ENTRY.name, entryUuid1)
        assertTrue(result.dirtyBuckets.contains(expectedGoalBucket))
        assertTrue(result.dirtyBuckets.contains(expectedEntryBucket))

        // Verify seeded HLCs: updatedAt for normal entities, createdAt for ITEM_PHOTO.
        val entryRecord = harness.syncRecordDao.getRecord(SyncEntityType.ENTRY.name, entryUuid1)!!.toDomain()
        assertEquals(
            Hlc(1_700_000_150_000L, 0L, selfDevice).encode(),
            entryRecord.groups.getValue(SyncGroupNames.HEADER).hlc
        )
        val photoRecord = harness.syncRecordDao.getRecord(SyncEntityType.ITEM_PHOTO.name, photoUuid1)!!.toDomain()
        assertEquals(
            Hlc(1_700_000_250_000L, 0L, selfDevice).encode(),
            photoRecord.groups.getValue(SyncGroupNames.FIELDS).hlc
        )
        // Verify blob_id persisted on Room photo row and queued for UPLOAD.
        assertEquals(blobId1, harness.entryDao.getPhotoByUuid(photoUuid1)?.blobId)
        assertEquals(blobId1, harness.entryDao.getPhotoByUuid(photoUuid2)?.blobId)
        val queueItem = harness.syncBlobQueueDao.getByBlobId(blobId1)
        assertNotNull(queueItem)
        assertEquals(SyncBlobDirections.UPLOAD, queueItem!!.direction)
        assertEquals(SyncBlobStates.PENDING, queueItem.state)

        // Verify dirty bucket markers.
        assertEquals(true, harness.syncBucketStateDao.getBucket(expectedGoalBucket)?.dirty)
        assertEquals(true, harness.syncBucketStateDao.getBucket(expectedEntryBucket)?.dirty)

        // Local HLC clock must have advanced past the greatest seeded timestamp (1_700_000_500_000L).
        val nextHlc = harness.hlcClock.nextLocal(selfDevice)
        val greatestSeeded = Hlc(1_700_000_500_000L, 0L, selfDevice)
        assertTrue("Expected $nextHlc > $greatestSeeded", nextHlc > greatestSeeded)

        // Full re-projection from scratch preserves all seeded entities.
        harness.projector.reprojectAllFromScratch()
        assertEquals(1, harness.entryDao.getAllEntriesWithItemsAndPhotos().size)
        assertEquals("Salmon bowl", harness.entryDao.getItemByUuid(itemUuid1)?.description)
        assertEquals(1, harness.savedPlaceDao.getAllSavedPlaces().size)
        assertEquals(1, harness.plannedEntryDao.getAllPlannedEntries().size)
        assertEquals(1, harness.goalDao.getAllGoals().size)
        assertEquals(2, harness.mealBalanceDao.getAllItemOverrides().size)
        assertEquals(1, harness.mealBalanceDao.getAllPhraseOverrides().size)
    }

    @Test
    fun seedFromLocalDatabase_neverOverridesNewerVaultEditsOrDeletions() = runTest {
        val harness = Harness()

        // Existing vault already has a newer edit to goalUuid1 AND a newer deletion of photoUuid1.
        val newerPeerHlc = Hlc(1_700_001_000_000L, 0L, peerDevice).encode()
        val olderGoalLocal = GoalEntity(
            uuid = goalUuid1,
            title = "Old local title",
            category = GoalCategory.PREPARATION.name,
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 2,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            startDate = "2026-06-01",
            status = GoalStatus.ACTIVE.name,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_500_000L
        )
        harness.goalDao.insertGoal(olderGoalLocal)

        val newerRemoteGoalRecord = SyncRecord(
            entityType = SyncEntityType.GOAL.name,
            entityKey = goalUuid1,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    newerPeerHlc,
                    SyncRecordMappers.encodeLifecycle(false)
                ),
                SyncGroupNames.DEFINITION to SyncGroupRegister(
                    newerPeerHlc,
                    SyncRecordMappers.encodeGoalDefinition(
                        olderGoalLocal.copy(targetCount = 7, title = "Newer remote title")
                    )
                ),
                SyncGroupNames.STATE to SyncGroupRegister(
                    newerPeerHlc,
                    SyncRecordMappers.encodeGoalState(olderGoalLocal.copy(status = GoalStatus.PAUSED.name))
                )
            )
        )
        harness.syncRecordDao.upsertRecord(newerRemoteGoalRecord.toEntity())

        // Local entry/item/photo whose photo was deleted in the vault at a newer HLC.
        val entryId = harness.entryDao.insertEntry(
            EntryEntity(
                uuid = entryUuid1,
                slot = EntrySlot.BREAKFAST.name,
                consumedAt = 1_700_000_100_000L,
                localDate = "2026-06-15",
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_100_000L
            )
        )
        val itemId = harness.entryDao.insertItem(
            ItemEntity(
                uuid = itemUuid1,
                entryId = entryId,
                description = "Oats",
                position = 0,
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_100_000L
            )
        )
        harness.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = photoUuid1,
                    itemId = itemId,
                    fileName = "deleted_remote.enc",
                    blobId = blobId1,
                    position = 0,
                    createdAt = 1_700_000_100_000L
                )
            )
        )
        val remoteDeletedPhoto = SyncRecord(
            entityType = SyncEntityType.ITEM_PHOTO.name,
            entityKey = photoUuid1,
            groups = mapOf(
                SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                    newerPeerHlc,
                    SyncRecordMappers.encodeLifecycle(true)
                ),
                SyncGroupNames.FIELDS to SyncGroupRegister(
                    Hlc(1_700_000_100_000L, 0L, peerDevice).encode(),
                    SyncRecordMappers.encodeItemPhotoFields(
                        photo = ItemPhotoEntity(
                            uuid = photoUuid1,
                            itemId = itemId,
                            fileName = null,
                            blobId = blobId1,
                            position = 0,
                            createdAt = 1_700_000_100_000L
                        ),
                        itemUuid = itemUuid1,
                        blobId = blobId1
                    )
                )
            )
        )
        harness.syncRecordDao.upsertRecord(remoteDeletedPhoto.toEntity())

        val result = harness.seeder.seedFromLocalDatabase(selfDeviceId = selfDevice)

        // Newer remote goal survived unchanged.
        val mergedGoal = harness.syncRecordDao.getRecord(SyncEntityType.GOAL.name, goalUuid1)!!.toDomain()
        assertEquals(newerPeerHlc, mergedGoal.groups.getValue(SyncGroupNames.DEFINITION).hlc)
        val decodedDef = (
            SyncRecordMappers.decodeGoalDefinition(
                mergedGoal.groups.getValue(SyncGroupNames.DEFINITION).value
            ) as SyncDecodeResult.Ok
            ).value
        assertEquals("Newer remote title", decodedDef.title)
        assertEquals(7, decodedDef.targetCount)

        // Newer remote photo deletion survived and blob was NOT enqueued for upload.
        val mergedPhoto = harness.syncRecordDao.getRecord(SyncEntityType.ITEM_PHOTO.name, photoUuid1)!!.toDomain()
        assertFalse(SyncVisibility.isAlive(mergedPhoto))
        assertEquals(0, result.enqueuedPhotoUploadCount)
        assertNull(harness.syncBlobQueueDao.getByBlobId(blobId1))

        // Goal's bucket was untouched (no change on goal), while entry's bucket became dirty.
        val goalBucket = SyncBuckets.bucketFor(SyncEntityType.GOAL.name, goalUuid1)
        val entryBucket = SyncBuckets.bucketFor(SyncEntityType.ENTRY.name, entryUuid1)
        if (goalBucket != entryBucket) {
            assertNull(harness.syncBucketStateDao.getBucket(goalBucket))
        }
        assertEquals(true, harness.syncBucketStateDao.getBucket(entryBucket)?.dirty)
    }

    @Test
    fun seedFromLocalDatabase_mergeAdoptsRemoteSavedPlaceByPlaceKeyAndSkipsDeletedRemote() = runTest {
        val harness = Harness()

        // Remote vault has an active OSM place AND a deleted labeled place.
        val remoteOsmPlace = SavedPlaceEntity(
            uuid = placeUuidRemote,
            label = "Blue Bottle Coffee",
            latitude = 37.7765,
            longitude = -122.4232,
            osmType = OsmElementType.NODE.name,
            osmId = 987654L,
            createdAt = 1_700_000_100_000L,
            updatedAt = 1_700_000_200_000L
        )
        val remoteHlc = Hlc(1_700_000_200_000L, 0L, peerDevice).encode()
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.SAVED_PLACE.name,
                entityKey = placeUuidRemote,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        remoteHlc,
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        remoteHlc,
                        SyncRecordMappers.encodeSavedPlaceFields(remoteOsmPlace)
                    )
                )
            ).toEntity()
        )
        val deletedRemotePlace = SavedPlaceEntity(
            uuid = placeUuidDeleted,
            label = "Corner Deli",
            latitude = 37.78,
            longitude = -122.41,
            createdAt = 1_700_000_100_000L,
            updatedAt = 1_700_000_900_000L
        )
        val deletedHlc = Hlc(1_700_000_900_000L, 0L, peerDevice).encode()
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.SAVED_PLACE.name,
                entityKey = placeUuidDeleted,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        deletedHlc,
                        SyncRecordMappers.encodeLifecycle(true)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        remoteHlc,
                        SyncRecordMappers.encodeSavedPlaceFields(deletedRemotePlace)
                    )
                )
            ).toEntity()
        )

        // Local device has the same OSM place under a different UUID with a NEWER updatedAt,
        // plus a local "Corner Deli" that matches the DELETED remote place.
        harness.savedPlaceDao.insertSavedPlace(
            SavedPlaceEntity(
                uuid = placeUuidLocal,
                label = "Blue Bottle (Local Rename)",
                latitude = 37.7765,
                longitude = -122.4232,
                osmType = OsmElementType.NODE.name,
                osmId = 987654L,
                createdAt = 1_700_000_050_000L,
                updatedAt = 1_700_000_500_000L
            )
        )
        val localDeliUuid = "dddddddd-dddd-4ddd-8ddd-ddddddddddd4"
        harness.savedPlaceDao.insertSavedPlace(
            SavedPlaceEntity(
                uuid = localDeliUuid,
                label = "  corner deli  ",
                latitude = 37.78,
                longitude = -122.41,
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_300_000L
            )
        )

        val result = harness.seeder.seedFromLocalDatabase(
            selfDeviceId = selfDevice,
            adoptRemoteSavedPlaceKeys = true
        )

        assertEquals(1, result.adoptedSavedPlaceCount)
        // Local OSM UUID was NOT created in sync_records; remote UUID absorbed the newer rename.
        assertNull(harness.syncRecordDao.getRecord(SyncEntityType.SAVED_PLACE.name, placeUuidLocal))
        assertNotNull(harness.syncRecordDao.getRecord(SyncEntityType.SAVED_PLACE.name, placeUuidRemote))
        // Local deli kept its own UUID because the remote matching place was deleted.
        assertNotNull(harness.syncRecordDao.getRecord(SyncEntityType.SAVED_PLACE.name, localDeliUuid))

        harness.projector.reprojectAllFromScratch()
        val projected = harness.savedPlaceDao.getAllSavedPlaces()
        assertEquals(2, projected.size)
        val osmProjected = projected.first { it.uuid == placeUuidRemote }
        assertEquals("Blue Bottle (Local Rename)", osmProjected.label)
        val deliProjected = projected.first { it.uuid == localDeliUuid }
        assertEquals("  corner deli  ", deliProjected.label)
    }

    @Test
    fun seedFromLocalDatabase_skipsUploadWhenBlobAlreadyExistsOnAliveRemotePhoto() = runTest {
        val harness = Harness()

        // Remote vault already has an alive ITEM_PHOTO referencing blobId1.
        val remoteHlc = Hlc(1_700_000_200_000L, 0L, peerDevice).encode()
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.ITEM_PHOTO.name,
                entityKey = photoUuid2,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        remoteHlc,
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        remoteHlc,
                        SyncRecordMappers.encodeItemPhotoFields(
                            photo = ItemPhotoEntity(
                                uuid = photoUuid2,
                                itemId = 1L,
                                fileName = null,
                                blobId = blobId1,
                                position = 0,
                                createdAt = 1_700_000_200_000L
                            ),
                            itemUuid = itemUuid2,
                            blobId = blobId1
                        )
                    )
                )
            ).toEntity()
        )

        val entryId = harness.entryDao.insertEntry(
            EntryEntity(
                uuid = entryUuid1,
                slot = EntrySlot.AFTERNOON_SNACK.name,
                consumedAt = 1_700_000_100_000L,
                localDate = "2026-06-15",
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_100_000L
            )
        )
        val itemId = harness.entryDao.insertItem(
            ItemEntity(
                uuid = itemUuid1,
                entryId = entryId,
                description = "Apple",
                position = 0,
                createdAt = 1_700_000_100_000L,
                updatedAt = 1_700_000_100_000L
            )
        )
        harness.entryDao.insertPhotos(
            listOf(
                ItemPhotoEntity(
                    uuid = photoUuid1,
                    itemId = itemId,
                    fileName = "local_same_blob.enc",
                    blobId = blobId1,
                    position = 0,
                    createdAt = 1_700_000_100_000L
                ),
                ItemPhotoEntity(
                    uuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc9",
                    itemId = itemId,
                    fileName = "local_only_blob.enc",
                    blobId = blobId2,
                    position = 1,
                    createdAt = 1_700_000_100_000L
                )
            )
        )

        val result = harness.seeder.seedFromLocalDatabase(selfDeviceId = selfDevice)

        assertEquals(1, result.enqueuedPhotoUploadCount)
        assertNull(harness.syncBlobQueueDao.getByBlobId(blobId1))
        assertEquals(SyncBlobDirections.UPLOAD, harness.syncBlobQueueDao.getByBlobId(blobId2)?.direction)
    }

    @Test
    fun seedAndProjectImport_mergesProjectsEnqueuesPhotosAndPreservesNewerVaultState() = runTest {
        val harness = Harness(wallMs = 1_700_000_000_000L, syncEnabled = true)

        // Pre-populate vault with:
        // 1) A newer deletion of goalUuid1
        // 2) An existing entry in 2026-06-20 LUNCH (entryUuid1) so an imported entry in the same slot merges
        // 3) An existing saved place (placeUuidRemote) that matches an imported saved place by PlaceKey
        val vaultHlc = Hlc(1_700_002_000_000L, 0L, peerDevice).encode()
        val deletedGoalEntity = GoalEntity(
            uuid = goalUuid1,
            title = "Deleted goal",
            category = GoalCategory.PREPARATION.name,
            operator = GoalOperator.AT_LEAST.name,
            targetCount = 3,
            targetUnit = GoalTargetUnit.ENTRIES.name,
            period = GoalPeriod.WEEKLY.name,
            startDate = "2026-06-01",
            status = GoalStatus.ACTIVE.name,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_002_000_000L
        )
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.GOAL.name,
                entityKey = goalUuid1,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeLifecycle(true)
                    ),
                    SyncGroupNames.DEFINITION to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeGoalDefinition(deletedGoalEntity)
                    ),
                    SyncGroupNames.STATE to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeGoalState(deletedGoalEntity)
                    )
                )
            ).toEntity()
        )
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.ENTRY.name,
                entityKey = entryUuid1,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.HEADER to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeEntryHeader(
                            EntryEntity(
                                uuid = entryUuid1,
                                slot = EntrySlot.LUNCH.name,
                                consumedAt = 1_700_001_000_000L,
                                localDate = "2026-06-20",
                                createdAt = 1_700_001_000_000L,
                                updatedAt = 1_700_002_000_000L
                            )
                        )
                    )
                )
            ).toEntity()
        )
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.ITEM.name,
                entityKey = itemUuid1,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeItemFields(
                            ItemEntity(
                                uuid = itemUuid1,
                                entryId = 0L,
                                description = "Existing soup",
                                position = 0,
                                createdAt = 1_700_001_000_000L,
                                updatedAt = 1_700_002_000_000L
                            ),
                            entryUuid = entryUuid1
                        )
                    )
                )
            ).toEntity()
        )
        harness.syncRecordDao.upsertRecord(
            SyncRecord(
                entityType = SyncEntityType.SAVED_PLACE.name,
                entityKey = placeUuidRemote,
                groups = mapOf(
                    SyncGroupNames.LIFECYCLE to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeLifecycle(false)
                    ),
                    SyncGroupNames.FIELDS to SyncGroupRegister(
                        vaultHlc,
                        SyncRecordMappers.encodeSavedPlaceFields(
                            SavedPlaceEntity(
                                uuid = placeUuidRemote,
                                label = "Tartine Bakery",
                                latitude = 37.7614,
                                longitude = -122.4241,
                                createdAt = 1_700_000_000_000L,
                                updatedAt = 1_700_002_000_000L
                            )
                        )
                    )
                )
            ).toEntity()
        )
        harness.projector.reprojectAllFromScratch()

        // Import a .morsel batch containing:
        // - an older copy of the deleted goal (must NOT resurrect)
        // - an entry in the same 2026-06-20 LUNCH slot with a new item + photo (must combine and queue photo UPLOAD)
        // - a saved place matching "Tartine Bakery" with a different UUID and older updatedAt (must adopt, not duplicate)
        val batch = SyncImportBatch(
            entries = listOf(
                ImportedEntry(
                    entry = EntryEntity(
                        uuid = entryUuid2,
                        slot = EntrySlot.LUNCH.name,
                        consumedAt = 1_700_001_500_000L,
                        localDate = "2026-06-20",
                        createdAt = 1_700_001_500_000L,
                        updatedAt = 1_700_001_500_000L
                    ),
                    items = listOf(
                        ImportedItem(
                            item = ItemEntity(
                                uuid = itemUuid2,
                                entryId = 0L,
                                description = "Imported sourdough",
                                position = 0,
                                createdAt = 1_700_001_500_000L,
                                updatedAt = 1_700_001_500_000L
                            ),
                            photos = listOf(
                                ItemPhotoEntity(
                                    uuid = photoUuid1,
                                    itemId = 0L,
                                    fileName = "imported_bread.enc",
                                    blobId = null,
                                    position = 0,
                                    createdAt = 1_700_001_500_000L
                                )
                            )
                        )
                    )
                )
            ),
            savedPlaces = listOf(
                SavedPlaceEntity(
                    uuid = placeUuidLocal,
                    label = "tartine bakery",
                    latitude = 37.7614,
                    longitude = -122.4241,
                    createdAt = 1_700_000_000_000L,
                    updatedAt = 1_700_001_000_000L
                )
            ),
            goals = listOf(
                deletedGoalEntity.copy(title = "Resurrected?", updatedAt = 1_700_001_000_000L)
            )
        )

        val result = harness.seeder.seedAndProjectImport(
            batch = batch,
            selfDeviceId = selfDevice,
            photoBlobIdResolver = { blobId1 }
        )

        assertEquals(5, result.seededRecordCount)
        assertEquals(3, result.changedRecordCount) // entry2, item2, photo1 (goal & place lost to newer vault HLC)
        assertEquals(1, result.adoptedSavedPlaceCount)
        assertEquals(1, result.enqueuedPhotoUploadCount)

        // Deleted goal stayed deleted in Room.
        assertTrue(harness.goalDao.getAllGoals().isEmpty())

        // Saved place deduplicated onto remote UUID with newer vault label preserved.
        val places = harness.savedPlaceDao.getAllSavedPlaces()
        assertEquals(1, places.size)
        assertEquals(placeUuidRemote, places.single().uuid)
        assertEquals("Tartine Bakery", places.single().label)

        // Same-slot entries combined into one canonical Room entry containing both items and the imported photo.
        val entries = harness.entryDao.getAllEntriesWithItemsAndPhotos()
        assertEquals(1, entries.size)
        val combinedItems = entries.single().items
        assertEquals(listOf("Existing soup", "Imported sourdough"), combinedItems.map { it.item.description })
        val importedPhoto = harness.entryDao.getPhotoByUuid(photoUuid1)
        assertNotNull(importedPhoto)
        assertEquals("imported_bread.enc", importedPhoto!!.fileName)
        assertEquals(blobId1, importedPhoto.blobId)
        assertEquals(SyncBlobDirections.UPLOAD, harness.syncBlobQueueDao.getByBlobId(blobId1)?.direction)
    }

    @Test
    fun seedAndProjectImport_isNoOpWhenSyncDisabled() = runTest {
        val harness = Harness(syncEnabled = false)

        val result = harness.seeder.seedAndProjectImport(
            batch = SyncImportBatch(
                goals = listOf(
                    GoalEntity(
                        uuid = goalUuid1,
                        title = "Cook",
                        category = GoalCategory.PREPARATION.name,
                        operator = GoalOperator.AT_LEAST.name,
                        targetCount = 5,
                        targetUnit = GoalTargetUnit.ENTRIES.name,
                        period = GoalPeriod.WEEKLY.name,
                        startDate = "2026-06-01",
                        status = GoalStatus.ACTIVE.name,
                        createdAt = 1_700_000_000_000L,
                        updatedAt = 1_700_000_000_000L
                    )
                )
            ),
            selfDeviceId = selfDevice
        )

        assertEquals(SyncSeedResult.EMPTY, result)
        assertTrue(harness.syncRecordDao.getAllRecords().isEmpty())
        assertTrue(harness.syncBlobQueueDao.getAll().isEmpty())
        assertTrue(harness.syncBucketStateDao.getDirtyBuckets().isEmpty())
    }
}
