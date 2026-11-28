package fyi.morsel.data.sync

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.SavedPlaceRepository
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalTargetUnit
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPullerTest {

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val vaultKey = ByteArray(32) { (it * 7 + 3).toByte() }
    private val deviceA = "11111111-1111-4111-8111-111111111111"
    private val deviceB = "22222222-2222-4222-8222-222222222222"
    private val deviceC = "33333333-3333-4333-8333-333333333333"

    private class SyncNode(val deviceId: String, val displayName: String, initialWallMs: Long = 1_750_000_000_000L) {
        var nowMs: Long = initialWallMs
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }

        val entryDao = FakeEntryDao()
        val savedPlaceDao = FakeSavedPlaceDao()
        val plannedEntryDao = FakePlannedEntryDao()
        val goalDao = FakeGoalDao()
        val mealBalanceDao = FakeMealBalanceDao()

        val syncRecordDao = FakeSyncRecordDao()
        val syncBucketStateDao = FakeSyncBucketStateDao()
        val syncOwnSegmentDao = FakeSyncOwnSegmentDao()
        val syncLocalStateDao = FakeSyncLocalStateDao()
        val syncPeerDao = FakeSyncPeerDao()
        val syncBlobQueueDao = FakeSyncBlobQueueDao()
        val txRunner = RecordingTransactionRunner()

        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
        val writer = SyncRecordWriter(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            hlcClock = hlcClock,
            isSyncEnabled = { true },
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
        val publisher = SyncPublisher(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncOwnSegmentDao = syncOwnSegmentDao,
            syncLocalStateDao = syncLocalStateDao,
            syncPeerDao = syncPeerDao,
            transactionRunner = txRunner,
            clock = clock
        )

        val removedPhotoFiles = ArrayList<String>()
        var projectedCallbacks = 0
        val tornReadTracker = SyncTornReadTracker()
        val puller = SyncPuller(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncPeerDao = syncPeerDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = hlcClock,
            projector = projector,
            transactionRunner = txRunner,
            clock = clock,
            tornReadTracker = tornReadTracker,
            onPhotoFilesRemoved = { removedPhotoFiles += it },
            onDataProjected = { projectedCallbacks += 1 }
        )

        val entryRepo = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            plannedEntryDao = plannedEntryDao,
            syncRecordWriter = writer
        )
        val savedPlaceRepo = SavedPlaceRepository(
            savedPlaceDao = savedPlaceDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )
        val plannedRepo = PlannedEntryRepository(
            plannedEntryDao = plannedEntryDao,
            entryRepository = entryRepo,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )
        val goalRepo = GoalRepository(
            goalDao = goalDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer
        )
        val overrideRepo = MealBalanceOverrideRepository(
            mealBalanceDao = mealBalanceDao,
            transactionRunner = txRunner,
            clock = clock,
            syncRecordWriter = writer,
            itemUuidById = { entryDao.getItemById(it)?.uuid },
            plannedItemUuidById = { plannedEntryDao.getPlannedEntryItemById(it)?.uuid }
        )

        suspend fun pull(
            storage: SyncStorage,
            keys: SyncVaultKeys,
            maxSupportedSchemaVersion: Int = SyncDeviceManifest.CURRENT_SCHEMA_VERSION
        ): SyncPullResult = puller.pull(
            storage = storage,
            keys = keys,
            selfDeviceId = deviceId,
            maxSupportedSchemaVersion = maxSupportedSchemaVersion
        )

        suspend fun publish(
            storage: SyncStorage,
            keys: SyncVaultKeys,
            status: SyncDeviceStatus = SyncDeviceStatus.ACTIVE,
            removedDevices: List<String> = emptyList(),
            forceManifestPublish: Boolean = false
        ): SyncPublishResult = publisher.publish(
            storage = storage,
            keys = keys,
            deviceId = deviceId,
            displayName = displayName,
            status = status,
            removedDevices = removedDevices,
            forceManifestPublish = forceManifestPublish
        )

        suspend fun canonicalBuckets(): Map<String, ByteArray> = syncRecordDao.getAllRecords()
            .map { it.toDomain() }
            .groupBy { it.bucket }
            .mapValues { (bucket, records) -> SyncBucketSegment(bucket, records).toCanonicalBytes() }
            .toSortedMap()

        suspend fun projectedSnapshot(): String {
            val entries = entryDao.getAllEntriesWithItemsAndPhotos()
                .sortedBy { it.entry.uuid }
                .joinToString(";") { e ->
                    val items = e.items.sortedBy { it.item.position }.joinToString(",") { i ->
                        "${i.item.uuid}:${i.item.position}:${i.item.description}:${i.photos.map { it.uuid }}"
                    }
                    "${e.entry.uuid}|${e.entry.localDate}|${e.entry.slot}|${e.entry.locationLabel}|[$items]"
                }
            val places = savedPlaceDao.getAllSavedPlaces()
                .sortedBy { it.uuid }
                .joinToString(";") { "${it.uuid}|${it.label}" }
            val plans = plannedEntryDao.getAllPlannedEntries()
                .sortedBy { it.plannedEntry.uuid }
                .joinToString(";") { p ->
                    val items = p.items.sortedBy { it.position }.joinToString(",") { "${it.uuid}:${it.description}" }
                    "${p.plannedEntry.uuid}|${p.plannedEntry.plannedDate}|${p.plannedEntry.slot}|" +
                        "${p.plannedEntry.status}|[$items]"
                }
            val goals = goalDao.getAllGoals()
                .sortedBy { it.uuid }
                .joinToString(";") { "${it.uuid}|${it.title}|${it.status}|${it.pinnedToHome}" }
            val phrases = mealBalanceDao.getAllPhraseOverrides()
                .sortedBy { it.normalizedPhrase }
                .joinToString(";") { "${it.normalizedPhrase}|${it.displayPhrase}|${it.categoriesCsv}" }
            return "E=$entries\nP=$places\nPL=$plans\nG=$goals\nPH=$phrases"
        }
    }

    @Test
    fun threeInstances_convergeByteForByteUnderRandomSchedules() = runTest {
        val storage = InMemorySyncStorage()
        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Three devices with deliberately skewed wall clocks to exercise HLC ordering across peers.
            val nodes = listOf(
                SyncNode(deviceA, "Pixel 10", initialWallMs = 1_750_000_000_000L),
                SyncNode(deviceB, "Pixel Tablet", initialWallMs = 1_750_000_120_000L),
                SyncNode(deviceC, "Fold", initialWallMs = 1_749_999_900_000L)
            )
            val rng = Random(20260303)
            val slots = listOf(EntrySlot.BREAKFAST, EntrySlot.LUNCH, EntrySlot.DINNER)
            val dates = listOf(
                LocalDate.of(2026, 7, 1),
                LocalDate.of(2026, 7, 2),
                LocalDate.of(2026, 7, 3)
            )
            val foods = listOf("Oatmeal", "Ramen", "Salad", "Tacos", "Espresso", "Sourdough")

            repeat(75) { step ->
                val node = nodes[rng.nextInt(nodes.size)]
                node.nowMs += rng.nextLong(500L, 5_000L)

                when (rng.nextInt(10)) {
                    0, 1 -> {
                        val date = dates[rng.nextInt(dates.size)]
                        val slot = slots[rng.nextInt(slots.size)]
                        val consumedAt = date.atTime(12, 0).toInstant(ZoneOffset.UTC).plusMillis(step * 1_000L)
                        node.entryRepo.createEntry(
                            slot = slot,
                            consumedAt = consumedAt,
                            items = listOf(
                                NewItemInput(
                                    type = ItemType.FOOD,
                                    description = "${foods[rng.nextInt(foods.size)]} #$step"
                                )
                            )
                        )
                    }

                    2 -> {
                        val existing = node.entryDao.getAllEntriesWithItemsAndPhotos()
                        if (existing.isNotEmpty()) {
                            val chosen = existing[rng.nextInt(existing.size)]
                            if (rng.nextBoolean()) {
                                node.entryRepo.appendItemToEntry(
                                    chosen.entry.id,
                                    NewItemInput(type = ItemType.DRINK, description = "Drink #$step")
                                )
                            } else {
                                node.entryRepo.deleteEntry(chosen.entry.id)
                            }
                        }
                    }

                    3 -> {
                        node.savedPlaceRepo.savePlace(
                            label = "Place ${rng.nextInt(4)}",
                            latitude = 37.77 + rng.nextInt(3) * 0.01,
                            longitude = -122.41
                        )
                    }

                    4 -> {
                        val date = dates[rng.nextInt(dates.size)]
                        val slot = slots[rng.nextInt(slots.size)]
                        node.plannedRepo.createPlannedEntries(
                            dates = listOf(date),
                            slot = slot,
                            items = listOf(
                                PlannedItemInput(
                                    type = ItemType.FOOD,
                                    description = "${foods[rng.nextInt(foods.size)]} plan $step"
                                )
                            )
                        )
                    }

                    5 -> {
                        val plans = node.plannedEntryDao.getAllPlannedEntries()
                        if (plans.isNotEmpty()) {
                            val p = plans[rng.nextInt(plans.size)].plannedEntry
                            if (rng.nextBoolean()) {
                                node.plannedRepo.skipPlannedEntry(p.id)
                            } else {
                                node.plannedRepo.unskipPlannedEntry(p.id)
                            }
                        }
                    }

                    6 -> {
                        val goals = node.goalDao.getAllGoals()
                        if (goals.isEmpty() || rng.nextBoolean()) {
                            node.goalRepo.createGoal(
                                GoalInput(
                                    title = "Goal $step",
                                    category = GoalCategory.PREPARATION,
                                    operator = GoalOperator.AT_LEAST,
                                    targetCount = 3,
                                    targetUnit = GoalTargetUnit.ENTRIES,
                                    period = GoalPeriod.WEEKLY,
                                    preparations = setOf(Preparation.HOMEMADE),
                                    startDate = LocalDate.of(2026, 7, 1)
                                )
                            )
                        } else {
                            val g = goals[rng.nextInt(goals.size)]
                            node.goalRepo.setPinned(g.id, !g.pinnedToHome)
                        }
                    }

                    7 -> {
                        node.overrideRepo.savePhraseOverride(
                            phrase = foods[rng.nextInt(foods.size)],
                            categories = listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.VEGETABLES)
                        )
                    }

                    8 -> {
                        val pullRes = node.pull(storage, keys)
                        assertTrue(
                            "Unexpected integrity errors: ${pullRes.integrityErrors}",
                            pullRes.integrityErrors.isEmpty()
                        )
                        assertTrue(
                            "Unexpected rollbacks: ${pullRes.rollbackWarnings}",
                            pullRes.rollbackWarnings.isEmpty()
                        )
                    }

                    9 -> {
                        node.publish(storage, keys)
                    }
                }
            }

            // Quiescence rounds: pull + publish until all three instances have converged and published coveredManifests.
            repeat(3) {
                for (node in nodes) {
                    val pullRes = node.pull(storage, keys)
                    assertTrue(pullRes.allActivePeersFullyMerged)
                    node.publish(storage, keys, forceManifestPublish = pullRes.coveredManifestsChanged)
                }
            }

            // 1. Byte-identical canonical buckets across all three replicas!
            val bucketsA = nodes[0].canonicalBuckets()
            val bucketsB = nodes[1].canonicalBuckets()
            val bucketsC = nodes[2].canonicalBuckets()
            assertTrue("Expected non-empty synced buckets", bucketsA.isNotEmpty())
            assertEquals(bucketsA.keys, bucketsB.keys)
            assertEquals(bucketsA.keys, bucketsC.keys)
            for (bucket in bucketsA.keys) {
                assertEquals(
                    "Bucket $bucket mismatch A vs B",
                    SyncBuckets.contentHash(bucketsA.getValue(bucket)),
                    SyncBuckets.contentHash(bucketsB.getValue(bucket))
                )
                assertEquals(
                    "Bucket $bucket mismatch A vs C",
                    SyncBuckets.contentHash(bucketsA.getValue(bucket)),
                    SyncBuckets.contentHash(bucketsC.getValue(bucket))
                )
            }

            // 2. Identical projected Room tables across all three replicas, and equal to from-scratch re-projection!
            val snapA = nodes[0].projectedSnapshot()
            val snapB = nodes[1].projectedSnapshot()
            val snapC = nodes[2].projectedSnapshot()
            assertEquals(snapA, snapB)
            assertEquals(snapA, snapC)
            for (node in nodes) {
                val before = node.projectedSnapshot()
                node.projector.reprojectAllFromScratch()
                assertEquals("Projection invariant violated on ${node.displayName}", before, node.projectedSnapshot())
            }

            // 3. coveredManifests on every node's latest published manifest covers both peers!
            for (node in nodes) {
                val peerSeqs = node.syncPeerDao.getAllPeers().associate { it.deviceId to it.mergedManifestSeq }
                assertEquals(2, peerSeqs.size)
                assertTrue(peerSeqs.values.all { it >= 1L })
            }

            // 4. Subsequent pull cycle downloads ZERO manifests and ZERO segments (ETag & unchanged-bucket skipping)!
            storage.clearRecordedOperations()
            for (node in nodes) {
                val idlePull = node.pull(storage, keys)
                assertEquals(0, idlePull.downloadedManifestCount)
                assertEquals(2, idlePull.skippedManifestCount)
                assertEquals(0, idlePull.downloadedSegmentCount)
            }
            assertEquals(0, storage.operationCount(InMemorySyncStorage.Operation.GET))
        }
    }

    @Test
    fun pull_rejectsManifestAuthorshipMismatchAndIgnoresRollbackAndHiddenFiles() = runTest {
        val storage = InMemorySyncStorage()
        val nodeA = SyncNode(deviceA, "Device A")
        val nodeB = SyncNode(deviceB, "Device B")

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Seed hidden & unrelated files in devices/ that MUST be ignored.
            val devicesDir = SyncStoragePaths.devicesCollection(vaultId)
            storage.putRaw("$devicesDir/.DS_Store", "junk".toByteArray())
            storage.putRaw("$devicesDir/temp.mdev.tmp", "junk".toByteArray())
            storage.putRaw("$devicesDir/notes.txt", "junk".toByteArray())

            // Craft a forged manifest claiming deviceB's UUID stored under deviceC's deviceHash filename!
            val hashC = keys.computeDeviceHash(deviceC)
            val forgedManifest = SyncDeviceManifest(
                deviceId = deviceB,
                displayName = "Forged",
                manifestSeq = 1L,
                publishedAtMs = nodeB.nowMs
            )
            val (forgedCipher, _) = MsyncContainerCodec.encryptBytes(
                keys = keys,
                fileType = SyncFileType.MANIFEST,
                relativePath = SyncStoragePaths.vaultRelativeManifestPath(hashC),
                plaintext = SyncWireCompression.gzip(forgedManifest.toCanonicalBytes())
            )
            storage.put(SyncStoragePaths.deviceManifestPath(vaultId, hashC), forgedCipher)

            val forgedPull = nodeA.pull(storage, keys)
            assertEquals(1, forgedPull.integrityErrors.size)
            assertNull(nodeA.syncPeerDao.getPeer(deviceB))
            storage.delete(SyncStoragePaths.deviceManifestPath(vaultId, hashC))

            // Legitimate publish from B at manifestSeq = 1, then seq = 2.
            val uuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
            nodeB.writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "V1", createdAt = 1L, updatedAt = 1L)
            )
            val pub1 = nodeB.publish(storage, keys)
            assertEquals(1L, pub1.manifestSeq)
            val hashB = keys.computeDeviceHash(deviceB)
            val manifest1Bytes = storage.rawBytes(SyncStoragePaths.deviceManifestPath(vaultId, hashB))!!

            nodeB.nowMs += 1_000L
            nodeB.writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "V2", createdAt = 1L, updatedAt = 2L)
            )
            val pub2 = nodeB.publish(storage, keys)
            assertEquals(2L, pub2.manifestSeq)

            // Node A pulls seq = 2 cleanly.
            val pull2 = nodeA.pull(storage, keys)
            assertTrue(pull2.allActivePeersFullyMerged)
            assertEquals(2L, nodeA.syncPeerDao.getPeer(deviceB)?.maxManifestSeq)
            assertEquals("V2", nodeA.savedPlaceDao.getSavedPlaceByUuid(uuid1)?.label)

            // Malicious server rolls B's manifest back to seq = 1!
            storage.put(SyncStoragePaths.deviceManifestPath(vaultId, hashB), manifest1Bytes)
            val rollbackPull = nodeA.pull(storage, keys)
            assertEquals(1, rollbackPull.rollbackWarnings.size)
            assertEquals(2L, nodeA.syncPeerDao.getPeer(deviceB)?.maxManifestSeq)
            assertEquals("V2", nodeA.savedPlaceDao.getSavedPlaceByUuid(uuid1)?.label)
        }
    }

    @Test
    fun pull_segmentIntegrityFailureFailsClosedWhileTransient404AndShortReadRecover() = runTest {
        val storage = InMemorySyncStorage()
        val nodeA = SyncNode(deviceA, "Device A")
        val nodeB = SyncNode(deviceB, "Device B")
        val uuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
        val bucket1 = SyncBuckets.bucketFor(SyncEntityType.SAVED_PLACE.name, uuid1)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            nodeB.writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "Cafe", createdAt = 1L, updatedAt = 1L)
            )
            val pub = nodeB.publish(storage, keys)
            val hashB = keys.computeDeviceHash(deviceB)
            val segId = pub.manifest!!.buckets.getValue(bucket1).segmentId
            val segPath = SyncStoragePaths.segmentPath(vaultId, hashB, bucket1, segId)

            // 1. Transient 404 on segment -> transient error, NOT integrity error; mergedManifestSeq stays 0.
            storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.GET,
                relativePath = segPath,
                fault = InMemorySyncStorage.Fault.NotFound
            )
            val pull404 = nodeA.pull(storage, keys)
            assertEquals(1, pull404.transientErrors.size)
            assertTrue(pull404.integrityErrors.isEmpty())
            assertEquals(0L, nodeA.syncPeerDao.getPeer(deviceB)?.mergedManifestSeq)

            // 2. Truncated short read on segment -> transient error, NOT integrity error.
            storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.GET,
                relativePath = segPath,
                fault = InMemorySyncStorage.Fault.TruncatedRead(maxBytes = 40)
            )
            val pullShort = nodeA.pull(storage, keys)
            assertEquals(1, pullShort.transientErrors.size)
            assertTrue(pullShort.integrityErrors.isEmpty())
            assertEquals(0L, nodeA.syncPeerDao.getPeer(deviceB)?.mergedManifestSeq)

            // 3. Complete-length bit flip on segment -> INTEGRITY error, fails closed, local state untouched!
            storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.GET,
                relativePath = segPath,
                fault = InMemorySyncStorage.Fault.CorruptBytes { bytes ->
                    bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
                }
            )
            val pullCorrupt = nodeA.pull(storage, keys)
            assertEquals(1, pullCorrupt.integrityErrors.size)
            assertNull(nodeA.savedPlaceDao.getSavedPlaceByUuid(uuid1))
            assertEquals(0L, nodeA.syncPeerDao.getPeer(deviceB)?.mergedManifestSeq)

            // 4. Clean retry succeeds (manifest wasn't skipped by ETag because mergedManifestSeq < maxManifestSeq!).
            val pullOk = nodeA.pull(storage, keys)
            assertTrue(pullOk.allActivePeersFullyMerged)
            assertEquals("Cafe", nodeA.savedPlaceDao.getSavedPlaceByUuid(uuid1)?.label)
            assertEquals(1L, nodeA.syncPeerDao.getPeer(deviceB)?.mergedManifestSeq)
        }
    }

    @Test
    fun pull_manifestTornReadRetriesAndEscalatesAfterThreeAttemptsSpanningOneHour() = runTest {
        val storage = InMemorySyncStorage()
        val nodeA = SyncNode(deviceA, "Device A")
        val nodeB = SyncNode(deviceB, "Device B")

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            nodeB.publish(storage, keys)
            val hashB = keys.computeDeviceHash(deviceB)
            val manifestPath = SyncStoragePaths.deviceManifestPath(vaultId, hashB)

            // Persist a complete-length GCM-corrupted manifest (simulating torn write / corruption).
            storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.GET,
                relativePath = manifestPath,
                fault = InMemorySyncStorage.Fault.CorruptBytes { bytes ->
                    bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
                },
                times = 3
            )

            // Attempt 1 at T=0 -> transient retry.
            val p1 = nodeA.pull(storage, keys)
            assertEquals(1, p1.transientErrors.size)
            assertTrue(p1.integrityErrors.isEmpty())

            // Attempt 2 at T+30 min -> still transient retry.
            nodeA.nowMs += 30 * 60 * 1000L
            val p2 = nodeA.pull(storage, keys)
            assertEquals(1, p2.transientErrors.size)
            assertTrue(p2.integrityErrors.isEmpty())

            // Attempt 3 at T+60 min -> escalates to INTEGRITY error!
            nodeA.nowMs += 30 * 60 * 1000L
            val p3 = nodeA.pull(storage, keys)
            assertEquals(1, p3.integrityErrors.size)
            assertTrue(p3.transientErrors.isEmpty())
        }
    }

    @Test
    fun pull_enforcesRemovedDevicesAndMinWriterSchemaVersionAndPhotoQueues() = runTest {
        val storage = InMemorySyncStorage()
        val nodeA = SyncNode(deviceA, "Device A")
        val nodeB = SyncNode(deviceB, "Device B")
        val blobId = "c".repeat(64)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Node B creates an entry with a photo and publishes it, PLUS removes deviceA!
            val entryId = nodeB.entryRepo.createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = LocalDate.of(2026, 7, 5).atTime(8, 0).toInstant(ZoneOffset.UTC),
                items = listOf(NewItemInput(type = ItemType.DRINK, description = "Matcha"))
            )
            val entryWithItems = nodeB.entryDao.getEntryWithItemsAndPhotos(entryId)!!
            val itemEntity = entryWithItems.items.single().item
            val photoUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1"
            val photoEntity = ItemPhotoEntity(
                uuid = photoUuid,
                itemId = itemEntity.id,
                fileName = "matcha.enc",
                blobId = blobId,
                position = 0,
                createdAt = nodeB.nowMs
            )
            nodeB.entryDao.insertPhotos(listOf(photoEntity))
            nodeB.writer.captureItemPhoto(photoEntity, itemUuid = itemEntity.uuid)

            // Publish with minWriterSchemaVersion = 2 and deviceA in removedDevices!
            val hashB = keys.computeDeviceHash(deviceB)
            val pub = nodeB.publish(storage, keys, removedDevices = listOf(deviceA))
            val futureManifest = pub.manifest!!.copy(minWriterSchemaVersion = 2, manifestSeq = 2L)
            val (futureCipher, _) = MsyncContainerCodec.encryptBytes(
                keys = keys,
                fileType = SyncFileType.MANIFEST,
                relativePath = SyncStoragePaths.vaultRelativeManifestPath(hashB),
                plaintext = SyncWireCompression.gzip(futureManifest.toCanonicalBytes())
            )
            storage.put(SyncStoragePaths.deviceManifestPath(vaultId, hashB), futureCipher)

            val pullRes = nodeA.pull(storage, keys)
            assertTrue(pullRes.removedByPeer)
            assertTrue(pullRes.readOnlyRequired)
            assertTrue(nodeA.projectedCallbacks > 0)

            // Pending remote photo projected with fileName = null and enqueued for DOWNLOAD!
            val projectedPhoto = nodeA.entryDao.getPhotoByUuid(photoUuid)
            assertNotNull(projectedPhoto)
            assertNull(projectedPhoto!!.fileName)
            val downloadTask = nodeA.syncBlobQueueDao.getByBlobId(blobId)
            assertNotNull(downloadTask)
            assertEquals(SyncBlobDirections.DOWNLOAD, downloadTask!!.direction)
            assertEquals(SyncBlobStates.PENDING, downloadTask.state)

            // Simulate local photo file downloaded on A, then deleted on B -> pull reports removedPhotoFileNames!
            nodeA.entryDao.updatePhoto(projectedPhoto.copy(fileName = "local_matcha.enc"))
            nodeB.nowMs += 5_000L
            nodeB.writer.captureDeleteItemPhoto(photoUuid)
            // Bump B's local seq past 2 so manifestSeq = 3 is monotonic.
            nodeB.syncLocalStateDao.upsertState(nodeB.syncLocalStateDao.getState()!!.copy(nextManifestSeq = 3L))
            nodeB.publish(storage, keys)

            val deletePull = nodeA.pull(storage, keys)
            assertEquals(setOf("local_matcha.enc"), deletePull.removedPhotoFileNames)
            assertEquals(listOf("local_matcha.enc"), nodeA.removedPhotoFiles)
            assertNull(nodeA.entryDao.getPhotoByUuid(photoUuid))
        }
    }

    @Test
    fun pull_skipsUnchangedBucketsViaLocalContentHashAndPeerBuckets() = runTest {
        val storage = InMemorySyncStorage()
        val nodeA = SyncNode(deviceA, "Device A")
        val nodeB = SyncNode(deviceB, "Device B")
        val uuid1 = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            nodeA.writer.captureSavedPlace(
                SavedPlaceEntity(uuid = uuid1, label = "Shared", createdAt = 1L, updatedAt = 1L)
            )
            nodeA.publish(storage, keys)

            // B pulls from A and publishes the exact same converged bucket.
            nodeB.pull(storage, keys)
            nodeB.publish(storage, keys)

            // Now A pulls from B: A must download B's new manifest, see that B's bucket contentHash
            // equals A's local contentHash, and download ZERO segments!
            storage.clearRecordedOperations()
            val pullA = nodeA.pull(storage, keys)
            assertEquals(1, pullA.downloadedManifestCount)
            assertEquals(0, pullA.downloadedSegmentCount)
            assertEquals(1, pullA.skippedBucketCount)
            assertEquals(1L, nodeA.syncPeerDao.getPeer(deviceB)?.mergedManifestSeq)
        }
    }
}
