package fyi.morsel.data.db

import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DatabaseKeyProviderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val keks = InMemoryKeyEncryptionKeys()
    private lateinit var keyFile: File
    private lateinit var pendingFile: File
    private lateinit var databaseFile: File

    @Before
    fun setUp() {
        keyFile = File(tempFolder.root, DatabaseKeyProvider.KEY_FILE_NAME)
        pendingFile = File(tempFolder.root, "${DatabaseKeyProvider.KEY_FILE_NAME}.pending")
        databaseFile = File(tempFolder.root, "morsel.db")
    }

    private fun provider() = DatabaseKeyProvider(
        keyFile = WrappedKeyFile(lazyOf(keyFile), DatabaseKeyProvider.KEY_DOMAIN, keks),
        pendingKeyFile = WrappedKeyFile(lazyOf(pendingFile), DatabaseKeyProvider.KEY_DOMAIN, keks),
        databaseFile = lazyOf(databaseFile)
    )

    @Test
    fun getOrCreateKey_persistsWrappedKeyAndReturnsSameValueAcrossInstances() {
        val first = provider().getOrCreateKey()
        assertEquals(DatabaseKeyProvider.KEY_BYTES, first.size)
        assertTrue(keyFile.exists())

        val second = provider().getOrCreateKey()
        assertArrayEquals(first, second)

        // Zeroing a caller's copy must not affect subsequent reads.
        first.fill(0)
        assertArrayEquals(second, provider().getOrCreateKey())
    }

    @Test
    fun getOrCreateKey_failsClosedInsteadOfReplacingKeyOfExistingDatabase() {
        databaseFile.writeBytes(byteArrayOf(1, 2, 3))

        assertThrows(UnrecoverableKeyException::class.java) { provider().getOrCreateKey() }
        assertFalse("A new key must never be minted for an existing database", keyFile.exists())
    }

    @Test
    fun getOrCreateKey_createsKeyWhenDatabaseFileIsStillEmpty() {
        // SQLite creates the file before the first connection is keyed.
        databaseFile.createNewFile()

        assertEquals(DatabaseKeyProvider.KEY_BYTES, provider().getOrCreateKey().size)
    }

    @Test
    fun rotateKek_isRefusedWhileRekeyIsPending() {
        val provider = provider()
        provider.getOrCreateKey()
        provider.beginRotation()

        // The pending key is wrapped under the current KEK, which a KEK rotation would delete.
        assertThrows(IllegalStateException::class.java) { provider.rotateKek() }
        assertTrue(keks.keys.containsKey(1))
    }

    @Test
    fun rotation_commitReplacesKeyAndAbandonKeepsIt() {
        val provider = provider()
        val original = provider.getOrCreateKey()

        val abandoned = provider.beginRotation()
        assertArrayEquals(abandoned, provider.pendingKey())
        provider.abandonRotation()
        assertFalse(provider.hasPendingRotation())
        assertArrayEquals(original, provider.getOrCreateKey())

        val next = provider.beginRotation()
        provider.commitRotation()
        assertFalse(pendingFile.exists())
        assertArrayEquals(next, provider.getOrCreateKey())
        assertFalse(original.contentEquals(next))
    }
}
