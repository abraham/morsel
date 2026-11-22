package fyi.morsel.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.db.DatabaseKeyProvider
import fyi.morsel.data.db.ItemEntity
import fyi.morsel.data.db.MorselDatabase
import fyi.morsel.data.photo.TinkStreamingPhotoCipher
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedStorageAndroidTest {
    private lateinit var context: Context
    private lateinit var fixture: EncryptionTestFixture
    private var database: MorselDatabase? = null
    private lateinit var storage: EncryptedStorage

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fixture = EncryptionTestFixture(context)
        val keyProvider = fixture.databaseKeyProvider()
        val keysets = fixture.photoKeysetSource()
        val cipher = TinkStreamingPhotoCipher(keysets)
        // Mirrors AppContainer's wiring.
        storage = EncryptedStorage(
            openDatabase = { database(keyProvider).openHelper.writableDatabase },
            loadPhotoKeys = { cipher.warmUp() },
            wipe = {
                closeDatabase()
                context.deleteDatabase(fixture.databaseName)
                keyProvider.destroy()
                keysets.destroy()
                cipher.reset()
                fixture.photosDir.deleteRecursively()
            }
        )
    }

    @After
    fun tearDown() {
        closeDatabase()
        fixture.cleanUp()
    }

    private fun database(keyProvider: DatabaseKeyProvider = fixture.databaseKeyProvider()) =
        database ?: MorselDatabase.create(context, keyProvider, fixture.databaseName).also { database = it }

    private fun closeDatabase() {
        database?.close()
        database = null
    }

    @Test
    fun lostDatabaseKek_failsClosedUntilUserResets() = runTest {
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)
        database().itemDao().insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Lost",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        // As if the app restarted after the Keystore lost the KEK.
        closeDatabase()

        fixture.databaseKeks.deleteAll()
        storage.check()

        assertEquals(StorageStatus.Failed(unrecoverable = true), storage.status.value)
        assertTrue("Nothing is deleted without the user's say-so", fixture.databaseFile.exists())

        storage.reset()

        assertEquals(StorageStatus.Ready, storage.status.value)
        val dao = database().itemDao()
        assertTrue(dao.observeItemsWithPhotos().first().isEmpty())
        dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000002",
                description = "Fresh start",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        assertEquals(1, dao.observeItemsWithPhotos().first().size)
    }

    @Test
    fun missingPhotoKeysetWithExistingPhotos_isUnrecoverable() = runTest {
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)
        fixture.photosDir.mkdirs()
        File(fixture.photosDir, "photo.enc").writeBytes(byteArrayOf(1))
        fixture.photoKeysetFile.delete()

        val freshCipher = TinkStreamingPhotoCipher(fixture.photoKeysetSource())
        val photoOnlyStorage = EncryptedStorage(openDatabase = {}, loadPhotoKeys = { freshCipher.warmUp() }, wipe = {})
        photoOnlyStorage.check()

        assertEquals(StorageStatus.Failed(unrecoverable = true), photoOnlyStorage.status.value)
        assertTrue(File(fixture.photosDir, "photo.enc").exists())
    }
}
