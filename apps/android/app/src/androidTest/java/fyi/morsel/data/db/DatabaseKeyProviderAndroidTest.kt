package fyi.morsel.data.db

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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseKeyProviderAndroidTest {
    private lateinit var fixture: EncryptionTestFixture

    @Before
    fun setUp() {
        fixture = EncryptionTestFixture(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        fixture.cleanUp()
    }

    @Test
    fun keystoreWrappedKey_isStableAcrossInstancesAndSurvivesKekRotation() {
        val first = fixture.databaseKeyProvider().getOrCreateKey()
        assertEquals(DatabaseKeyProvider.KEY_BYTES, first.size)
        assertTrue(fixture.databaseKeyFile.exists())
        assertArrayEquals(first, fixture.databaseKeyProvider().getOrCreateKey())

        assertEquals(2, fixture.databaseKeyProvider().rotateKek())

        // Only the KEK changed: the database key itself (and so the database) is untouched.
        assertArrayEquals(first, fixture.databaseKeyProvider().getOrCreateKey())
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(keyStore.containsAlias("${fixture.databaseKekPrefix}.v1"))
        assertTrue(keyStore.containsAlias("${fixture.databaseKekPrefix}.v2"))
        first.fill(0)
    }

    @Test
    fun corruptedIvLength_failsClosedAsUnrecoverable() {
        fixture.databaseKeyProvider().getOrCreateKey().fill(0)
        val envelope = fixture.databaseKeyFile.readBytes()
        // Byte 3 is the IV length; Keystore only accepts 12-byte GCM IVs.
        fixture.databaseKeyFile.writeBytes(envelope.copyOf().also { it[3] = 11 })

        assertThrows(UnrecoverableKeyException::class.java) { fixture.databaseKeyProvider().getOrCreateKey() }
    }
}
