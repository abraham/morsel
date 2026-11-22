package fyi.morsel.data.photo

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedPhotoFetcherTest {
    private lateinit var context: Context
    private lateinit var photosDir: File
    private lateinit var keyAlias: String
    private lateinit var prefName: String
    private lateinit var photoStore: PhotoStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = UUID.randomUUID().toString()
        photosDir = File(context.cacheDir, "test_fetcher_photos_$suffix")
        keyAlias = "fyi.morsel.test.fetcher_key.$suffix"
        prefName = "test_fetcher_keyset_$suffix"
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
    fun imageLoader_decryptsFullAndThumbnailWithDistinctCacheKeysAndNoDiskCache() = runTest {
        val fileName = photoStore.importJpeg(createJpeg(width = 1200, height = 800))
        val imageLoader = MorselImageLoader.create(context, photoStore)

        // Decrypted photos must never be written to Coil's disk cache.
        assertNull(imageLoader.diskCache)

        val full = imageLoader.load(EncryptedPhotoRequest(fileName, thumbnail = false), useMemoryCache = true)
        val thumbnail = imageLoader.load(EncryptedPhotoRequest(fileName, thumbnail = true), useMemoryCache = true)

        assertEquals(1200, full.image.width)
        assertEquals(PhotoSizing.MAX_THUMBNAIL_EDGE_PX, thumbnail.image.width)
        // A shared key would let a cached thumbnail be shown as the full-size photo (or vice versa).
        assertNotEquals(full.memoryCacheKey!!.key, thumbnail.memoryCacheKey!!.key)
    }

    @Test
    fun thumbnailRequest_fallsBackToFullPhotoWhenThumbnailFileIsMissing() = runTest {
        val fileName = photoStore.importJpeg(createJpeg(width = 1200, height = 800))
        assertTrue(File(photosDir, PhotoStore.thumbnailFileName(fileName)).delete())

        val result = MorselImageLoader.create(context, photoStore)
            .load(EncryptedPhotoRequest(fileName, thumbnail = true))

        assertEquals(1200, result.image.width)
    }

    private suspend fun ImageLoader.load(
        request: EncryptedPhotoRequest,
        useMemoryCache: Boolean = false
    ): SuccessResult {
        val result = execute(
            ImageRequest.Builder(context)
                .data(request)
                .size(Size.ORIGINAL)
                .memoryCachePolicy(if (useMemoryCache) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .build()
        )
        assertTrue("Expected success but was $result", result is SuccessResult)
        return result as SuccessResult
    }

    private fun createJpeg(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.rgb(46, 94, 78))
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}
