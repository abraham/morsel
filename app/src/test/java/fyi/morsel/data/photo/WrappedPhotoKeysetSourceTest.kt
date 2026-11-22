package fyi.morsel.data.photo

import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WrappedPhotoKeysetSourceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val keks = InMemoryKeyEncryptionKeys()
    private val aad = "fyi.morsel:photo:v1:a.enc:full".toByteArray()

    private fun keysetFile() = File(tempFolder.root, WrappedPhotoKeysetSource.KEYSET_FILE_NAME)

    private fun source(hasEncryptedPhotos: Boolean = false) = WrappedPhotoKeysetSource(
        WrappedKeyFile(lazyOf(keysetFile()), WrappedPhotoKeysetSource.KEY_DOMAIN, keks),
        hasEncryptedPhotos = { hasEncryptedPhotos }
    )

    @Test
    fun load_persistsKeysetSoAnotherInstanceDecryptsTheSamePhotos() {
        val ciphertext = encrypt(TinkStreamingPhotoCipher(source()), "photo".toByteArray())

        assertArrayEquals("photo".toByteArray(), decrypt(TinkStreamingPhotoCipher(source()), ciphertext))
    }

    @Test
    fun load_failsClosedWhenPhotosExistButKeysetIsMissing() {
        assertThrows(UnrecoverableKeyException::class.java) { source(hasEncryptedPhotos = true).load() }
        assertFalse("A new keyset must never be minted over existing photos", keysetFile().exists())
    }

    @Test
    fun rotateKey_encryptsWithNewPrimaryAndStillDecryptsOlderPhotos() {
        val cipher = TinkStreamingPhotoCipher(source())
        val oldPrimary = source().load().primary.id
        val beforeRotation = encrypt(cipher, "old".toByteArray())

        cipher.rotateKey()

        val reloaded = source().load()
        assertEquals(2, reloaded.size())
        assertNotEquals(oldPrimary, reloaded.primary.id)
        val afterRotation = encrypt(cipher, "new".toByteArray())
        val freshCipher = TinkStreamingPhotoCipher(source())
        assertArrayEquals("old".toByteArray(), decrypt(freshCipher, beforeRotation))
        assertArrayEquals("new".toByteArray(), decrypt(freshCipher, afterRotation))
    }

    private fun encrypt(cipher: PhotoCipher, plaintext: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        cipher.newEncryptingStream(out, aad).use { it.write(plaintext) }
        return out.toByteArray()
    }

    private fun decrypt(cipher: PhotoCipher, ciphertext: ByteArray): ByteArray =
        cipher.newDecryptingStream(ByteArrayInputStream(ciphertext), aad).use { it.readBytes() }
}
