package fyi.morsel.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import fyi.morsel.data.photo.PhotoStore
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface PhotoImagePreparer {
    /**
     * Decrypts up to [maxImages] encrypted meal photos strictly in memory and returns JPEG byte
     * arrays suitable for vision inference. Callers MUST zero every returned array after use.
     */
    suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray>
}

/**
 * Decrypts encrypted photos from [PhotoStore] strictly into RAM, downscales to [MAX_VISION_EDGE_PX]
 * on the longest edge, and re-encodes as in-memory JPEG bytes. Zero temporary files touch disk.
 */
class AndroidPhotoImagePreparer(
    private val photoStore: PhotoStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : PhotoImagePreparer {
    override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
        withContext(ioDispatcher) {
            val selected = photoFileNames.filter { it.isNotBlank() }.take(maxImages.coerceAtLeast(0))
            val prepared = ArrayList<ByteArray>(selected.size)
            var completed = false
            try {
                for (fileName in selected) {
                    currentCoroutineContext().ensureActive()
                    val encoded = decodeAndDownscale(fileName)
                    if (encoded != null) {
                        prepared += encoded
                    }
                }
                completed = true
                prepared
            } finally {
                if (!completed) {
                    prepared.forEach { it.fill(0) }
                }
            }
        }

    private fun decodeAndDownscale(fileName: String): ByteArray? {
        val rawDecrypted = photoStore.openDecryptedStream(fileName, thumbnail = false).use { it.readBytes() }
        var decoded: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawDecrypted, 0, rawDecrypted.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, MAX_VISION_EDGE_PX)
            val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            decoded = BitmapFactory.decodeByteArray(rawDecrypted, 0, rawDecrypted.size, decodeOptions) ?: return null

            val target = downscaleIfNeeded(decoded, MAX_VISION_EDGE_PX)
            if (target !== decoded) {
                scaled = target
            }

            val output = ByteArrayOutputStream()
            if (!target.compress(Bitmap.CompressFormat.JPEG, VISION_JPEG_QUALITY, output)) {
                return null
            }
            output.toByteArray()
        } finally {
            rawDecrypted.fill(0)
            scaled?.recycle()
            decoded?.recycle()
        }
    }

    companion object {
        const val MAX_VISION_EDGE_PX = 768
        private const val VISION_JPEG_QUALITY = 85

        internal fun computeInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
            var sampleSize = 1
            val longest = max(width, height)
            while (longest / (sampleSize * 2) >= maxEdge) {
                sampleSize *= 2
            }
            return sampleSize
        }

        private fun downscaleIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
            val longest = max(bitmap.width, bitmap.height)
            if (longest <= maxEdge) return bitmap
            val scaleFactor = maxEdge.toFloat() / longest.toFloat()
            val targetWidth = (bitmap.width * scaleFactor).roundToInt().coerceAtLeast(1)
            val targetHeight = (bitmap.height * scaleFactor).roundToInt().coerceAtLeast(1)
            return bitmap.scale(targetWidth, targetHeight)
        }
    }
}
