package fyi.morsel.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EncryptionTestFixture
import fyi.morsel.data.crypto.UnrecoverableKeyException
import java.security.KeyStore
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncKeyManagerAndroidTest {
    private lateinit var fixture: EncryptionTestFixture

    private val vaultId = "550e8400-e29b-41d4-a716-446655440000"
    private val deviceId = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
    private val vaultKey = ByteArray(32) { (it * 3 + 5).toByte() }
    private val baseUrl = "https://dav.example.com/morsel/"

    @Before
    fun setUp() {
        fixture = EncryptionTestFixture(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        fixture.cleanUp()
    }

    @Test
    fun androidKeystoreWrappedSyncKey_roundTripsSurvivesKekRotationAndHidesPlaintext() {
        val manager = fixture.syncKeyManager()
        assertFalse(manager.hasBundle())
        assertNull(manager.read())

        SyncWebDavCredentials.fromStrings(baseUrl, "alice", "super-secret-app-password-99").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { bundle ->
                manager.write(bundle)
            }
        }

        assertTrue(fixture.syncKeyFile.exists())
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))

        // Plaintext credentials and URL must never appear in the wrapped file on disk.
        val rawOnDisk = fixture.syncKeyFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawOnDisk.contains("dav.example.com"))
        assertFalse(rawOnDisk.contains("alice"))
        assertFalse(rawOnDisk.contains("super-secret-app-password-99"))

        // A fresh SyncKeyManager instance unwraps the exact bundle.
        fixture.syncKeyManager().withBundle { unwrapped ->
            assertEquals(vaultId, unwrapped.vaultId)
            assertEquals(deviceId, unwrapped.deviceId)
            assertArrayEquals(vaultKey, unwrapped.vaultKeyCopy())
            assertEquals(baseUrl, unwrapped.webDav.baseUrl)
            assertEquals("alice", String(unwrapped.webDav.usernameCopy()))
            assertEquals("super-secret-app-password-99", String(unwrapped.webDav.passwordOrTokenCopy()))
        }

        // Rotate KEK v1 -> v2; bundle stays readable and v1 alias is deleted.
        assertEquals(2, fixture.syncKeyManager().rotateKek())
        assertFalse(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))
        assertTrue(keyStore.containsAlias("${fixture.syncKekPrefix}.v2"))
        fixture.syncKeyManager().withBundle { unwrapped ->
            assertArrayEquals(vaultKey, unwrapped.vaultKeyCopy())
            assertEquals("super-secret-app-password-99", String(unwrapped.webDav.passwordOrTokenCopy()))
        }
    }

    @Test
    fun tamperedSyncKeyFileOrDeletedKek_failsClosedAsUnrecoverable() {
        SyncWebDavCredentials.fromStrings(baseUrl, "alice", "token-1").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { fixture.syncKeyManager().write(it) }
        }

        val original = fixture.syncKeyFile.readBytes()
        val tampered = original.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        fixture.syncKeyFile.writeBytes(tampered)
        assertThrows(UnrecoverableKeyException::class.java) { fixture.syncKeyManager().read() }

        // Restore valid envelope, then delete the Keystore KEK -> fails closed.
        fixture.syncKeyFile.writeBytes(original)
        fixture.syncKeks.deleteAll()
        assertThrows(UnrecoverableKeyException::class.java) { fixture.syncKeyManager().read() }
    }

    @Test
    fun destroy_deletesSyncKeyFileAndKeystoreAliases() {
        SyncWebDavCredentials.fromStrings(baseUrl, "alice", "token-1").use { creds ->
            SyncSecretBundle(vaultId, vaultKey, deviceId, creds).use { fixture.syncKeyManager().write(it) }
        }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(fixture.syncKeyFile.exists())
        assertTrue(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))

        fixture.syncKeyManager().destroy()

        assertFalse(fixture.syncKeyFile.exists())
        assertFalse(keyStore.containsAlias("${fixture.syncKekPrefix}.v1"))
        assertFalse(fixture.syncKeyManager().hasBundle())
        assertNull(fixture.syncKeyManager().read())
    }
}
