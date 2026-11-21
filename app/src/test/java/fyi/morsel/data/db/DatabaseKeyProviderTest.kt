package fyi.morsel.data.db

import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DatabaseKeyProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun getOrCreatePassphrase_persistsEncryptedKeyAndReturnsSameValueAcrossInstances() {
        val wrapper = InMemoryAesGcmKeyWrapper()
        val keyFile = File(tempFolder.root, DatabaseKeyProvider.KEY_FILE_NAME)

        val firstProvider = DatabaseKeyProvider(keyFile, wrapper)
        val firstPassphrase = firstProvider.getOrCreatePassphrase()
        assertEquals(DatabaseKeyProvider.PASSPHRASE_BYTES, firstPassphrase.size)
        assertTrue(keyFile.exists())

        val storedBytes = keyFile.readBytes()
        assertFalse(
            "Stored key file must not contain plaintext passphrase",
            storedBytes.containsSubarray(firstPassphrase)
        )

        val secondProvider = DatabaseKeyProvider(keyFile, wrapper)
        val secondPassphrase = secondProvider.getOrCreatePassphrase()
        assertArrayEquals(firstPassphrase, secondPassphrase)

        // Zeroing a caller's copy must not affect subsequent reads from disk.
        firstPassphrase.fill(0)
        val thirdPassphrase = secondProvider.getOrCreatePassphrase()
        assertArrayEquals(secondPassphrase, thirdPassphrase)
    }

    @Test(expected = IOException::class)
    fun getOrCreatePassphrase_rejectsTruncatedKeyFile() {
        val keyFile = File(tempFolder.root, DatabaseKeyProvider.KEY_FILE_NAME)
        keyFile.writeBytes(byteArrayOf(1))

        DatabaseKeyProvider(keyFile, InMemoryAesGcmKeyWrapper()).getOrCreatePassphrase()
    }

    @Test(expected = IOException::class)
    fun getOrCreatePassphrase_rejectsUnsupportedFormatVersion() {
        val keyFile = File(tempFolder.root, DatabaseKeyProvider.KEY_FILE_NAME)
        keyFile.writeBytes(byteArrayOf(99, 12) + ByteArray(32))

        DatabaseKeyProvider(keyFile, InMemoryAesGcmKeyWrapper()).getOrCreatePassphrase()
    }

    @Test(expected = GeneralSecurityException::class)
    fun getOrCreatePassphrase_rejectsTamperedCiphertext() {
        val wrapper = InMemoryAesGcmKeyWrapper()
        val keyFile = File(tempFolder.root, DatabaseKeyProvider.KEY_FILE_NAME)
        val provider = DatabaseKeyProvider(keyFile, wrapper)
        provider.getOrCreatePassphrase()

        val tampered = keyFile.readBytes()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        keyFile.writeBytes(tampered)

        provider.getOrCreatePassphrase()
    }

    private fun ByteArray.containsSubarray(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        for (i in 0..(size - needle.size)) {
            var match = true
            for (j in needle.indices) {
                if (this[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return true
        }
        return false
    }
}

private class InMemoryAesGcmKeyWrapper : KeyWrapper {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply {
        init(256, SecureRandom())
    }.generateKey()

    override fun encrypt(plaintext: ByteArray): WrappedSecret {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return WrappedSecret(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
    }

    override fun decrypt(wrapped: WrappedSecret): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, wrapped.iv))
        return cipher.doFinal(wrapped.ciphertext)
    }
}
