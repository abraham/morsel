package fyi.morsel.data.ai

import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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

class GemmaModelDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun catalog_coversEverySupportedNpuProfileWithPinnedHttpsArtifacts() {
        DefaultNpuCapabilityDetector.SUPPORTED_PROFILES.forEach { profile ->
            val artifact = AiModelCatalog.findById(profile.artifactId)
            assertNotNull("Missing catalog artifact for ${profile.artifactId}", artifact)
            assertEquals(profile.vendor, artifact!!.backendKind)
            assertTrue(artifact.downloadUrl.contains(AiModelCatalog.PINNED_COMMIT_SHA))
        }
    }

    @Test
    fun download_verifiesSha256CommitsAtomicallyAndRefreshesInstalledState() = runTest {
        val payload = ByteArray(1024) { index -> (index * 31).toByte() }
        val artifact = testArtifact(payload)
        val prefs = InMemoryAiPreferencesStore()
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val transport = FakeDownloadTransport(payload)
        val downloader = createDownloader(modelsDir, cacheDir, prefs, transport)

        val result = downloader.download(artifact)
        assertTrue(result is ModelDownloadState.Ready)
        val finalFile = (result as ModelDownloadState.Ready).modelFile
        assertArrayEquals(payload, finalFile.readBytes())
        assertFalse(downloader.partFileFor(artifact).exists())
        assertEquals(artifact.id, prefs.getPreferences().installedArtifactId)

        // Fresh downloader instance recognizes the committed artifact without hitting the network.
        val reloaded = createDownloader(modelsDir, cacheDir, prefs, transport)
        assertEquals(ModelDownloadState.Ready(artifact.id, finalFile), reloaded.refreshInstalledState(artifact))
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun download_blocksMeteredNetworkUnlessAllowedAndChecksFreeSpace() = runTest {
        val payload = "gemma-model-bytes".encodeToByteArray()
        val artifact = testArtifact(payload)
        val prefs = InMemoryAiPreferencesStore(AiPreferences(wifiOnlyDownload = true))
        val transport = FakeDownloadTransport(payload)
        var metered = true
        var freeBytes = 10L * 1024L * 1024L * 1024L

        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(tempFolder.newFolder("ai_models")),
            cacheDirectory = lazyOf(tempFolder.newFolder("ai_cache")),
            preferencesStore = prefs,
            transport = transport,
            isMeteredNetwork = { metered },
            availableSpaceBytes = { freeBytes }
        )

        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.METERED_NETWORK_BLOCKED),
            downloader.download(artifact, allowMetered = false)
        )
        assertTrue(transport.requests.isEmpty())

        // Insufficient free space fails before opening a stream.
        metered = false
        freeBytes = GemmaModelDownloader.FREE_SPACE_HEADROOM_BYTES
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.INSUFFICIENT_STORAGE),
            downloader.download(artifact)
        )
        assertTrue(transport.requests.isEmpty())

        // Explicit allowMetered override succeeds when storage is sufficient.
        metered = true
        freeBytes = payload.size + GemmaModelDownloader.FREE_SPACE_HEADROOM_BYTES
        assertTrue(downloader.download(artifact, allowMetered = true) is ModelDownloadState.Ready)
    }

    @Test
    fun download_resumesPartialFileViaRangeAndFallsBackWhenServerIgnoresRange() = runTest {
        val payload = ByteArray(2048) { it.toByte() }
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val prefs = InMemoryAiPreferencesStore()

        // Seed the first half as a previously interrupted .part file.
        val partFile = File(modelsDir, "${artifact.fileName}.part")
        partFile.writeBytes(payload.copyOfRange(0, 1024))

        val resumingTransport = FakeDownloadTransport(payload, supportsRange = true)
        val downloader = createDownloader(modelsDir, cacheDir, prefs, resumingTransport)

        val result = downloader.download(artifact)
        assertTrue(result is ModelDownloadState.Ready)
        assertEquals(listOf(1024L), resumingTransport.requests)
        assertArrayEquals(payload, downloader.modelFileFor(artifact).readBytes())

        // Now verify fallback when server returns 200 OK instead of 206 Partial Content.
        downloader.deleteModel(artifact)
        partFile.writeBytes(payload.copyOfRange(0, 512))
        val nonRangeTransport = FakeDownloadTransport(payload, supportsRange = false)
        val fallbackDownloader = createDownloader(modelsDir, cacheDir, prefs, nonRangeTransport)
        assertTrue(fallbackDownloader.download(artifact) is ModelDownloadState.Ready)
        assertEquals(listOf(512L), nonRangeTransport.requests)
        assertArrayEquals(payload, fallbackDownloader.modelFileFor(artifact).readBytes())
    }

    @Test
    fun download_deletesCorruptOrOversizedPartFileOnVerificationFailure() = runTest {
        val expectedPayload = "expected-valid-gemma".encodeToByteArray()
        val corruptPayload = "corrupted-bad-gemma!".encodeToByteArray()
        val artifact = testArtifact(expectedPayload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        val prefs = InMemoryAiPreferencesStore()

        val corruptDownloader = createDownloader(modelsDir, cacheDir, prefs, FakeDownloadTransport(corruptPayload))
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.VERIFICATION_FAILED),
            corruptDownloader.download(artifact)
        )
        assertFalse(corruptDownloader.partFileFor(artifact).exists())
        assertFalse(corruptDownloader.modelFileFor(artifact).exists())
        assertNull(prefs.getPreferences().installedArtifactId)

        // Oversized stream is cut off and deleted immediately.
        val oversizedPayload = expectedPayload + ByteArray(64)
        val oversizedDownloader = createDownloader(modelsDir, cacheDir, prefs, FakeDownloadTransport(oversizedPayload))
        assertEquals(
            ModelDownloadState.Failed(artifact.id, ModelDownloadError.VERIFICATION_FAILED),
            oversizedDownloader.download(artifact)
        )
        assertFalse(oversizedDownloader.partFileFor(artifact).exists())
    }

    @Test
    fun cancellation_preservesPartialFileAndClearAllDeletesModelsCacheAndPrefs() = runTest {
        val payload = ByteArray(4096) { it.toByte() }
        val artifact = testArtifact(payload)
        val modelsDir = tempFolder.newFolder("ai_models")
        val cacheDir = tempFolder.newFolder("ai_cache")
        File(cacheDir, "compiled.cache").writeBytes(byteArrayOf(1, 2, 3))
        val prefs = InMemoryAiPreferencesStore()

        lateinit var cancelJob: () -> Unit
        val cancellingStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int = if (pos < payload.size) payload[pos++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= 512) {
                    cancelJob()
                    throw CancellationException("user cancelled")
                }
                val chunk = minOf(len, 512 - pos)
                System.arraycopy(payload, pos, b, off, chunk)
                pos += chunk
                return chunk
            }
        }
        val cancelTransport = object : ModelDownloadTransport {
            override suspend fun openStream(url: String, rangeStartByte: Long): ModelDownloadResponse =
                ModelDownloadResponse(
                    statusCode = HttpURLConnection.HTTP_OK,
                    contentLength = payload.size.toLong(),
                    body = cancellingStream,
                    closeable = AutoCloseable {}
                )
        }
        val downloader = createDownloader(modelsDir, cacheDir, prefs, cancelTransport)

        val job = launch { downloader.download(artifact) }
        cancelJob = { job.cancel() }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(downloader.partFileFor(artifact).exists())
        assertEquals(ModelDownloadState.Idle, downloader.state.value)

        downloader.clearAll()
        assertFalse(modelsDir.exists())
        assertFalse(cacheDir.exists())
        assertEquals(AiPreferences(), prefs.getPreferences())
    }

    @Test
    fun urlConnectionTransport_rejectsCleartextAndFollowsValidRedirects() = runTest {
        val httpsOnly = UrlConnectionModelDownloadTransport(userAgent = "Morsel/test", requireHttps = true)
        var rejected = false
        try {
            httpsOnly.openStream("http://example.com/model.litertlm")
        } catch (_: IOException) {
            rejected = true
        }
        assertTrue("Cleartext HTTP URL must be rejected", rejected)

        // Verify redirect + Range header forwarding against a local loopback server (HTTP allowed for test).
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val payload = "0123456789abcdef".encodeToByteArray()
        var receivedRange: String? = null
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/target")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/target") { exchange ->
            receivedRange = exchange.requestHeaders.getFirst("Range")
            val slice = payload.copyOfRange(6, payload.size)
            exchange.sendResponseHeaders(HttpURLConnection.HTTP_PARTIAL, slice.size.toLong())
            exchange.responseBody.use { it.write(slice) }
        }
        server.start()
        try {
            val transport = UrlConnectionModelDownloadTransport(userAgent = "Morsel/test", requireHttps = false)
            val url = "http://127.0.0.1:${server.address.port}/redirect"
            transport.openStream(url, rangeStartByte = 6L).use { response ->
                assertEquals(HttpURLConnection.HTTP_PARTIAL, response.statusCode)
                assertEquals("bytes=6-", receivedRange)
                assertEquals("6789abcdef", response.body!!.readBytes().decodeToString())
            }
        } finally {
            server.stop(0)
        }
    }

    private fun createDownloader(
        modelsDir: File,
        cacheDir: File,
        prefs: AiPreferencesStore,
        transport: ModelDownloadTransport
    ): GemmaModelDownloader = GemmaModelDownloader(
        modelsDirectory = lazyOf(modelsDir),
        cacheDirectory = lazyOf(cacheDir),
        preferencesStore = prefs,
        transport = transport,
        isMeteredNetwork = { false },
        availableSpaceBytes = { 10L * 1024L * 1024L * 1024L }
    )

    private fun testArtifact(payload: ByteArray): GemmaModelArtifact = GemmaModelArtifact(
        id = "test-gemma-artifact",
        displayName = "Test Gemma",
        version = "test",
        license = "Apache-2.0",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
        fileName = "test.litertlm",
        expectedSizeBytes = payload.size.toLong(),
        sha256Hex = sha256Hex(payload),
        backendKind = NpuVendor.GOOGLE_TENSOR
    )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class FakeDownloadTransport(private val payload: ByteArray, private val supportsRange: Boolean = true) :
        ModelDownloadTransport {
        val requests = ArrayList<Long>()

        override suspend fun openStream(url: String, rangeStartByte: Long): ModelDownloadResponse {
            requests += rangeStartByte
            if (supportsRange && rangeStartByte > 0L) {
                val slice = payload.copyOfRange(rangeStartByte.toInt(), payload.size)
                return ModelDownloadResponse(
                    statusCode = HttpURLConnection.HTTP_PARTIAL,
                    contentLength = slice.size.toLong(),
                    body = ByteArrayInputStream(slice),
                    closeable = AutoCloseable {}
                )
            }
            return ModelDownloadResponse(
                statusCode = HttpURLConnection.HTTP_OK,
                contentLength = payload.size.toLong(),
                body = ByteArrayInputStream(payload),
                closeable = AutoCloseable {}
            )
        }
    }
}
