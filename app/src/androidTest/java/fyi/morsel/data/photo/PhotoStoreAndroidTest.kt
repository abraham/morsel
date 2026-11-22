package fyi.morsel.data.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoStoreAndroidTest {
    private lateinit var context: Context
    private lateinit var photosDir: File
    private lateinit var keyAlias: String
    private lateinit var prefName: String
    private lateinit var photoStore: PhotoStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = UUID.randomUUID().toString()
        photosDir = File(context.cacheDir, "test_photos_$suffix")
        keyAlias = "fyi.morsel.test.photo_key.$suffix"
        prefName = "test_photo_keyset_$suffix"
        photoStore = PhotoStore(
            photosDirectory = lazyOf(photosDir),
            photoCipher = TinkStreamingPhotoCipher.createAndroid(
                context = context,
                keysetName = "test_keyset_$suffix",
                prefFileName = prefName,
                masterKeyUri = "android-keystore://$keyAlias"
            ),
            photoProcessor = AndroidPhotoProcessor()
        )
    }

    @After
    fun tearDown() {
        photosDir.deleteRecursively()
        context.deleteSharedPreferences(prefName)
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    @Test
    fun importJpeg_encryptsDownscalesAndStripsExifGps() = runTest {
        val rawJpeg = createJpegWithGpsExif(width = 3000, height = 2000)

        val fileName = photoStore.importJpeg(rawJpeg)
        val encryptedFile = File(photosDir, fileName)
        assertTrue(encryptedFile.exists())

        // File on disk must not be decodable as plaintext JPEG.
        assertNull(BitmapFactory.decodeFile(encryptedFile.absolutePath))

        // Decrypted full image is valid JPEG, downscaled to <= 2048px, with GPS stripped.
        val decryptedFullBytes = photoStore.openDecryptedStream(fileName, thumbnail = false).use {
            it.readBytes()
        }
        val fullBitmap = BitmapFactory.decodeByteArray(decryptedFullBytes, 0, decryptedFullBytes.size)
        assertNotNull(fullBitmap)
        assertEquals(2048, fullBitmap.width)
        assertTrue(fullBitmap.height <= 2048)
        fullBitmap.recycle()

        val exif = ExifInterface(decryptedFullBytes.inputStream())
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))

        // Decrypted thumbnail is valid JPEG, downscaled to <= 320px.
        val decryptedThumbBytes = photoStore.openDecryptedStream(fileName, thumbnail = true).use {
            it.readBytes()
        }
        val thumbBitmap = BitmapFactory.decodeByteArray(decryptedThumbBytes, 0, decryptedThumbBytes.size)
        assertNotNull(thumbBitmap)
        assertEquals(320, thumbBitmap.width)
        assertFalse(thumbBitmap.height > 320)
        thumbBitmap.recycle()
    }

    private fun createJpegWithGpsExif(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(46, 94, 78))
        val tempFile = File.createTempFile("exif_seed_", ".jpg", context.cacheDir)
        try {
            tempFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            val exif = ExifInterface(tempFile)
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, "43/1,4/1,23/1")
            exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "89/1,24/1,4/1")
            exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
            exif.saveAttributes()
            val out = ByteArrayOutputStream()
            tempFile.inputStream().use { it.copyTo(out) }
            return out.toByteArray()
        } finally {
            bitmap.recycle()
            tempFile.delete()
        }
    }
}
