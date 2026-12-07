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
import fyi.morsel.data.db.SavedPlaceEntity
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.goals.FakeGoalDao
import fyi.morsel.data.photo.PhotoProcessor
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.data.photo.ProcessedPhoto
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import fyi.morsel.data.photo.WrappedPhotoKeysetSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import okhttp3.Credentials
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies every WebDAV transport requirement in specs/device-sync.md Section 6.2 & Required Verification item 4:
 * - PROPFIND XML XXE / DOCTYPE rejection and `<= 8 MiB` size bound
 * - MKCOL `201`/`301`/`405` handling and per-cycle collection caching
 * - ETag-based manifest skipping
 * - HEAD-based blob upload skipping
 * - HTTP Date header parsing
 * - Cross-origin / downgrade / multi-hop redirect rejection & single same-origin HTTPS redirect support
 * - HTTPS enforcement, embedded-credentials rejection, Basic/Bearer auth, and untrusted certificate failure
 */
class WebDavTransportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun propfind_rejectsXxeDoctypeAndEnforces8MiBSizeBound() = runTest {
        FakeWebDavServer().use { dav ->
            dav.start()
            val storage = dav.createStorage()

            // 1. XXE / DOCTYPE payload MUST be rejected before XML entity expansion.
            dav.customHandler = {
                val xxeXml = """<?xml version="1.0" encoding="utf-8"?>
                    <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                    <D:multistatus xmlns:D="DAV:">
                      <D:response><D:href>/dav/morsel/&xxe;</D:href></D:response>
                    </D:multistatus>"""
                MockResponse.Builder()
                    .code(207)
                    .addHeader("Content-Type", "application/xml")
                    .body(xxeXml)
                    .build()
            }
            val xxeErr = try {
                storage.list("")
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.MALFORMED_RESPONSE, xxeErr?.kind)

            // 2. Oversized PROPFIND response (> 8 MiB) MUST fail with RESPONSE_TOO_LARGE.
            val overLimitBytes =
                ByteArray((WebDavXmlParser.MAX_PROPFIND_RESPONSE_BYTES + 1024L).toInt()) { ' '.code.toByte() }
            val sizeErr = try {
                WebDavXmlParser.readBoundedXmlBytes(ByteArrayInputStream(overLimitBytes))
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.RESPONSE_TOO_LARGE, sizeErr?.kind)

            // Also verify advertised Content-Length > 8 MiB short-circuits immediately.
            val advertisedErr = try {
                WebDavXmlParser.readBoundedXmlBytes(
                    ByteArrayInputStream(ByteArray(0)),
                    advertisedContentLength = WebDavXmlParser.MAX_PROPFIND_RESPONSE_BYTES + 1L
                )
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.RESPONSE_TOO_LARGE, advertisedErr?.kind)
        }
    }

    @Test
    fun xmlParserFactory_toleratesAndroidHarmonyUnsupportedXIncludeAndFeatures() {
        // Android's Harmony DocumentBuilderFactoryImpl inherits DocumentBuilderFactory.setXIncludeAware,
        // which unconditionally throws UnsupportedOperationException.
        val harmonyLikeFactory = object : DocumentBuilderFactory() {
            override fun newDocumentBuilder(): DocumentBuilder = throw UnsupportedOperationException()

            override fun setAttribute(name: String?, value: Any?) = Unit

            override fun getAttribute(name: String?): Any? = null

            override fun setFeature(name: String?, value: Boolean): Unit =
                throw UnsupportedOperationException("Unsupported feature: $name")

            override fun getFeature(name: String?): Boolean = false
        }

        val configured = WebDavXmlParser.configureHardenedDocumentBuilderFactory(harmonyLikeFactory)
        assertTrue(configured.isNamespaceAware)
        assertFalse(configured.isExpandEntityReferences)
    }

    @Test
    fun mkcol_handles201And301And405AndCachesKnownCollections() = runTest {
        FakeWebDavServer().use { dav ->
            dav.start()
            val vaultId = "550e8400-e29b-41d4-a716-446655440000"
            val hash = "0123456789abcdef0123456789abcdef"
            val path1 = SyncStoragePaths.segmentPath(vaultId, hash, "0a", "1".repeat(32))
            val path2 = SyncStoragePaths.segmentPath(vaultId, hash, "0b", "2".repeat(32))

            // First storage instance creates collections via MKCOL (201) and caches them:
            // second PUT into the same collection sends ZERO extra MKCOL calls!
            val storage1 = dav.createStorage()
            assertTrue(storage1.put(path1, byteArrayOf(1)) is PutResult.Success)
            val mkcolAfterFirst = dav.requestCount("MKCOL")
            assertEquals(4, mkcolAfterFirst) // vaults, vaults/<id>, segments, segments/<hash>

            assertTrue(storage1.put(path2, byteArrayOf(2)) is PutResult.Success)
            assertEquals(mkcolAfterFirst, dav.requestCount("MKCOL"))

            // Second storage instance sees existing collections returning 301 -> treated as present!
            dav.existingCollectionMkcolStatus = 301
            val storage2 = dav.createStorage()
            assertTrue(storage2.put(path1, byteArrayOf(3)) is PutResult.Success)

            // Third storage instance sees existing collections returning 405 -> treated as present!
            dav.existingCollectionMkcolStatus = 405
            val storage3 = dav.createStorage()
            assertTrue(storage3.put(path1, byteArrayOf(4)) is PutResult.Success)
        }
    }

    @Test
    fun redirects_rejectsCrossOriginAndDowngradeAndMultiHopButAllowsSingleSameOriginHttps() = runTest {
        FakeWebDavServer().use { dav ->
            dav.start()
            val storage = dav.createStorage(username = "alice", passwordOrToken = "secret-token")
            val targetPath = SyncStoragePaths.VAULT_POINTER_PATH
            storage.put(targetPath, "ok".toByteArray())

            // 1. Cross-origin redirect MUST be rejected without leaking Authorization.
            dav.customHandler = {
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", "https://evil.example.com/steal")
                    .build()
            }
            val crossOriginErr = try {
                storage.get(targetPath)
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.REDIRECT_REJECTED, crossOriginErr?.kind)

            // 2. HTTPS -> HTTP downgrade redirect MUST be rejected.
            dav.customHandler = {
                MockResponse.Builder()
                    .code(301)
                    .addHeader("Location", "http://127.0.0.1:${dav.server.port}/dav/morsel/$targetPath")
                    .build()
            }
            val downgradeErr = try {
                storage.get(targetPath)
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.REDIRECT_REJECTED, downgradeErr?.kind)

            // 3. Different port on same host MUST be rejected.
            dav.customHandler = {
                MockResponse.Builder()
                    .code(307)
                    .addHeader("Location", "https://127.0.0.1:${dav.server.port + 1}/dav/morsel/$targetPath")
                    .build()
            }
            val portErr = try {
                storage.get(targetPath)
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.REDIRECT_REJECTED, portErr?.kind)

            // 4. Single same-origin HTTPS redirect succeeds!
            var hops = 0
            dav.customHandler = { req ->
                if (req.target.endsWith("/$targetPath") && hops == 0) {
                    hops += 1
                    MockResponse.Builder()
                        .code(301)
                        .addHeader("Location", "/dav/morsel/redirected-target")
                        .build()
                } else if (req.target.endsWith("/redirected-target")) {
                    MockResponse.Builder().code(200).body("redirected-ok").build()
                } else {
                    null
                }
            }
            assertArrayEquals("redirected-ok".toByteArray(), storage.get(targetPath))

            // 5. Chained 2nd redirect MUST be rejected.
            dav.customHandler = {
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", "/dav/morsel/loop")
                    .build()
            }
            val multiHopErr = try {
                storage.get(targetPath)
                null
            } catch (e: SyncStorageException) {
                e
            }
            assertEquals(SyncStorageErrorKind.REDIRECT_REJECTED, multiHopErr?.kind)
        }
    }

    @Test
    fun securityAndAuth_enforcesHttpsNoEmbeddedCredsBasicAndBearerAndUntrustedCertDetection() = runTest {
        // Cleartext HTTP and embedded credentials MUST be rejected.
        val httpRejected = try {
            WebDavSyncStorage.parseAndValidateBaseUrl("http://dav.example.com/morsel/")
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected http:// base URL to be rejected", httpRejected)

        val embeddedRejected = try {
            WebDavSyncStorage.parseAndValidateBaseUrl("https://user:pass@dav.example.com/morsel/")
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected embedded credentials in base URL to be rejected", embeddedRejected)

        FakeWebDavServer().use { dav ->
            dav.start()
            val expectedDateMs = 1_755_000_000_000L
            dav.serverDateEpochMs = expectedDateMs

            // Basic auth verification + Date header parsing.
            dav.requiredAuthorization = Credentials.basic("abraham", "app-pw-123", Charsets.UTF_8)
            val basicStorage = dav.createStorage(username = "abraham", passwordOrToken = "app-pw-123")
            val okProbe = basicStorage.probe()
            assertEquals(SyncProbeResult.Success(expectedDateMs), okProbe)
            assertEquals(expectedDateMs, basicStorage.lastServerDateEpochMs)

            // Wrong password -> AUTH_FAILED.
            val wrongStorage = dav.createStorage(username = "abraham", passwordOrToken = "wrong")
            val authFail = wrongStorage.probe() as SyncProbeResult.Failure
            assertEquals(SyncProbeFailureReason.AUTH_FAILED, authFail.reason)

            // Bearer auth when username is empty.
            dav.requiredAuthorization = "Bearer my-bearer-token"
            val bearerStorage = dav.createStorage(username = "", passwordOrToken = "my-bearer-token")
            assertTrue(bearerStorage.probe() is SyncProbeResult.Success)

            // Read-only folder -> READ_ONLY on probe.
            dav.readOnly = true
            val roFail = bearerStorage.probe() as SyncProbeResult.Failure
            assertEquals(SyncProbeFailureReason.READ_ONLY, roFail.reason)
            dav.readOnly = false

            // Default OkHttp client (system CAs only) rejects FakeWebDavServer's private cert -> CERTIFICATE_ERROR!
            val untrustedStorage = SyncWebDavCredentials.fromStrings(dav.baseUrl, "", "my-bearer-token").use {
                WebDavSyncStorage.create(it, client = WebDavSyncStorage.createDefaultHttpClient())
            }
            val certFail = untrustedStorage.probe() as SyncProbeResult.Failure
            assertEquals(SyncProbeFailureReason.CERTIFICATE_ERROR, certFail.reason)
        }
    }

    @Test
    fun endToEndOverWebDav_etagManifestSkippingAndHeadBlobUploadSkippingWork() = runTest {
        FakeWebDavServer().use { dav ->
            dav.start()
            val storageA = dav.createStorage()
            val storageB = dav.createStorage()
            val vaultId = "550e8400-e29b-41d4-a716-446655440000"
            val vaultKey = ByteArray(32) { (it + 3).toByte() }
            val deviceA = "11111111-1111-4111-8111-111111111111"
            val deviceB = "22222222-2222-4222-8222-222222222222"
            val clock = Clock.fixed(Instant.ofEpochMilli(1_750_000_000_000L), ZoneOffset.UTC)

            // Set up Device A & Device B minimal sync components backed by WebDavSyncStorage.
            val recordDaoA = FakeSyncRecordDao()
            val bucketDaoA = FakeSyncBucketStateDao()
            val ownSegDaoA = FakeSyncOwnSegmentDao()
            val localDaoA = FakeSyncLocalStateDao()
            val peerDaoA = FakeSyncPeerDao()
            val blobDaoA = FakeSyncBlobQueueDao()
            val txA = RecordingTransactionRunner()
            val writerA = SyncRecordWriter(
                syncRecordDao = recordDaoA,
                syncBucketStateDao = bucketDaoA,
                hlcClock = PersistentHlcClock(localDaoA, clock),
                isSyncEnabled = { true },
                selfDeviceIdProvider = { deviceA },
                syncBlobQueueDao = blobDaoA
            )
            val publisherA = SyncPublisher(
                syncRecordDao = recordDaoA,
                syncBucketStateDao = bucketDaoA,
                syncOwnSegmentDao = ownSegDaoA,
                syncLocalStateDao = localDaoA,
                syncPeerDao = peerDaoA,
                transactionRunner = txA,
                clock = clock
            )

            val entryDaoB = FakeEntryDao()
            val savedPlaceDaoB = FakeSavedPlaceDao()
            val recordDaoB = FakeSyncRecordDao()
            val bucketDaoB = FakeSyncBucketStateDao()
            val localDaoB = FakeSyncLocalStateDao()
            val peerDaoB = FakeSyncPeerDao()
            val blobDaoB = FakeSyncBlobQueueDao()
            val pullerB = SyncPuller(
                syncRecordDao = recordDaoB,
                syncBucketStateDao = bucketDaoB,
                syncPeerDao = peerDaoB,
                syncBlobQueueDao = blobDaoB,
                hlcClock = PersistentHlcClock(localDaoB, clock),
                projector = SyncProjector(
                    syncRecordDao = recordDaoB,
                    entryDao = entryDaoB,
                    plannedEntryDao = FakePlannedEntryDao(),
                    savedPlaceDao = savedPlaceDaoB,
                    goalDao = FakeGoalDao(),
                    mealBalanceDao = FakeMealBalanceDao()
                ),
                transactionRunner = RecordingTransactionRunner(),
                clock = clock
            )

            SyncVaultKeys.derive(vaultId, vaultKey).use { keys ->
                // 1. ETag-based manifest skipping over WebDAV PROPFIND.
                val placeUuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1"
                writerA.captureSavedPlace(
                    SavedPlaceEntity(uuid = placeUuid, label = "WebDAV Cafe", createdAt = 1L, updatedAt = 1L)
                )
                publisherA.publish(storageA, keys, deviceA, "Device A")

                val firstPull = pullerB.pull(storageB, keys, deviceB)
                assertEquals(1, firstPull.downloadedManifestCount)
                assertEquals("WebDAV Cafe", savedPlaceDaoB.getSavedPlaceByUuid(placeUuid)?.label)

                dav.clearRequests()
                val secondPull = pullerB.pull(storageB, keys, deviceB)
                assertEquals(0, secondPull.downloadedManifestCount)
                assertEquals(1, secondPull.skippedManifestCount)
                assertEquals(0, dav.requestCount("GET"))

                // 2. HEAD-based photo blob upload skip over WebDAV.
                val photosDir = File(tempFolder.root, "photos")
                val cipher = TinkStreamingPhotoCipher(
                    WrappedPhotoKeysetSource(
                        WrappedKeyFile(
                            lazyOf(File(tempFolder.root, "photo.key")),
                            WrappedPhotoKeysetSource.KEY_DOMAIN,
                            InMemoryKeyEncryptionKeys()
                        ),
                        hasEncryptedPhotos = { false }
                    )
                )
                val photoStore = PhotoStore(
                    photosDirectory = lazyOf(photosDir),
                    photoCipher = cipher,
                    photoProcessor = object : PhotoProcessor {
                        override fun process(
                            openStream: () -> InputStream?,
                            extraRotationDegrees: Int
                        ): ProcessedPhoto {
                            val bytes = openStream()!!.use { it.readBytes() }
                            return ProcessedPhoto(bytes, bytes)
                        }
                    },
                    clock = clock
                )
                val entryDaoA = FakeEntryDao()
                val transferA = SyncBlobTransferManager(
                    syncBlobQueueDao = blobDaoA,
                    entryDao = entryDaoA,
                    photoStore = photoStore,
                    preferencesStore = InMemorySyncPreferencesStore(SyncPreferences(enabled = true)),
                    transactionRunner = txA,
                    clock = clock
                )
                val entryRepoA = EntryRepository(
                    entryDao = entryDaoA,
                    transactionRunner = txA,
                    clock = clock,
                    syncRecordWriter = writerA,
                    photoBlobIdResolver = { fn -> transferA.computeBlobId(fn, keys) }
                )
                val fn = photoStore.importJpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3))
                entryRepoA.createEntry(
                    slot = EntrySlot.LUNCH,
                    consumedAt = clock.instant(),
                    items = listOf(
                        NewItemInput(type = ItemType.FOOD, description = "Soup", photoFileNames = listOf(fn))
                    )
                )
                val photo = entryDaoA.getAllPhotos().single()
                val blobId = photo.blobId!!

                assertEquals(1, transferA.processQueue(storageA, keys).uploadedCount)

                // Re-queue UPLOAD -> WebDAV HEAD matches Content-Length -> skips PUT!
                blobDaoA.upsert(
                    SyncBlobQueueEntity(
                        blobId = blobId,
                        photoUuid = photo.uuid,
                        direction = SyncBlobDirections.UPLOAD,
                        state = SyncBlobStates.PENDING
                    )
                )
                dav.clearRequests()
                val skippedBatch = transferA.processQueue(storageA, keys)
                assertEquals(0, skippedBatch.uploadedCount)
                assertEquals(1, skippedBatch.skippedUploadCount)
                assertEquals(1, dav.requestCount("HEAD"))
                assertEquals(0, dav.requestCount("PUT"))
            }
        }
    }

    @Test
    fun create_defersClientCreationUntilIoRequest() = runTest {
        FakeWebDavServer().use { dav ->
            dav.start()
            val providerCalls = AtomicInteger(0)
            val providerThreadName = AtomicReference<String?>()
            val ioDispatcher = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-webdav-io")
            }.asCoroutineDispatcher()
            val creds = SyncWebDavCredentials.fromStrings(
                baseUrl = dav.baseUrl,
                username = "",
                passwordOrToken = ""
            )
            try {
                val storage = creds.use {
                    WebDavSyncStorage.create(
                        credentials = it,
                        clientProvider = {
                            providerCalls.incrementAndGet()
                            providerThreadName.set(Thread.currentThread().name)
                            dav.trustedHttpClient()
                        },
                        ioDispatcher = ioDispatcher
                    )
                }
                assertEquals(0, providerCalls.get())

                assertTrue(storage.probe() is SyncProbeResult.Success)
                assertEquals(null, storage.head("missing.json"))

                assertEquals(1, providerCalls.get())
                assertEquals("test-webdav-io", providerThreadName.get())
            } finally {
                ioDispatcher.close()
            }
        }
    }
}
