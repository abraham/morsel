package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.data.MealRepository
import fyi.morsel.data.RoomTransactionRunner
import java.io.File
import java.security.KeyStore
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MorselDatabaseTest {
    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var keyAlias: String
    private lateinit var keyFile: File
    private lateinit var keyProvider: DatabaseKeyProvider
    private var database: MorselDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val suffix = UUID.randomUUID().toString()
        dbName = "test_morsel_$suffix.db"
        keyAlias = "fyi.morsel.test.db_key.$suffix"
        keyFile = File(context.noBackupFilesDir, "test_key_$suffix.key")
        keyProvider = DatabaseKeyProvider(
            keyFile = keyFile,
            keyWrapper = AndroidKeystoreKeyWrapper(keyAlias)
        )
        database = MorselDatabase.create(context, keyProvider, databaseName = dbName)
    }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(dbName)
        keyFile.delete()
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(keyAlias)) {
            keyStore.deleteEntry(keyAlias)
        }
    }

    @Test
    fun databaseFileOnDisk_isEncryptedAndNotPlainSqlite() = runTest {
        val db = database!!
        val repository = MealRepository(
            mealDao = db.mealDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)
        )
        repository.createMeal("Encrypted burrito bowl")

        val dbFile = context.getDatabasePath(dbName)
        assertTrue(dbFile.exists())
        val header = dbFile.inputStream().use { input ->
            ByteArray(16).also { input.read(it) }
        }
        val plainSqliteHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        assertFalse(
            "Encrypted SQLCipher file must not start with plain SQLite header",
            header.contentEquals(plainSqliteHeader)
        )
    }

    @Test
    fun daoQueries_enforceCascadeDeleteAndReopenWithSameKey() = runTest {
        val db = database!!
        val dao = db.mealDao()
        val now = 1_795_200_000_000L

        val olderMealId = dao.insertMeal(
            MealEntity(
                description = "Coffee",
                eatenAt = now - 60_000L,
                createdAt = now,
                updatedAt = now
            )
        )
        val newerMealId = dao.insertMeal(
            MealEntity(
                description = "Pasta",
                eatenAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPhotos(
            listOf(
                MealPhotoEntity(mealId = newerMealId, fileName = "p1.enc", position = 0, createdAt = now),
                MealPhotoEntity(mealId = newerMealId, fileName = "p2.enc", position = 1, createdAt = now)
            )
        )

        val meals = dao.observeMealsWithPhotos().first()
        assertEquals(listOf(newerMealId, olderMealId), meals.map { it.meal.id })
        assertEquals(2, meals.first().photos.size)

        // Close and reopen to verify key persistence and decryption across sessions.
        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedMeal = reopened.mealDao().getMealWithPhotos(newerMealId)!!
        assertEquals("Pasta", reopenedMeal.meal.description)
        assertEquals(2, reopenedMeal.photos.size)

        // Deleting parent meal cascades to meal_photos.
        reopened.mealDao().deleteMealById(newerMealId)
        assertTrue(reopened.mealDao().getAllPhotoFileNames().isEmpty())
    }

    @Test
    fun create_defersKeyLoadingUntilFirstQueryOffMainThread() = runTest {
        // setUp's database is never queried, so the deferred key file must not exist yet.
        database?.close()
        assertFalse(keyFile.exists())

        val keyWrapper = ThreadRecordingKeyWrapper(AndroidKeystoreKeyWrapper(keyAlias))
        val provider = DatabaseKeyProvider(keyFile = keyFile, keyWrapper = keyWrapper)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            database = MorselDatabase.create(context, provider, databaseName = dbName)
        }
        assertTrue(keyWrapper.callsOnMainThread.isEmpty())
        assertFalse(keyFile.exists())

        database!!.mealDao().getAllPhotoFileNames()

        assertTrue(keyFile.exists())
        assertEquals(listOf(false), keyWrapper.callsOnMainThread)
    }

    @Test
    fun reopeningConnection_rekeysAfterFirstConnectionWasKeyed() = runTest {
        // Uses the raw helper rather than DAOs so no Room background work (e.g. invalidation
        // refreshes after a write) races with closing the helper underneath it.
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO meals (description, eaten_at, created_at, updated_at) VALUES ('Rekey', 1, 1, 1)"
        )

        // Every new SQLCipher connection is keyed from the same passphrase buffer, so reopening
        // fails with "file is not a database" if the buffer was left wiped by the first connection.
        helper.close()
        val count = helper.writableDatabase.query("SELECT COUNT(*) FROM meals").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, count)
    }

    @Test(expected = SQLiteConstraintException::class)
    fun mealPhotos_enforceUniqueMealIdAndPosition() = runTest {
        val dao = database!!.mealDao()
        val now = 1_795_200_000_000L
        val mealId = dao.insertMeal(
            MealEntity(
                description = "Soup",
                eatenAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPhotos(
            listOf(
                MealPhotoEntity(mealId = mealId, fileName = "a.enc", position = 0, createdAt = now),
                MealPhotoEntity(mealId = mealId, fileName = "b.enc", position = 0, createdAt = now)
            )
        )
    }
}

private class ThreadRecordingKeyWrapper(private val delegate: KeyWrapper) : KeyWrapper {
    val callsOnMainThread = CopyOnWriteArrayList<Boolean>()

    override fun encrypt(plaintext: ByteArray): WrappedSecret {
        callsOnMainThread.add(Looper.myLooper() == Looper.getMainLooper())
        return delegate.encrypt(plaintext)
    }

    override fun decrypt(wrapped: WrappedSecret): ByteArray {
        callsOnMainThread.add(Looper.myLooper() == Looper.getMainLooper())
        return delegate.decrypt(wrapped)
    }
}
