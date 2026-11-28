package fyi.morsel.data.sync

import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.FakeEntryDao
import fyi.morsel.data.FakePlannedEntryDao
import fyi.morsel.data.FakeSavedPlaceDao
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.RecordingTransactionRunner
import fyi.morsel.data.balance.FakeMealBalanceDao
import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.db.EntryEntity
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.photo.PhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.ProcessedPhoto
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncBlobTransferManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val vaultKey = ByteArray(32) { (it * 13 + 5).toByte() }
    private val deviceA = "11111111-1111-4111-8111-111111111111"
    private val deviceB = "22222222-2222-4222-8222-222222222222"

    /**
     * Simulates `AndroidPhotoProcessor` in JVM tests: requires JPEG SOI header (`FF D8 FF`), strips a
     * synthetic `"EXIF_GPS_SECRET"` marker if present, and derives a deterministic thumbnail payload.
     */
    private class ExifStrippingFakePhotoProcessor : PhotoProcessor {
        var processCalls: Int = 0

        override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto {
            processCalls += 1
            val raw = openStream()?.use { it.readBytes() } ?: throw IOException("Null stream")
            if (raw.size < 3 || raw[0] != 0xFF.toByte() || raw[1] != 0xD8.toByte() || raw[2] != 0xFF.toByte()) {
                throw IOException("Not a valid JPEG")
            }
            val marker = "EXIF_GPS_SECRET".toByteArray(Charsets.ISO_8859_1)
            val body = String(raw.copyOfRange(3, raw.size), Charsets.ISO_8859_1)
                .replace(String(marker, Charsets.ISO_8859_1), "")
            val full = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + body.toByteArray(Charsets.ISO_8859_1)
            val thumb = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
                ("THUMB:" + body.take(32)).toByteArray(Charsets.ISO_8859_1)
            return ProcessedPhoto(fullJpeg = full, thumbnailJpeg = thumb)
        }
    }

    private inner class PhotoDevice(
        val name: String,
        val deviceId: String,
        initialWallMs: Long = 1_750_000_000_000L,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) {
        var nowMs = initialWallMs
        var metered = false
        val clock: Clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }

        val rootDir = File(tempFolder.root, name).apply { mkdirs() }
        val photosDir = File(rootDir, PhotoStore.PHOTOS_DIR_NAME)
        val photoProcessor = ExifStrippingFakePhotoProcessor()
        val photoCipher = TinkStreamingPhotoCipher(
            WrappedPhotoKeysetSource(
                WrappedKeyFile(
                    file = lazyOf(File(rootDir, WrappedPhotoKeysetSource.KEYSET_FILE_NAME)),
                    domain = WrappedPhotoKeysetSource.KEY_DOMAIN,
                    keks = InMemoryKeyEncryptionKeys()
                ),
                hasEncryptedPhotos = { false }
            )
        )
        val photoStore = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = photoCipher,
            photoProcessor = photoProcessor,
            ioDispatcher = ioDispatcher,
            clock = clock
        )

        val prefsStore = InMemorySyncPreferencesStore(SyncPreferences(enabled = true, wifiOnlyPhotos = true))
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
            isSyncEnabled = { prefsStore.preferences.value.enabled },
            selfDeviceIdProvider = { deviceId },
            syncBlobQueueDao = syncBlobQueueDao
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
        val puller = SyncPuller(
            syncRecordDao = syncRecordDao,
            syncBucketStateDao = syncBucketStateDao,
            syncPeerDao = syncPeerDao,
            syncBlobQueueDao = syncBlobQueueDao,
            hlcClock = hlcClock,
            projector = projector,
            transactionRunner = txRunner,
            clock = clock
        )
        val tornReadTracker = SyncTornReadTracker()
        val transferManager = SyncBlobTransferManager(
            syncBlobQueueDao = syncBlobQueueDao,
            entryDao = entryDao,
            photoStore = photoStore,
            preferencesStore = prefsStore,
            transactionRunner = txRunner,
            isNetworkMetered = { metered },
            tornReadTracker = tornReadTracker,
            clock = clock,
            ioDispatcher = ioDispatcher
        )

        fun entryRepo(keys: SyncVaultKeys): EntryRepository = EntryRepository(
            entryDao = entryDao,
            transactionRunner = txRunner,
            clock = clock,
            plannedEntryDao = plannedEntryDao,
            syncRecordWriter = writer,
            photoBlobIdResolver = { fileName -> transferManager.computeBlobId(fileName, keys) }
        )
    }

    @Test
    fun twoInstances_photoRoundTripStripsExifRegeneratesThumbnailAndLeavesNoPlaintextOnDisk() = runTest {
        val storage = InMemorySyncStorage()
        val devA = PhotoDevice("dev-a", deviceA)
        val devB = PhotoDevice("dev-b", deviceB)

        val secretImageText = "UNIQUE_MEAL_PHOTO_PLAINTEXT_PAYLOAD_987654321".repeat(40)
        val rawCameraBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
            ("EXIF_GPS_SECRET$secretImageText").toByteArray(Charsets.ISO_8859_1)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Device A imports raw JPEG (with EXIF_GPS_SECRET) into its encrypted PhotoStore & logs an entry.
            val fileNameA = devA.photoStore.importJpeg(rawCameraBytes.copyOf())
            devA.entryRepo(keys).createEntry(
                slot = EntrySlot.LUNCH,
                consumedAt = Instant.ofEpochMilli(devA.nowMs),
                items = listOf(
                    NewItemInput(
                        type = ItemType.FOOD,
                        description = "Ramen",
                        photoFileNames = listOf(fileNameA)
                    )
                )
            )
            val photoA = devA.entryDao.getAllPhotos().single()
            assertNotNull(photoA.blobId)
            val blobId = photoA.blobId!!

            // SyncRecordWriter automatically enqueued UPLOAD in sync_blob_queue!
            assertEquals(SyncBlobDirections.UPLOAD, devA.syncBlobQueueDao.getByBlobId(blobId)?.direction)

            // Publish metadata + run photo upload queue on A.
            devA.publisher.publish(storage, keys, deviceA, "Pixel 10")
            val uploadBatch = devA.transferManager.processQueue(storage, keys)
            assertEquals(1, uploadBatch.uploadedCount)
            assertEquals(SyncBlobStates.DONE, devA.syncBlobQueueDao.getByBlobId(blobId)?.state)

            // Remote blob ciphertext must NOT contain plaintext JPEG or EXIF!
            val remoteBlobPath = SyncStoragePaths.blobPath(vaultId, blobId)
            val remoteCipher = storage.rawBytes(remoteBlobPath)!!
            assertFalse(String(remoteCipher, Charsets.ISO_8859_1).contains("UNIQUE_MEAL_PHOTO_PLAINTEXT"))
            assertFalse(String(remoteCipher, Charsets.ISO_8859_1).contains("EXIF_GPS_SECRET"))

            // Device B pulls metadata -> photo row exists with fileName = null and DOWNLOAD queued!
            devB.puller.pull(storage, keys, deviceB)
            val pendingPhotoB = devB.entryDao.getPhotoByUuid(photoA.uuid)!!
            assertNull(pendingPhotoB.fileName)
            assertEquals(SyncBlobDirections.DOWNLOAD, devB.syncBlobQueueDao.getByBlobId(blobId)?.direction)

            // Device B runs photo download queue -> downloads, verifies HMAC, runs PhotoProcessor, regenerates thumb!
            val downloadBatch = devB.transferManager.processQueue(storage, keys)
            assertEquals(1, downloadBatch.downloadedCount)
            assertEquals(1, devB.photoProcessor.processCalls)
            assertEquals(SyncBlobStates.DONE, devB.syncBlobQueueDao.getByBlobId(blobId)?.state)

            val downloadedPhotoB = devB.entryDao.getPhotoByUuid(photoA.uuid)!!
            val fileNameB = downloadedPhotoB.fileName
            assertNotNull(fileNameB)

            // Verify Device B can decrypt both the EXIF-stripped full photo and regenerated thumbnail!
            val decryptedFullB = devB.photoStore.openDecryptedStream(fileNameB!!, thumbnail = false).use {
                it.readBytes()
            }
            val decryptedThumbB = devB.photoStore.openDecryptedStream(fileNameB, thumbnail = true).use {
                it.readBytes()
            }
            val expectedFull = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
                secretImageText.toByteArray(Charsets.ISO_8859_1)
            assertArrayEquals(expectedFull, decryptedFullB)
            assertTrue(String(decryptedThumbB, Charsets.ISO_8859_1).contains("THUMB:"))
            assertFalse(String(decryptedFullB, Charsets.ISO_8859_1).contains("EXIF_GPS_SECRET"))

            // Scan EVERY file on disk under both PhotoStore directories: ZERO plaintext JPEG or EXIF bytes!
            for (dir in listOf(devA.rootDir, devB.rootDir)) {
                val files = dir.walkTopDown().filter { it.isFile }.toList()
                assertTrue(files.isNotEmpty())
                for (file in files) {
                    val rawDisk = file.readBytes()
                    val asText = String(rawDisk, Charsets.ISO_8859_1)
                    assertFalse("Plaintext leaked in ${file.path}", asText.contains("UNIQUE_MEAL_PHOTO_PLAINTEXT"))
                    assertFalse("EXIF leaked in ${file.path}", asText.contains("EXIF_GPS_SECRET"))
                    assertFalse("Thumbnail plaintext leaked in ${file.path}", asText.contains("THUMB:"))
                }
            }
        }
    }

    @Test
    fun upload_headSkipMarksDoneWithoutUploadingWhenRemoteLengthMatches() = runTest {
        val storage = InMemorySyncStorage()
        val devA = PhotoDevice("dev-a", deviceA)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "SAMPLE_JPEG".repeat(10).toByteArray()

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val fileName = devA.photoStore.importJpeg(jpeg.copyOf())
            devA.entryRepo(keys).createEntry(
                slot = EntrySlot.BREAKFAST,
                consumedAt = Instant.ofEpochMilli(devA.nowMs),
                items = listOf(
                    NewItemInput(type = ItemType.FOOD, description = "Eggs", photoFileNames = listOf(fileName))
                )
            )
            val photo = devA.entryDao.getAllPhotos().single()
            val blobId = photo.blobId!!

            // First upload puts the blob on the server.
            assertEquals(1, devA.transferManager.processQueue(storage, keys).uploadedCount)

            // Re-queue the same blob as PENDING UPLOAD (simulating another device or re-seed uploading identical JPEG).
            devA.syncBlobQueueDao.upsert(
                SyncBlobQueueEntity(
                    blobId = blobId,
                    photoUuid = photo.uuid,
                    direction = SyncBlobDirections.UPLOAD,
                    state = SyncBlobStates.PENDING
                )
            )
            storage.clearRecordedOperations()

            val second = devA.transferManager.processQueue(storage, keys)
            assertEquals(0, second.uploadedCount)
            assertEquals(1, second.skippedUploadCount)
            assertEquals(SyncBlobStates.DONE, devA.syncBlobQueueDao.getByBlobId(blobId)?.state)
            assertEquals(1, storage.operationCount(InMemorySyncStorage.Operation.HEAD))
            assertEquals(0, storage.operationCount(InMemorySyncStorage.Operation.PUT_STREAM))
            assertEquals(0, storage.operationCount(InMemorySyncStorage.Operation.PUT))
        }
    }

    @Test
    fun backoff_followsExactSchedule30s2m10m1hCapAndRespectsNextRetryAt() = runTest {
        val storage = InMemorySyncStorage()
        val devA = PhotoDevice("dev-a", deviceA, initialWallMs = 1_750_000_000_000L)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "BACKOFF_TEST".toByteArray()

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val fileName = devA.photoStore.importJpeg(jpeg.copyOf())
            devA.entryRepo(keys).createEntry(
                slot = EntrySlot.DINNER,
                consumedAt = Instant.ofEpochMilli(devA.nowMs),
                items = listOf(
                    NewItemInput(type = ItemType.FOOD, description = "Pasta", photoFileNames = listOf(fileName))
                )
            )
            val blobId = devA.entryDao.getAllPhotos().single().blobId!!

            val expectedDelays = listOf(30_000L, 120_000L, 600_000L, 3_600_000L, 3_600_000L)
            for ((idx, expectedDelay) in expectedDelays.withIndex()) {
                storage.injectFault(
                    operation = InMemorySyncStorage.Operation.PUT_STREAM,
                    fault = InMemorySyncStorage.Fault.FailPut()
                )
                val before = devA.nowMs
                val res = devA.transferManager.processQueue(storage, keys)
                assertEquals(1, res.transientFailureCount)
                val row = devA.syncBlobQueueDao.getByBlobId(blobId)!!
                assertEquals(idx + 1, row.attemptCount)
                assertEquals(SyncBlobStates.PENDING, row.state)
                assertEquals(before + expectedDelay, row.nextRetryAt)

                // Before nextRetryAt, processQueue does NOT attempt it!
                devA.nowMs = before + expectedDelay - 1L
                assertEquals(SyncBlobBatchResult(), devA.transferManager.processQueue(storage, keys))

                // Advance to nextRetryAt for next attempt.
                devA.nowMs = before + expectedDelay
            }

            // Without fault, next attempt succeeds!
            assertEquals(1, devA.transferManager.processQueue(storage, keys).uploadedCount)
            assertEquals(SyncBlobStates.DONE, devA.syncBlobQueueDao.getByBlobId(blobId)?.state)
        }
    }

    @Test
    fun wifiOnlyAndConcurrencyCapAndOnDemandDownloadWorkAsSpecified() = runTest {
        val baseStorage = InMemorySyncStorage()
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val delayedStorage = object : SyncStorage by baseStorage {
            override suspend fun putStream(
                relativePath: String,
                contentLength: Long,
                openSource: () -> InputStream
            ): PutResult {
                val cur = inFlight.incrementAndGet()
                maxConcurrent.accumulateAndGet(cur, ::maxOf)
                delay(25)
                try {
                    return baseStorage.putStream(relativePath, contentLength, openSource)
                } finally {
                    inFlight.decrementAndGet()
                }
            }
        }
        val devA = PhotoDevice("dev-a", deviceA)
        val devB = PhotoDevice("dev-b", deviceB)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            // Create 5 distinct photos on A.
            val fileNames = (1..5).map { i ->
                val raw = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "PHOTO_$i".repeat(20).toByteArray()
                devA.photoStore.importJpeg(raw)
            }
            devA.entryRepo(keys).createEntry(
                slot = EntrySlot.LUNCH,
                consumedAt = Instant.ofEpochMilli(devA.nowMs),
                items = listOf(NewItemInput(type = ItemType.FOOD, description = "Spread", photoFileNames = fileNames))
            )

            // When metered + wifiOnlyPhotos = true, processQueue defers all 5 without touching storage!
            devA.metered = true
            val deferred = devA.transferManager.processQueue(delayedStorage, keys)
            assertEquals(5, deferred.deferredForWifiCount)
            assertEquals(0, baseStorage.operationCount(InMemorySyncStorage.Operation.PUT_STREAM))

            // Switch to unmetered -> uploads all 5 with concurrency strictly <= 2!
            devA.metered = false
            val uploaded = devA.transferManager.processQueue(delayedStorage, keys)
            assertEquals(5, uploaded.uploadedCount)
            assertTrue("Expected maxConcurrent <= 2, got ${maxConcurrent.get()}", maxConcurrent.get() <= 2)

            // Publish metadata to B; B is on metered network so processQueue defers,
            // while downloadPhotoNow(photoUuid) overrides Wi-Fi-only for that single photo!
            devA.publisher.publish(baseStorage, keys, deviceA, "Pixel 10")
            devB.puller.pull(baseStorage, keys, deviceB)
            devB.metered = true
            assertEquals(5, devB.transferManager.processQueue(baseStorage, keys).deferredForWifiCount)

            val firstPhotoUuid = devB.entryDao.getAllPhotos().first().uuid
            val single = devB.transferManager.downloadPhotoNow(baseStorage, keys, firstPhotoUuid)
            assertTrue("Expected Downloaded, got $single", single is SinglePhotoDownloadResult.Downloaded)
            assertNotNull(devB.entryDao.getPhotoByUuid(firstPhotoUuid)?.fileName)
        }
    }

    @Test
    fun download_rejectsBlobIdHmacMismatchEscalatesTornReadsAndReports404Unavailable() = runTest {
        val storage = InMemorySyncStorage()
        val devB = PhotoDevice("dev-b", deviceB, initialWallMs = 1_750_000_000_000L)

        SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
            val entryId = devB.entryDao.insertEntry(
                EntryEntity(
                    uuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                    slot = EntrySlot.LUNCH.name,
                    consumedAt = devB.nowMs,
                    localDate = "2026-07-10",
                    createdAt = devB.nowMs,
                    updatedAt = devB.nowMs
                )
            )
            val itemId = devB.entryDao.insertItem(
                ItemEntity(
                    uuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
                    entryId = entryId,
                    description = "Soup",
                    position = 0,
                    createdAt = devB.nowMs,
                    updatedAt = devB.nowMs
                )
            )

            // Case 1: Missing blob (404) -> downloadPhotoNow returns Unavailable.
            val missingBlobId = "a".repeat(64)
            val missingPhotoUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1"
            devB.entryDao.insertPhotos(
                listOf(
                    ItemPhotoEntity(
                        uuid = missingPhotoUuid,
                        itemId = itemId,
                        fileName = null,
                        blobId = missingBlobId,
                        position = 0,
                        createdAt = devB.nowMs
                    )
                )
            )
            assertEquals(
                SinglePhotoDownloadResult.Unavailable,
                devB.transferManager.downloadPhotoNow(storage, keys, missingPhotoUuid)
            )

            // Case 2: Valid MSYNC001 container whose plaintext does NOT hash to blobId -> IntegrityError, fails closed!
            val mismatchedBlobId = "b".repeat(64)
            val mismatchedPhotoUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc2"
            devB.entryDao.insertPhotos(
                listOf(
                    ItemPhotoEntity(
                        uuid = mismatchedPhotoUuid,
                        itemId = itemId,
                        fileName = null,
                        blobId = mismatchedBlobId,
                        position = 1,
                        createdAt = devB.nowMs
                    )
                )
            )
            val wrongJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "WRONG_CONTENT".toByteArray()
            val (badCipher, _) = MsyncContainerCodec.encryptBytes(
                keys = keys,
                fileType = SyncFileType.BLOB,
                relativePath = SyncStoragePaths.vaultRelativeBlobPath(mismatchedBlobId),
                plaintext = wrongJpeg
            )
            storage.put(SyncStoragePaths.blobPath(vaultId, mismatchedBlobId), badCipher)

            val mismatchRes = devB.transferManager.downloadPhotoNow(storage, keys, mismatchedPhotoUuid)
            assertTrue(
                "Expected IntegrityError, got $mismatchRes",
                mismatchRes is SinglePhotoDownloadResult.IntegrityError
            )
            assertNull(devB.entryDao.getPhotoByUuid(mismatchedPhotoUuid)?.fileName)
            assertEquals(SyncBlobStates.FAILED, devB.syncBlobQueueDao.getByBlobId(mismatchedBlobId)?.state)

            // Case 3: Torn read (complete-length GCM tag failure) retries twice then escalates at attempt 3 >= 1h!
            val tornJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + "TORN_BLOB".toByteArray()
            val tornBlobId = keys.computeBlobId(tornJpeg)
            val tornPhotoUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc3"
            devB.entryDao.insertPhotos(
                listOf(
                    ItemPhotoEntity(
                        uuid = tornPhotoUuid,
                        itemId = itemId,
                        fileName = null,
                        blobId = tornBlobId,
                        position = 2,
                        createdAt = devB.nowMs
                    )
                )
            )
            val (goodTornCipher, _) = MsyncContainerCodec.encryptBytes(
                keys = keys,
                fileType = SyncFileType.BLOB,
                relativePath = SyncStoragePaths.vaultRelativeBlobPath(tornBlobId),
                plaintext = tornJpeg
            )
            val tornPath = SyncStoragePaths.blobPath(vaultId, tornBlobId)
            storage.put(tornPath, goodTornCipher)
            storage.injectFaultForPath(
                operation = InMemorySyncStorage.Operation.OPEN_STREAM,
                relativePath = tornPath,
                fault = InMemorySyncStorage.Fault.CorruptBytes { bytes ->
                    bytes.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
                },
                times = 3
            )

            assertTrue(
                devB.transferManager.downloadPhotoNow(
                    storage,
                    keys,
                    tornPhotoUuid
                ) is SinglePhotoDownloadResult.TransientError
            )
            devB.nowMs += 30 * 60_000L
            assertTrue(
                devB.transferManager.downloadPhotoNow(
                    storage,
                    keys,
                    tornPhotoUuid
                ) is SinglePhotoDownloadResult.TransientError
            )
            devB.nowMs += 30 * 60_000L
            assertTrue(
                devB.transferManager.downloadPhotoNow(
                    storage,
                    keys,
                    tornPhotoUuid
                ) is SinglePhotoDownloadResult.IntegrityError
            )
            assertEquals(SyncBlobStates.FAILED, devB.syncBlobQueueDao.getByBlobId(tornBlobId)?.state)
        }
    }
}
