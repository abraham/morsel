package fyi.morsel.data.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

class ProcessedPhoto(val fullJpeg: ByteArray, val thumbnailJpeg: ByteArray)

interface PhotoProcessor {
    fun process(openStream: () -> InputStream?, extraRotationDegrees: Int = 0): ProcessedPhoto
}

object PhotoSizing {
    const val MAX_FULL_EDGE_PX = 2048
    const val MAX_THUMBNAIL_EDGE_PX = 320

    fun calculateInSampleSize(width: Int, height: Int, maxEdgePx: Int): Int {
        if (width <= 0 || height <= 0 || maxEdgePx <= 0) return 1
        var sampleSize = 1
        val longestEdge = max(width, height)
        while (longestEdge / (sampleSize * 2) >= maxEdgePx) {
            sampleSize *= 2
        }
        return sampleSize
    }

    fun computeScaledDimensions(width: Int, height: Int, maxEdgePx: Int): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxEdgePx > 0) {
            "Dimensions must be positive: ${width}x$height, maxEdge=$maxEdgePx"
        }
        val longestEdge = max(width, height)
        if (longestEdge <= maxEdgePx) return width to height

        val scale = maxEdgePx.toFloat() / longestEdge.toFloat()
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
        return targetWidth to targetHeight
    }
}

/**
 * Decodes an image stream in memory, normalizes EXIF/sensor orientation, downscales to full and
 * thumbnail sizes, and re-encodes fresh JPEG bytes with all EXIF metadata stripped.
 */
class AndroidPhotoProcessor(
    private val maxFullEdgePx: Int = PhotoSizing.MAX_FULL_EDGE_PX,
    private val maxThumbEdgePx: Int = PhotoSizing.MAX_THUMBNAIL_EDGE_PX,
    private val fullJpegQuality: Int = FULL_JPEG_QUALITY,
    private val thumbJpegQuality: Int = THUMB_JPEG_QUALITY
) : PhotoProcessor {
    override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto {
        val exifOrientation = readExifOrientation(openStream)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = openStream() ?: throw IOException("Unable to open image stream")
        boundsStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("Unsupported or unreadable image format")
        }

        val decodeOptions = BitmapFactory.Options().apply {
            inSampleSize = PhotoSizing.calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxFullEdgePx)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = openStream()?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        } ?: throw IOException("Failed to decode image")

        val oriented = applyOrientation(decoded, exifOrientation, extraRotationDegrees)
        if (oriented !== decoded) {
            decoded.recycle()
        }

        try {
            val fullBitmap = scaleDown(oriented, maxFullEdgePx)
            val fullJpeg = try {
                encodeJpeg(fullBitmap, fullJpegQuality)
            } finally {
                if (fullBitmap !== oriented) fullBitmap.recycle()
            }

            val thumbBitmap = scaleDown(oriented, maxThumbEdgePx)
            val thumbJpeg = try {
                encodeJpeg(thumbBitmap, thumbJpegQuality)
            } finally {
                if (thumbBitmap !== oriented) thumbBitmap.recycle()
            }

            return ProcessedPhoto(fullJpeg = fullJpeg, thumbnailJpeg = thumbJpeg)
        } finally {
            oriented.recycle()
        }
    }

    private fun readExifOrientation(openStream: () -> InputStream?): Int = try {
        openStream()?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun applyOrientation(bitmap: Bitmap, exifOrientation: Int, extraRotationDegrees: Int): Bitmap {
        val matrix = Matrix()
        when (exifOrientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)

            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)

            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)

            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)

            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }

            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        }
        val normalizedExtra = ((extraRotationDegrees % 360) + 360) % 360
        if (normalizedExtra != 0) {
            matrix.postRotate(normalizedExtra.toFloat())
        }
        if (matrix.isIdentity) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun scaleDown(bitmap: Bitmap, maxEdgePx: Int): Bitmap {
        val (targetWidth, targetHeight) = PhotoSizing.computeScaledDimensions(
            width = bitmap.width,
            height = bitmap.height,
            maxEdgePx = maxEdgePx
        )
        if (targetWidth == bitmap.width && targetHeight == bitmap.height) return bitmap
        return bitmap.scale(targetWidth, targetHeight)
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
            throw IOException("Failed to compress JPEG")
        }
        return output.toByteArray()
    }

    companion object {
        private const val FULL_JPEG_QUALITY = 85
        private const val THUMB_JPEG_QUALITY = 80
    }
}
