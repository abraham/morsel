package fyi.morsel.data.crypto

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WrappedKeyFileTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val keks = InMemoryKeyEncryptionKeys()
    private val secret = ByteArray(32) { it.toByte() }

    private fun keyFile(domain: String = "test-key") =
        WrappedKeyFile(lazyOf(File(tempFolder.root, "secret.key")), domain, keks)

    @Test
    fun write_storesVersionedEnvelopeWithoutPlaintext() {
        val file = keyFile()
        file.write(secret)

        val bytes = file.file.readBytes()
        assertEquals("format version", 1, bytes[0].toInt())
        assertEquals("KEK version, big-endian u16", 1, (bytes[1].toInt() shl 8) or bytes[2].toInt())
        assertEquals("IV length", 12, bytes[3].toInt())
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains(String(secret, Charsets.ISO_8859_1)))
        assertArrayEquals(secret, file.read())
    }

    @Test
    fun read_failsClosedOnMalformedEnvelopes() {
        val file = keyFile()
        file.write(secret)
        val valid = file.file.readBytes()

        val malformed = listOf(
            "truncated header" to byteArrayOf(1, 0),
            "unsupported format" to valid.copyOf().also { it[0] = 2 },
            "KEK version zero" to valid.copyOf().also {
                it[1] = 0
                it[2] = 0
            },
            "empty IV" to valid.copyOf().also { it[3] = 0 },
            "ciphertext shorter than a GCM tag" to valid.copyOf(4 + 12 + 15),
            "tampered ciphertext" to valid.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        )
        for ((case, bytes) in malformed) {
            file.file.writeBytes(bytes)
            assertThrows(case, UnrecoverableKeyException::class.java) { file.read() }
        }
    }

    @Test
    fun read_rejectsEnvelopeFromAnotherDomain() {
        keyFile(domain = "photo-keyset").write(secret)

        // The AAD binds the domain, so a photo keyset envelope can't be passed off as a database key.
        assertThrows(UnrecoverableKeyException::class.java) { keyFile(domain = "db-key").read() }
    }

    @Test
    fun read_failsClosedWhenKekIsMissing() {
        val file = keyFile()
        file.write(secret)
        keks.deleteAll()

        assertThrows(UnrecoverableKeyException::class.java) { file.read() }
    }

    @Test
    fun rotateKek_rewrapsUnderNextKekAndDeletesOldOne() {
        val file = keyFile()
        file.write(secret)
        val before = file.file.readBytes()

        assertEquals(2, file.rotateKek())

        assertEquals(2, file.kekVersion())
        assertFalse(before.contentEquals(file.file.readBytes()))
        assertFalse(keks.keys.containsKey(1))
        assertTrue(keks.keys.containsKey(2))
        assertArrayEquals(secret, file.read())
    }
}
