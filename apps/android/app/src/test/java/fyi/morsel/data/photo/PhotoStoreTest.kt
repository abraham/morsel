package fyi.morsel.data.photo

import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var photosDir: File
    private lateinit var cipher: PhotoCipher

    @Before
    fun setUp() {
        val keysetFile = File(tempFolder.root, WrappedPhotoKeysetSource.KEYSET_FILE_NAME)
        val keysets = WrappedPhotoKeysetSource(
            WrappedKeyFile(lazyOf(keysetFile), WrappedPhotoKeysetSource.KEY_DOMAIN, InMemoryKeyEncryptionKeys()),
            hasEncryptedPhotos = { false }
        )
        cipher = TinkStreamingPhotoCipher(keysets)
        photosDir = File(tempFolder.root, PhotoStore.PHOTOS_DIR_NAME)
    }

    @Test
    fun importAndDecrypt_roundTripsEncryptedFullAndThumbnailWithoutPlaintextOnDisk() = runTest {
        val fullPlaintext = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
            "FULL_JPEG_PAYLOAD_SECRET".repeat(200).toByteArray()
        val thumbPlaintext = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) +
            "THUMB_JPEG_PAYLOAD_SECRET".repeat(50).toByteArray()

        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor(fullPlaintext, thumbPlaintext),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "meal-photo-1.enc" }
        )

        val fileName = store.importJpeg(fullPlaintext.copyOf())
        assertEquals("meal-photo-1.enc", fileName)

        val fullFile = File(photosDir, fileName)
        val thumbFile = File(photosDir, PhotoStore.thumbnailFileName(fileName))
        assertTrue(fullFile.exists())
        assertTrue(thumbFile.exists())

        // Files on disk must NOT start with JPEG magic bytes (FF D8 FF).
        val diskHeader = fullFile.readBytes().copyOfRange(0, 3)
        assertFalse(diskHeader.contentEquals(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertFalse(String(fullFile.readBytes(), Charsets.ISO_8859_1).contains("FULL_JPEG_PAYLOAD_SECRET"))

        val decryptedFull = store.openDecryptedStream(fileName, thumbnail = false).use { it.readBytes() }
        val decryptedThumb = store.openDecryptedStream(fileName, thumbnail = true).use { it.readBytes() }
        assertArrayEquals(fullPlaintext, decryptedFull)
        assertArrayEquals(thumbPlaintext, decryptedThumb)
    }

    @Test(expected = IOException::class)
    fun openDecryptedStream_failsWhenCiphertextRenamedToDifferentFileName() = runTest {
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor("full".toByteArray(), "thumb".toByteArray()),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "original.enc" }
        )
        store.importJpeg("full".toByteArray())

        // Rename file on disk: AAD binding to fileName must reject decryption.
        val renamed = File(photosDir, "swapped.enc")
        assertTrue(File(photosDir, "original.enc").renameTo(renamed))

        store.openDecryptedStream("swapped.enc", thumbnail = false).use { it.readBytes() }
    }

    @Test(expected = IOException::class)
    fun openDecryptedStream_failsWhenThumbnailIsSwappedWithFullPhoto() = runTest {
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor("full".toByteArray(), "thumb".toByteArray()),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "meal.enc" }
        )
        store.importJpeg("full".toByteArray())

        // Put the thumbnail ciphertext where the full photo belongs: the role in the AAD must not match.
        val full = File(photosDir, "meal.enc")
        File(photosDir, PhotoStore.thumbnailFileName("meal.enc")).copyTo(full, overwrite = true)

        store.openDecryptedStream("meal.enc", thumbnail = false).use { it.readBytes() }
    }

    @Test
    fun openDecryptedStream_rejectsSymlinkResolvingOutsidePhotosDirectory() {
        photosDir.mkdirs()
        val outside = File(tempFolder.root, "outside.enc").apply { writeBytes(byteArrayOf(1)) }
        Files.createSymbolicLink(File(photosDir, "link.enc").toPath(), outside.toPath())
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor(ByteArray(0), ByteArray(0))
        )

        assertThrows(IllegalArgumentException::class.java) { store.openDecryptedStream("link.enc") }
    }

    @Test
    fun deletePhotosAndSweepOrphans_cleanUpUnreferencedFilesOnly() = runTest {
        val counter = AtomicInteger(0)
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor("full".toByteArray(), "thumb".toByteArray()),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "p${counter.incrementAndGet()}.enc" }
        )

        val kept = store.importJpeg("a".toByteArray())
        val toDelete = store.importJpeg("b".toByteArray())
        val orphan = store.importJpeg("c".toByteArray())
        val staleTemp = File(photosDir, "interrupted.enc.tmp").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        store.deletePhotos(listOf(toDelete)).join()
        assertFalse(File(photosDir, toDelete).exists())
        assertFalse(File(photosDir, PhotoStore.thumbnailFileName(toDelete)).exists())

        val swept = store.sweepOrphans(referencedFileNames = setOf(kept), minAge = Duration.ZERO)
        // orphan full + orphan thumb + staleTemp = 3 files
        assertEquals(3, swept)
        assertTrue(File(photosDir, kept).exists())
        assertTrue(File(photosDir, PhotoStore.thumbnailFileName(kept)).exists())
        assertFalse(File(photosDir, orphan).exists())
        assertFalse(staleTemp.exists())
    }

    @Test
    fun sweepOrphans_keepsRecentUnreferencedFilesForUnsavedDrafts() = runTest {
        val now = Instant.parse("2026-11-21T20:00:00Z")
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor("full".toByteArray(), "thumb".toByteArray()),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = sequenceOf("draft.enc", "old.enc").iterator()::next,
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )
        val draft = store.importJpeg("a".toByteArray())
        val old = store.importJpeg("b".toByteArray())

        val recentMillis = now.minus(Duration.ofHours(1)).toEpochMilli()
        val staleMillis = now.minus(PhotoStore.ORPHAN_MIN_AGE).minusSeconds(1).toEpochMilli()
        for (name in listOf(draft, PhotoStore.thumbnailFileName(draft))) {
            assertTrue(File(photosDir, name).setLastModified(recentMillis))
        }
        for (name in listOf(old, PhotoStore.thumbnailFileName(old))) {
            assertTrue(File(photosDir, name).setLastModified(staleMillis))
        }

        val swept = store.sweepOrphans(referencedFileNames = emptySet())

        assertEquals(2, swept)
        assertTrue(File(photosDir, draft).exists())
        assertTrue(File(photosDir, PhotoStore.thumbnailFileName(draft)).exists())
        assertFalse(File(photosDir, old).exists())
        assertFalse(File(photosDir, PhotoStore.thumbnailFileName(old)).exists())
    }

    @Test
    fun importJpeg_zeroesCapturedAndProcessedPlaintextBuffers() = runTest {
        val captured = "CAPTURED_JPEG_WITH_GPS".toByteArray()
        val processed = ProcessedPhoto(fullJpeg = "FULL".toByteArray(), thumbnailJpeg = "THUMB".toByteArray())
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = object : PhotoProcessor {
                override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int) = processed
            },
            ioDispatcher = StandardTestDispatcher(testScheduler)
        )

        val fileName = store.importJpeg(captured)

        assertTrue(captured.all { it == 0.toByte() })
        assertTrue(processed.fullJpeg.all { it == 0.toByte() })
        assertTrue(processed.thumbnailJpeg.all { it == 0.toByte() })
        val decrypted = store.openDecryptedStream(fileName).use { it.readBytes() }
        assertArrayEquals("FULL".toByteArray(), decrypted)
    }

    @Test
    fun openDecryptedStream_rejectsFileNamesOutsideAllowlist() {
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor(ByteArray(0), ByteArray(0))
        )
        for (name in listOf("", ".hidden.enc", "a b.enc", "photo\u0000.enc", "dir\\x.enc", "x".repeat(201))) {
            assertThrows(IllegalArgumentException::class.java) { store.openDecryptedStream(name) }
        }
    }

    @Test
    fun importStreams_continuesPastFailuresAndReportsThem() = runTest {
        val counter = AtomicInteger(0)
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = PassthroughPhotoProcessor,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "p${counter.incrementAndGet()}.enc" }
        )

        val result = store.importStreams(
            listOf(
                { "first".byteInputStream() },
                { throw IOException("provider unavailable") },
                { "third".byteInputStream() }
            )
        )

        assertEquals(listOf("p1.enc", "p2.enc"), result.fileNames)
        assertEquals(1, result.failures.size)
        assertTrue(result.failures.single() is IOException)
    }

    @Test
    // Catches the CancellationException on purpose to assert that cleanup ran before it propagated.
    @Suppress("SuspendFunSwallowedCancellation")
    fun importStreams_deletesAlreadyImportedPhotosWhenCancelled() = runTest {
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = PassthroughPhotoProcessor,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            fileNameGenerator = { "imported.enc" },
            externalScope = this
        )

        val cancellation = try {
            store.importStreams(
                listOf(
                    { "first".byteInputStream() },
                    { throw CancellationException("screen closed") }
                )
            )
            null
        } catch (e: CancellationException) {
            e
        }
        advanceUntilIdle()

        assertEquals("screen closed", cancellation?.message)
        assertFalse(File(photosDir, "imported.enc").exists())
        assertFalse(File(photosDir, PhotoStore.thumbnailFileName("imported.enc")).exists())
    }

    @Test
    fun fitPhotos_splitsIncomingIntoAcceptedAndOverflow() {
        val fit = fitPhotos(current = listOf("a", "b"), incoming = listOf("c", "d", "e"), maxPhotos = 3)

        assertEquals(listOf("c"), fit.accepted)
        assertEquals(listOf("d", "e"), fit.overflow)
    }

    @Test(expected = IllegalArgumentException::class)
    fun openDecryptedStream_rejectsPathTraversalFileName() {
        val store = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = cipher,
            photoProcessor = StubPhotoProcessor(ByteArray(0), ByteArray(0))
        )
        store.openDecryptedStream("../secret.enc")
    }

    @Test
    fun photoSizing_downscalesWithoutUpscaling() {
        assertEquals(2048 to 1536, PhotoSizing.computeScaledDimensions(4096, 3072, 2048))
        assertEquals(1536 to 2048, PhotoSizing.computeScaledDimensions(3072, 4096, 2048))
        assertEquals(800 to 600, PhotoSizing.computeScaledDimensions(800, 600, 2048))
        assertEquals(2, PhotoSizing.calculateInSampleSize(4096, 3072, 2048))
        assertEquals(1, PhotoSizing.calculateInSampleSize(1200, 900, 2048))
    }
}

private class StubPhotoProcessor(private val full: ByteArray, private val thumb: ByteArray) : PhotoProcessor {
    override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto =
        ProcessedPhoto(fullJpeg = full.copyOf(), thumbnailJpeg = thumb.copyOf())
}
