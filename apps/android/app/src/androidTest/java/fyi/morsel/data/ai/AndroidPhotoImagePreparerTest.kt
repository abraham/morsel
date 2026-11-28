package fyi.morsel.data.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.photo.AndroidPhotoProcessor
import fyi.morsel.data.photo.PhotoCipher
import fyi.morsel.data.photo.PhotoStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.max
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidPhotoImagePreparerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = File(context.cacheDir, "photo_preparer_test_${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun prepareJpegs_decryptsAndDownscalesInMemoryWithoutWritingPlaintextFiles() = runBlocking {
        val photosDir = File(tempDir, "photos").apply { mkdirs() }
        val photoStore = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = XorTestPhotoCipher,
            photoProcessor = AndroidPhotoProcessor()
        )
        val sourceBitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(180, 120, 60))
        }
        val sourceJpeg = ByteArrayOutputStream().apply {
            sourceBitmap.compress(Bitmap.CompressFormat.JPEG, 90, this)
        }.toByteArray()
        sourceBitmap.recycle()

        val savedFileName = photoStore.importJpeg(sourceJpeg)
        val filesBefore = photosDir.listFiles().orEmpty().map { it.name }.toSet()

        val preparer = AndroidPhotoImagePreparer(photoStore)
        val prepared = preparer.prepareJpegs(listOf(savedFileName), maxImages = 3)
        try {
            assertEquals(1, prepared.size)
            val decoded = BitmapFactory.decodeByteArray(prepared.single(), 0, prepared.single().size)
            try {
                assertTrue(max(decoded.width, decoded.height) <= AndroidPhotoImagePreparer.MAX_VISION_EDGE_PX)
                assertEquals(768, decoded.width)
                assertEquals(576, decoded.height)
            } finally {
                decoded.recycle()
            }
            // No temporary decrypted files may be left on disk.
            assertEquals(filesBefore, photosDir.listFiles().orEmpty().map { it.name }.toSet())
        } finally {
            prepared.forEach { it.fill(0) }
        }
    }

    private object XorTestPhotoCipher : PhotoCipher {
        private const val KEY = 0x5A

        override fun newEncryptingStream(destination: OutputStream, associatedData: ByteArray): OutputStream =
            object : OutputStream() {
                override fun write(b: Int) = destination.write(b xor KEY)
                override fun flush() = destination.flush()
                override fun close() = destination.close()
            }

        override fun newDecryptingStream(source: InputStream, associatedData: ByteArray): InputStream =
            object : InputStream() {
                override fun read(): Int = source.read().let { if (it < 0) it else it xor KEY }
                override fun close() = source.close()
            }
    }
}
