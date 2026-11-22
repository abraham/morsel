package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.data.EncryptionTestFixture
import fyi.morsel.data.MealRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedSecret
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MorselDatabaseTest {
    private lateinit var context: Context
    private lateinit var fixture: EncryptionTestFixture
    private lateinit var dbName: String
    private lateinit var keyFile: File
    private lateinit var keyProvider: DatabaseKeyProvider
    private var database: MorselDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fixture = EncryptionTestFixture(context)
        dbName = fixture.databaseName
        keyFile = fixture.databaseKeyFile
        keyProvider = fixture.databaseKeyProvider()
        database = MorselDatabase.create(context, keyProvider, databaseName = dbName)
    }

    @After
    fun tearDown() {
        database?.close()
        fixture.cleanUp()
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

        val keyWrapper = ThreadRecordingKeks(fixture.databaseKeks)
        val provider = fixture.databaseKeyProvider(keyWrapper)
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

    @Test
    fun everyConnection_usesRawKeyModeAndAntiLeakagePragmas() {
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO meals (description, eaten_at, created_at, updated_at) VALUES ('Raw', 1, 1, 1)"
        )
        assertConnectionPragmas()
        // Pragmas are per connection, so they must be reapplied when the connection is reopened.
        helper.close()
        assertConnectionPragmas()
        helper.close()

        val key = keyProvider.getOrCreateKey()
        try {
            // Raw-key mode: the key spec opens the file directly; the same bytes as a passphrase don't.
            assertTrue(opensWith(rawKeySpec(key)))
            assertFalse(opensWith(key.copyOf()))
        } finally {
            key.fill(0)
        }
    }

    @Test
    fun missingKek_failsClosedWithoutDeletingDataOrMintingKeys() = runTest {
        database!!.mealDao().insertMeal(MealEntity(description = "Kept", eatenAt = 1, createdAt = 1, updatedAt = 1))
        database!!.close()
        val keyFileBefore = keyFile.readBytes()

        fixture.databaseKeks.deleteAll()
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)
        val error = assertThrows(Exception::class.java) { database!!.openHelper.writableDatabase }
        assertNotNull(generateSequence<Throwable>(error) { it.cause }.firstOrNull { it is UnrecoverableKeyException })

        assertTrue(context.getDatabasePath(dbName).exists())
        assertArrayEquals(keyFileBefore, keyFile.readBytes())
    }

    @Test
    fun rotateDatabaseKey_rekeysDatabaseAndKeepsData() = runTest {
        // Uses the raw helper, like reopeningConnection_rekeysAfterFirstConnectionWasKeyed, so closing the
        // helper below doesn't pull the connection out from under Room.
        val db = database!!
        val helper = db.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO meals (description, eaten_at, created_at, updated_at) VALUES ('Rotated', 1, 1, 1)"
        )
        val oldKey = keyProvider.getOrCreateKey()

        db.rotateDatabaseKey()

        val newKey = keyProvider.getOrCreateKey()
        assertFalse(oldKey.contentEquals(newKey))
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        // Reopening keys the new connection from the rotated key.
        helper.close()
        assertEquals(
            1,
            helper.writableDatabase.query("SELECT COUNT(*) FROM meals").use {
                it.moveToFirst()
                it.getInt(0)
            }
        )
        db.close()
        assertFalse(opensWith(rawKeySpec(oldKey)))
        assertTrue(opensWith(rawKeySpec(newKey)))

        // A fresh instance (next app launch) opens with the rotated key too.
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)
        assertEquals(1, database!!.mealDao().observeMealsWithPhotos().first().size)
    }

    @Test
    fun interruptedRotationBeforeRekey_isAbandonedOnNextOpen() = runTest {
        database!!.mealDao().insertMeal(MealEntity(description = "Safe", eatenAt = 1, createdAt = 1, updatedAt = 1))
        database!!.close()
        val committedKey = keyProvider.getOrCreateKey()

        // Power loss right after the pending key was written, before PRAGMA rekey ran.
        keyProvider.beginRotation().fill(0)
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.mealDao().observeMealsWithPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(committedKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun interruptedRotationAfterRekey_isCommittedOnNextOpen() = runTest {
        database!!.mealDao().insertMeal(MealEntity(description = "Safe", eatenAt = 1, createdAt = 1, updatedAt = 1))
        database!!.close()
        val committedKey = keyProvider.getOrCreateKey()

        // Power loss after the database was rekeyed but before the pending key file was committed.
        val pendingKey = keyProvider.beginRotation()
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(dbName).path,
            rawKeySpec(committedKey),
            null,
            SQLiteDatabase.OPEN_READWRITE,
            null,
            null
        ).use { it.changePassword(rawKeySpec(pendingKey)) }
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.mealDao().observeMealsWithPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(pendingKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun unreadablePendingKey_isOnlyDiscardedOnceCommittedKeyOpensDatabase() = runTest {
        database!!.mealDao().insertMeal(MealEntity(description = "Safe", eatenAt = 1, createdAt = 1, updatedAt = 1))
        database!!.close()
        fixture.pendingDatabaseKeyFile.writeBytes(byteArrayOf(1, 0, 1, 12) + ByteArray(40))

        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.mealDao().observeMealsWithPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
    }

    private fun assertConnectionPragmas() {
        val db = database!!.openHelper.writableDatabase
        assertEquals("1", db.pragma("secure_delete"))
        assertEquals("2", db.pragma("temp_store"))
        assertEquals("1", db.pragma("cipher_memory_security"))
        assertEquals("HMAC_SHA512", db.pragma("cipher_hmac_algorithm"))
        assertEquals("4096", db.pragma("cipher_page_size"))
        assertEquals("truncate", db.pragma("journal_mode"))
    }

    private fun androidx.sqlite.db.SupportSQLiteDatabase.pragma(name: String): String =
        query("PRAGMA $name").use { cursor ->
            assertTrue("PRAGMA $name returned no rows", cursor.moveToFirst())
            cursor.getString(0)
        }

    private fun opensWith(keySpec: ByteArray): Boolean = try {
        SQLiteDatabase.openDatabase(
            context.getDatabasePath(dbName).path,
            keySpec,
            null,
            SQLiteDatabase.OPEN_READONLY,
            null,
            null
        ).use { db -> db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() } }
    } catch (_: android.database.sqlite.SQLiteException) {
        false
    }

    private fun rawKeySpec(key: ByteArray) =
        ByteArray(SqlCipherKeying.RAW_KEY_SPEC_BYTES).also { SqlCipherKeying.encodeRawKeySpec(key, it) }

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

private class ThreadRecordingKeks(private val delegate: KeyEncryptionKeys) : KeyEncryptionKeys by delegate {
    val callsOnMainThread = CopyOnWriteArrayList<Boolean>()

    override fun wrap(version: Int, plaintext: ByteArray, associatedData: ByteArray): WrappedSecret {
        callsOnMainThread.add(Looper.myLooper() == Looper.getMainLooper())
        return delegate.wrap(version, plaintext, associatedData)
    }

    override fun unwrap(version: Int, wrapped: WrappedSecret, associatedData: ByteArray): ByteArray {
        callsOnMainThread.add(Looper.myLooper() == Looper.getMainLooper())
        return delegate.unwrap(version, wrapped, associatedData)
    }
}
