package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.os.Looper
import androidx.room.testing.MigrationTestHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.data.EncryptionTestFixture
import fyi.morsel.data.ItemRepository
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedSecret
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MorselDatabaseTest {
    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        MorselDatabase::class.java
    )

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
    fun migrate1To2_preservesMealsPhotosAndDraftsAsFoodItemsWithValidUuids() {
        val migrationDbName = "migration-1-to-2-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 1).apply {
                execSQL(
                    "INSERT INTO meals (id, description, eaten_at, created_at, updated_at) " +
                        "VALUES (10, 'Avocado toast', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO meals (id, description, eaten_at, created_at, updated_at) " +
                        "VALUES (11, 'Ramen', 2000, 2001, 2002)"
                )
                execSQL(
                    "INSERT INTO meal_photos (id, meal_id, file_name, position, created_at) " +
                        "VALUES (1, 10, 'toast-0.enc', 0, 1001)"
                )
                execSQL(
                    "INSERT INTO meal_photos (id, meal_id, file_name, position, created_at) " +
                        "VALUES (2, 10, 'toast-1.enc', 1, 1001)"
                )
                execSQL(
                    "INSERT INTO meal_drafts (id, meal_id, description, eaten_at, initial_eaten_at, updated_at) " +
                        "VALUES ('draft-1', 11, 'Spicy ramen', 2100, 2000, 2200)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                2,
                true,
                MorselDatabase.MIGRATION_1_2
            )

            val uuids = ArrayList<String>()
            migrated.query(
                "SELECT id, uuid, type, description, consumed_at, location_label, created_at, updated_at " +
                    "FROM items ORDER BY id ASC"
            ).use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                val firstUuid = cursor.getString(1)
                assertEquals(4, UUID.fromString(firstUuid).version())
                assertEquals(2, UUID.fromString(firstUuid).variant())
                uuids.add(firstUuid)
                assertEquals("FOOD", cursor.getString(2))
                assertEquals("Avocado toast", cursor.getString(3))
                assertEquals(1000L, cursor.getLong(4))
                assertTrue(cursor.isNull(5))
                assertEquals(1001L, cursor.getLong(6))
                assertEquals(1002L, cursor.getLong(7))

                assertTrue(cursor.moveToNext())
                assertEquals(11L, cursor.getLong(0))
                val secondUuid = cursor.getString(1)
                assertEquals(4, UUID.fromString(secondUuid).version())
                assertEquals(2, UUID.fromString(secondUuid).variant())
                uuids.add(secondUuid)
                assertEquals("FOOD", cursor.getString(2))
                assertEquals("Ramen", cursor.getString(3))
                assertEquals(2000L, cursor.getLong(4))
            }
            assertNotEquals(uuids[0], uuids[1])

            migrated.query("SELECT item_id, file_name, position FROM item_photos ORDER BY position ASC").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                assertEquals("toast-0.enc", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertTrue(cursor.moveToNext())
                assertEquals(10L, cursor.getLong(0))
                assertEquals("toast-1.enc", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
            }

            migrated.query(
                "SELECT id, item_id, type, description, consumed_at, initial_consumed_at, location_label, updated_at " +
                    "FROM item_drafts"
            ).use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("draft-1", cursor.getString(0))
                assertEquals(11L, cursor.getLong(1))
                assertEquals("FOOD", cursor.getString(2))
                assertEquals("Spicy ramen", cursor.getString(3))
                assertEquals(2100L, cursor.getLong(4))
                assertEquals(2000L, cursor.getLong(5))
                assertNull(cursor.getString(6))
                assertEquals(2200L, cursor.getLong(7))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun databaseFileOnDisk_isEncryptedAndNotPlainSqlite() = runTest {
        val db = database!!
        val repository = ItemRepository(
            itemDao = db.itemDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)
        )
        repository.createItem(description = "Encrypted burrito bowl")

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
        val dao = db.itemDao()
        val now = 1_795_200_000_000L

        val olderItemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Coffee",
                consumedAt = now - 60_000L,
                createdAt = now,
                updatedAt = now
            )
        )
        val newerItemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000002",
                description = "Pasta",
                consumedAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPhotos(
            listOf(
                ItemPhotoEntity(itemId = newerItemId, fileName = "p1.enc", position = 0, createdAt = now),
                ItemPhotoEntity(itemId = newerItemId, fileName = "p2.enc", position = 1, createdAt = now)
            )
        )

        val items = dao.observeItemsWithPhotos().first()
        assertEquals(listOf(newerItemId, olderItemId), items.map { it.item.id })
        assertEquals(2, items.first().photos.size)

        // Close and reopen to verify key persistence and decryption across sessions.
        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedItem = reopened.itemDao().getItemWithPhotos(newerItemId)!!
        assertEquals("Pasta", reopenedItem.item.description)
        assertEquals(2, reopenedItem.photos.size)

        // Deleting parent item cascades to item_photos.
        reopened.itemDao().deleteItemById(newerItemId)
        assertTrue(reopened.itemDao().getAllPhotoFileNames().isEmpty())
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

        database!!.itemDao().getAllPhotoFileNames()

        assertTrue(keyFile.exists())
        assertEquals(listOf(false), keyWrapper.callsOnMainThread)
    }

    @Test
    fun reopeningConnection_rekeysAfterFirstConnectionWasKeyed() = runTest {
        // Uses the raw helper rather than DAOs so no Room background work (e.g. invalidation
        // refreshes after a write) races with closing the helper underneath it.
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO items (uuid, type, description, consumed_at, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 'FOOD', 'Rekey', 1, 1, 1)"
        )

        // Every new SQLCipher connection is keyed from the same passphrase buffer, so reopening
        // fails with "file is not a database" if the buffer was left wiped by the first connection.
        helper.close()
        val count = helper.writableDatabase.query("SELECT COUNT(*) FROM items").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, count)
    }

    @Test
    fun everyConnection_usesRawKeyModeAndAntiLeakagePragmas() {
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO items (uuid, type, description, consumed_at, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 'FOOD', 'Raw', 1, 1, 1)"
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
        database!!.itemDao().insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Kept",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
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
            "INSERT INTO items (uuid, type, description, consumed_at, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 'FOOD', 'Rotated', 1, 1, 1)"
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
            helper.writableDatabase.query("SELECT COUNT(*) FROM items").use {
                it.moveToFirst()
                it.getInt(0)
            }
        )
        db.close()
        assertFalse(opensWith(rawKeySpec(oldKey)))
        assertTrue(opensWith(rawKeySpec(newKey)))

        // A fresh instance (next app launch) opens with the rotated key too.
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)
        assertEquals(1, database!!.itemDao().observeItemsWithPhotos().first().size)
    }

    @Test
    fun interruptedRotationBeforeRekey_isAbandonedOnNextOpen() = runTest {
        database!!.itemDao().insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Safe",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        database!!.close()
        val committedKey = keyProvider.getOrCreateKey()

        // Power loss right after the pending key was written, before PRAGMA rekey ran.
        keyProvider.beginRotation().fill(0)
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.itemDao().observeItemsWithPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(committedKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun interruptedRotationAfterRekey_isCommittedOnNextOpen() = runTest {
        database!!.itemDao().insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Safe",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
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

        assertEquals(1, database!!.itemDao().observeItemsWithPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(pendingKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun unreadablePendingKey_isOnlyDiscardedOnceCommittedKeyOpensDatabase() = runTest {
        database!!.itemDao().insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Safe",
                consumedAt = 1,
                createdAt = 1,
                updatedAt = 1
            )
        )
        database!!.close()
        fixture.pendingDatabaseKeyFile.writeBytes(byteArrayOf(1, 0, 1, 12) + ByteArray(40))

        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.itemDao().observeItemsWithPhotos().first().size)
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
    fun itemPhotos_enforceUniqueItemIdAndPosition() = runTest {
        val dao = database!!.itemDao()
        val now = 1_795_200_000_000L
        val itemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                description = "Soup",
                consumedAt = now,
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPhotos(
            listOf(
                ItemPhotoEntity(itemId = itemId, fileName = "a.enc", position = 0, createdAt = now),
                ItemPhotoEntity(itemId = itemId, fileName = "b.enc", position = 0, createdAt = now)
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
