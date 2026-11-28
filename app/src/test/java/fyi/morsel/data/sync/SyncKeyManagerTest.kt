package fyi.morsel.data.sync

import fyi.morsel.data.crypto.InMemoryKeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SyncKeyManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val deviceId = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val vaultKey = ByteArray(32) { (it + 1).toByte() }
    private val baseUrl = "https://files.example.com/dav/morsel/"

    private fun createManager(
        file: File = File(tempFolder.root, SyncKeyManager.KEY_FILE_NAME),
        keks: InMemoryKeyEncryptionKeys = InMemoryKeyEncryptionKeys()
    ): Pair<SyncKeyManager, InMemoryKeyEncryptionKeys> {
        val wrapped = WrappedKeyFile(lazyOf(file), SyncKeyManager.KEY_DOMAIN, keks)
        return SyncKeyManager(wrapped) to keks
    }

    @Test
    fun writeAndRead_roundTripsBundleAndZeroesBuffersOnClose() {
        val keyFile = File(tempFolder.root, SyncKeyManager.KEY_FILE_NAME)
        val (manager, _) = createManager(file = keyFile)
        assertFalse(manager.hasBundle())
        assertNull(manager.read())

        val creds = SyncWebDavCredentials.fromStrings(baseUrl, "abraham", "app-token-secret-123")
        val bundle = SyncSecretBundle(vaultId, vaultKey, deviceId, creds)
        creds.close()
        bundle.use { manager.write(it) }
        assertTrue(bundle.allSecretsZeroed())
        assertTrue(manager.hasBundle())

        // On-disk wrapped file must not contain plaintext URL, username, password, or vaultKey.
        val rawText = keyFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawText.contains("files.example.com"))
        assertFalse(rawText.contains("abraham"))
        assertFalse(rawText.contains("app-token-secret-123"))

        var observedBundle: SyncSecretBundle? = null
        val derivedPointerMac = manager.withBundle { unwrapped ->
            observedBundle = unwrapped
            assertEquals(vaultId, unwrapped.vaultId)
            assertEquals(deviceId, unwrapped.deviceId)
            assertArrayEquals(vaultKey, unwrapped.vaultKeyCopy())
            assertEquals(baseUrl, unwrapped.webDav.baseUrl)
            assertEquals("abraham", String(unwrapped.webDav.usernameCopy()))
            assertEquals("app-token-secret-123", String(unwrapped.webDav.passwordOrTokenCopy()))
            unwrapped.deriveVaultKeys().use { it.computeVaultPointerMac() }
        }
        assertNotNull(derivedPointerMac)
        assertTrue(observedBundle!!.allSecretsZeroed())
        assertThrows(IllegalStateException::class.java) { observedBundle!!.vaultKeyCopy() }
    }

    @Test
    fun updateWebDavCredentialsAndRotateKek_preserveVaultIdentityAndKeys() {
        val (manager, keks) = createManager()
        SyncWebDavCredentials.fromStrings(baseUrl, "user1", "pass1").use { initialCreds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, initialCreds).use { manager.write(it) }
        }

        val newUrl = "https://nextcloud.example.org/remote.php/dav/files/user2/morsel/"
        SyncWebDavCredentials.fromStrings(newUrl, "user2", "rotated-token-456").use { rotatedCreds ->
            manager.updateWebDavCredentials(rotatedCreds)
        }
        assertEquals(2, manager.rotateKek())
        assertFalse(keks.keys.containsKey(1))
        assertTrue(keks.keys.containsKey(2))

        manager.withBundle { unwrapped ->
            assertEquals(vaultId, unwrapped.vaultId)
            assertEquals(deviceId, unwrapped.deviceId)
            assertArrayEquals(vaultKey, unwrapped.vaultKeyCopy())
            assertEquals(newUrl, unwrapped.webDav.baseUrl)
            assertEquals("user2", String(unwrapped.webDav.usernameCopy()))
            assertEquals("rotated-token-456", String(unwrapped.webDav.passwordOrTokenCopy()))
        }
    }

    @Test
    fun domainBindingAndCorruptedPayloads_failClosedAsUnrecoverable() {
        val file = File(tempFolder.root, SyncKeyManager.KEY_FILE_NAME)
        val keks = InMemoryKeyEncryptionKeys()

        // A wrapped file written under another domain ("db-key") cannot be replayed as "sync-state".
        val wrongDomainFile = WrappedKeyFile(lazyOf(file), "db-key", keks)
        wrongDomainFile.write(ByteArray(96) { 7 })
        val manager = SyncKeyManager(WrappedKeyFile(lazyOf(file), SyncKeyManager.KEY_DOMAIN, keks))
        assertThrows(UnrecoverableKeyException::class.java) { manager.read() }

        // A valid envelope wrapping a corrupted/truncated bundle payload fails closed with UnrecoverableKeyException.
        val rightDomainFile = WrappedKeyFile(lazyOf(file), SyncKeyManager.KEY_DOMAIN, keks)
        rightDomainFile.write(byteArrayOf(1, 2, 3))
        assertThrows(UnrecoverableKeyException::class.java) { manager.read() }

        // Wrong bundle version fails closed.
        rightDomainFile.write(ByteArray(80).apply { this[0] = 99 })
        assertThrows(UnrecoverableKeyException::class.java) { manager.read() }

        // Valid bundle whose KEK was destroyed fails closed.
        SyncWebDavCredentials.fromStrings(baseUrl, "u", "p").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { manager.write(it) }
        }
        keks.deleteAll()
        assertThrows(UnrecoverableKeyException::class.java) { manager.read() }
    }

    @Test
    fun webDavValidation_rejectsCleartextEmbeddedCredentialsAndMalformedUrls() {
        for (
        invalid in listOf(
            "",
            "   ",
            "http://files.example.com/dav/",
            "https://user:pass@files.example.com/dav/",
            "https://files.example.com/dav/?foo=bar",
            "https://files.example.com/dav/#frag",
            "https:///missing-host",
            "not a url"
        )
        ) {
            assertThrows("Expected rejection for '$invalid'", IllegalArgumentException::class.java) {
                SyncWebDavCredentials.validateBaseUrl(invalid)
            }
        }
    }

    @Test
    fun destroy_removesKeyFileAndAllKeks() {
        val file = File(tempFolder.root, SyncKeyManager.KEY_FILE_NAME)
        val (manager, keks) = createManager(file = file)
        SyncWebDavCredentials.fromStrings(baseUrl, "u", "p").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { manager.write(it) }
        }
        assertTrue(file.exists())
        assertTrue(keks.keys.containsKey(1))

        manager.destroy()
        assertFalse(file.exists())
        assertFalse(keks.keys.containsKey(1))
        assertFalse(manager.hasBundle())
        assertNull(manager.read())
    }
}
