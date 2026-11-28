package fyi.morsel.data.photo

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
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
 * Reads an image once into memory, decodes it upright (EXIF orientation plus any extra camera
 * rotation), downscales to full and thumbnail sizes, and re-encodes fresh JPEG bytes with all EXIF
 * metadata stripped.
 */
class AndroidPhotoProcessor(
    private val maxFullEdgePx: Int = PhotoSizing.MAX_FULL_EDGE_PX,
    private val maxThumbEdgePx: Int = PhotoSizing.MAX_THUMBNAIL_EDGE_PX,
    private val fullJpegQuality: Int = FULL_JPEG_QUALITY,
    private val thumbJpegQuality: Int = THUMB_JPEG_QUALITY
) : PhotoProcessor {
    override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto {
        // Read the source exactly once: Photo Picker URIs can be backed by remote providers or be
        // single-use streams, so reopening them for EXIF, bounds, and pixels is slow or can fail.
        val encoded = readEncoded(openStream)
        val exifOrientation: Int
        val upright = try {
            exifOrientation = readExifOrientation(encoded)
            decodeUpright(encoded)
        } finally {
            // The original bytes may carry EXIF/GPS metadata.
            encoded.fill(0)
        }

        // CameraX in-memory JPEGs report their rotation twice: as the EXIF orientation (already applied
        // while decoding) and as ImageInfo.rotationDegrees. Applying both turned portrait photos
        // sideways, so the extra rotation is only used when the image has no orientation of its own.
        val remainingRotation = if (exifOrientation.hasOrientation()) 0 else extraRotationDegrees
        val oriented = rotate(upright, remainingRotation)
        if (oriented !== upright) {
            upright.recycle()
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

    private fun readEncoded(openStream: () -> InputStream?): ByteArray {
        val stream = openStream() ?: throw IOException("Unable to open image stream")
        return stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size() + read > MAX_ENCODED_BYTES) {
                    throw IOException("Image is too large to import")
                }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
    }

    /** ImageDecoder applies EXIF orientation itself and samples during decode to limit peak memory. */
    private fun decodeUpright(encoded: ByteArray): Bitmap {
        val source = ImageDecoder.createSource(ByteBuffer.wrap(encoded))
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            // Software pixels are required for re-encoding and scaling.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(
                PhotoSizing.calculateInSampleSize(info.size.width, info.size.height, maxFullEdgePx)
            )
        }
    }

    private fun Int.hasOrientation(): Boolean =
        this != ExifInterface.ORIENTATION_NORMAL && this != ExifInterface.ORIENTATION_UNDEFINED

    private fun readExifOrientation(encoded: ByteArray): Int = try {
        ExifInterface(ByteArrayInputStream(encoded)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    } catch (_: IOException) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun rotate(bitmap: Bitmap, degrees: Int): Bitmap {
        val normalized = ((degrees % 360) + 360) % 360
        if (normalized == 0) return bitmap
        val matrix = Matrix().apply { postRotate(normalized.toFloat()) }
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

        // Far above any camera JPEG or photo-library image, but bounds memory for a hostile source.
        private const val MAX_ENCODED_BYTES = 64 * 1024 * 1024
    }
}
