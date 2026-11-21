package fyi.morsel.data.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.KeyStore
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseKeyProviderAndroidTest {
    private lateinit var context: Context
    private lateinit var keyAlias: String
    private lateinit var keyFile: File

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = UUID.randomUUID().toString()
        keyAlias = "fyi.morsel.test.keystore.$suffix"
        keyFile = File(context.noBackupFilesDir, "test_keystore_$suffix.key")
    }

    @After
    fun tearDown() {
        keyFile.delete()
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    @Test
    fun androidKeystoreKeyProvider_returnsConsistentPassphraseAcrossRuns() {
        val firstProvider = DatabaseKeyProvider(keyFile, AndroidKeystoreKeyWrapper(keyAlias))
        val firstPassphrase = firstProvider.getOrCreatePassphrase()
        assertEquals(DatabaseKeyProvider.PASSPHRASE_BYTES, firstPassphrase.size)
        assertTrue(keyFile.exists())

        val secondProvider = DatabaseKeyProvider(keyFile, AndroidKeystoreKeyWrapper(keyAlias))
        val secondPassphrase = secondProvider.getOrCreatePassphrase()
        assertArrayEquals(firstPassphrase, secondPassphrase)

        firstPassphrase.fill(0)
        secondPassphrase.fill(0)
    }
}
