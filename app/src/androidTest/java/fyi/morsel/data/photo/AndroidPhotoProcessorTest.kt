package fyi.morsel.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Runs against both decoders: ImageDecoder (API 28+) and the BitmapFactory fallback (API 26–27). */
@RunWith(Parameterized::class)
class AndroidPhotoProcessorTest(private val useImageDecoder: Boolean) {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val processor = AndroidPhotoProcessor(useImageDecoder = useImageDecoder)

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "useImageDecoder={0}")
        fun decoders() = listOf(true, false)
    }

    @Test
    fun process_readsSourceStreamOnlyOnce() {
        val jpeg = createLeftRedRightBlueJpeg(exifOrientation = ExifInterface.ORIENTATION_ROTATE_90)
        var opens = 0

        processor.process(openStream = {
            opens += 1
            ByteArrayInputStream(jpeg)
        })

        assertEquals(1, opens)
    }

    @Test
    fun process_appliesExifOrientation() {
        val jpeg = createLeftRedRightBlueJpeg(exifOrientation = ExifInterface.ORIENTATION_ROTATE_90)

        val output = processor.process(openStream = { ByteArrayInputStream(jpeg) }).fullJpeg.decode()

        assertRotatedClockwise(output)
    }

    @Test
    fun process_appliesExtraRotationFromCamera() {
        val jpeg = createLeftRedRightBlueJpeg(exifOrientation = ExifInterface.ORIENTATION_NORMAL)

        val output = processor.process(openStream = { ByteArrayInputStream(jpeg) }, extraRotationDegrees = 90)
            .fullJpeg.decode()

        assertRotatedClockwise(output)
    }

    @Test
    fun process_doesNotRotateTwiceWhenCameraReportsRotationInBothExifAndRotationDegrees() {
        // What CameraX's in-memory capture produces on real devices: EXIF=ROTATE_90 and rotationDegrees=90.
        val jpeg = createLeftRedRightBlueJpeg(exifOrientation = ExifInterface.ORIENTATION_ROTATE_90)

        val output = processor.process(openStream = { ByteArrayInputStream(jpeg) }, extraRotationDegrees = 90)
            .fullJpeg.decode()

        assertRotatedClockwise(output)
    }

    /** A 300x200 image rotated 90° clockwise is 200x300, with the left (red) half on top. */
    private fun assertRotatedClockwise(bitmap: Bitmap) {
        assertEquals(200, bitmap.width)
        assertEquals(300, bitmap.height)
        assertTrue("Top should be red", bitmap.getPixel(100, 50).isMostly(Color::red))
        assertTrue("Bottom should be blue", bitmap.getPixel(100, 250).isMostly(Color::blue))
    }

    private fun Int.isMostly(channel: (Int) -> Int): Boolean =
        channel(this) > 180 && listOf(Color.red(this), Color.green(this), Color.blue(this)).count { it > 100 } == 1

    private fun ByteArray.decode(): Bitmap = BitmapFactory.decodeByteArray(this, 0, size)

    private fun createLeftRedRightBlueJpeg(exifOrientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 150f, 200f, Paint().apply { color = Color.RED })
            drawRect(150f, 0f, 300f, 200f, Paint().apply { color = Color.BLUE })
        }
        val file = File.createTempFile("orientation_", ".jpg", context.cacheDir)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation.toString())
                saveAttributes()
            }
            return file.readBytes()
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }
}
