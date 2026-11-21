package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.MealRepository
import fyi.morsel.data.RoomTransactionRunner
import java.io.File
import java.security.KeyStore
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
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
