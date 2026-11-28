package fyi.morsel.data.photo

import java.io.InputStream
import java.io.OutputStream

/** Stores bytes unencrypted so ViewModel tests can exercise [PhotoStore] without Tink or Keystore. */
object PlaintextPhotoCipher : PhotoCipher {
    override fun newEncryptingStream(output: OutputStream, associatedData: ByteArray): OutputStream = output

    override fun newDecryptingStream(input: InputStream, associatedData: ByteArray): InputStream = input
}

/** Skips bitmap decoding (unavailable in JVM unit tests) and stores the input bytes as-is. */
object PassthroughPhotoProcessor : PhotoProcessor {
    override fun process(openStream: () -> InputStream?, extraRotationDegrees: Int): ProcessedPhoto {
        val bytes = requireNotNull(openStream()).use { it.readBytes() }
        return ProcessedPhoto(fullJpeg = bytes, thumbnailJpeg = bytes.copyOf())
    }
}
