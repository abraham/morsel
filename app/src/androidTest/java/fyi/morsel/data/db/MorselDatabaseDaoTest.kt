package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.data.EncryptionTestFixture
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.NewItemInput
import fyi.morsel.data.PlannedEntryRepository
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.RoomTransactionRunner
import fyi.morsel.data.autocomplete.RoomPersonalFoodHistorySource
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedSecret
import fyi.morsel.data.goals.GoalCategory
import fyi.morsel.data.goals.GoalInput
import fyi.morsel.data.goals.GoalOperator
import fyi.morsel.data.goals.GoalPeriod
import fyi.morsel.data.goals.GoalRepository
import fyi.morsel.data.goals.GoalStatus
import fyi.morsel.data.goals.GoalTargetUnit
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.shopping.OrganizedShoppingItem
import fyi.morsel.data.shopping.OrganizedShoppingList
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListOrganizerMode
import fyi.morsel.data.shopping.ShoppingListRepository
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.data.signals.SignalEventRepository
import fyi.morsel.data.signals.SignalEventType
import fyi.morsel.data.sync.Hlc
import fyi.morsel.data.sync.PersistentHlcClock
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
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
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MorselDatabaseDaoTest {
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
    fun signalEvents_roundTripAndPruningInEncryptedDatabase() = runTest {
        val db = database!!
        val now = Instant.parse("2026-11-22T18:00:00Z")
        val repository = SignalEventRepository(
            signalEventDao = db.signalEventDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(now, ZoneOffset.UTC),
            zoneIdProvider = { ZoneOffset.UTC },
            maxAge = Duration.ofDays(365),
            maxRows = 2
        )

        // Old event (> 365 days) + 3 recent events -> pruneNow leaves only the 2 newest.
        repository.recordEvent(
            SignalEventDraft.reminderFired(
                slot = MealReminderSlot.BREAKFAST,
                exactAlarm = true,
                occurredAt = now.minus(Duration.ofDays(400))
            )
        )
        repository.recordEvent(
            SignalEventDraft.entrySaved(
                primaryItemType = ItemType.FOOD,
                entrySource = SignalEntrySource.TEXT_FIRST,
                slot = EntrySlot.LUNCH,
                logDelayMs = 180_000L,
                itemCount = 2,
                hasLocation = true,
                occurredAt = now.minus(Duration.ofMinutes(30))
            )
        )
        repository.recordEvent(
            SignalEventDraft.entrySaved(
                primaryItemType = ItemType.DRINK,
                entrySource = SignalEntrySource.CAMERA_FIRST,
                slot = EntrySlot.AFTERNOON_SNACK,
                logDelayMs = 60_000L,
                itemCount = 1,
                hasLocation = false,
                occurredAt = now.minus(Duration.ofMinutes(15))
            )
        )
        repository.recordEvent(
            SignalEventDraft.reminderTapped(
                slot = MealReminderSlot.DINNER,
                occurredAt = now.minus(Duration.ofMinutes(5))
            )
        )

        assertEquals(2, repository.pruneNow())

        val remaining = repository.observeEventsBetween(Instant.EPOCH, now.plus(Duration.ofMinutes(1))).first()
        assertEquals(
            listOf(SignalEventType.ENTRY_SAVED, SignalEventType.REMINDER_TAPPED),
            remaining.map { it.eventType }
        )
        assertEquals(SignalEntrySource.CAMERA_FIRST, remaining[0].entrySource)
        assertEquals(60_000L, remaining[0].durationMs)

        assertEquals(2, repository.clearAll())
        assertTrue(repository.getEventsBetween(Instant.EPOCH, now.plus(Duration.ofMinutes(1))).isEmpty())
    }

    @Test
    fun shoppingList_survivesDatabaseReopenAndExpiresAfterTtlInEncryptedDatabase() = runTest {
        val db = database!!
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val repository = ShoppingListRepository(
            shoppingListDao = db.shoppingListDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        val initial = repository.replaceFromOrganizedList(
            OrganizedShoppingList(
                items = listOf(
                    OrganizedShoppingItem("Granola", "granola", ShoppingCategory.BAKERY_AND_GRAINS, 7),
                    OrganizedShoppingItem("Greek yogurt", "greek yogurt", ShoppingCategory.DAIRY_AND_EGGS, 7)
                ),
                sourcePlanFingerprint = "fp-abc",
                sourceMealCount = 7,
                sourceStartDate = LocalDate.of(2026, 11, 22),
                sourceEndDate = LocalDate.of(2026, 11, 28),
                organizerMode = ShoppingListOrganizerMode.DETERMINISTIC
            )
        )
        repository.setItemChecked(initial.items.first { it.normalizedName == "granola" }.id, true)
        repository.addManualItem("Paper towels")

        // Close and reopen encrypted database (simulates closing and relaunching the app).
        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedRepo = ShoppingListRepository(
            shoppingListDao = reopened.shoppingListDao(),
            transactionRunner = RoomTransactionRunner(reopened),
            clock = Clock.fixed(now.plus(Duration.ofDays(2)), ZoneOffset.UTC)
        )
        val persisted = reopenedRepo.getShoppingList()
        assertEquals(3, persisted.items.size)
        assertEquals(1, persisted.checkedCount)
        assertEquals(2, persisted.uncheckedCount)
        assertTrue(persisted.items.first { it.normalizedName == "granola" }.isChecked)
        assertTrue(persisted.items.first { it.normalizedName == "paper towels" }.isManual)
        assertFalse(reopenedRepo.sweepExpiredList())

        // After 15 days of inactivity, TTL sweep clears the list cleanly.
        val expiredRepo = ShoppingListRepository(
            shoppingListDao = reopened.shoppingListDao(),
            transactionRunner = RoomTransactionRunner(reopened),
            clock = Clock.fixed(now.plus(Duration.ofDays(15)), ZoneOffset.UTC)
        )
        assertTrue(expiredRepo.sweepExpiredList())
        assertTrue(expiredRepo.getShoppingList().isEmpty)
        assertNull(expiredRepo.getShoppingList().metadata)
    }

    @Test
    fun itemPhotos_allowsMultipleNullFileNamesAndExcludesThemFromReferencedNames() = runTest {
        val dao = database!!.entryDao()
        val now = 1_795_200_000_000L
        val entryId = dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = now,
                localDate = "2026-11-22",
                createdAt = now,
                updatedAt = now
            )
        )
        val itemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-9000-000000000001",
                entryId = entryId,
                position = 0,
                description = "Soup",
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPhotos(
            listOf(
                ItemPhotoEntity(itemId = itemId, fileName = "local.enc", blobId = "b0", position = 0, createdAt = now),
                ItemPhotoEntity(itemId = itemId, fileName = null, blobId = "b1", position = 1, createdAt = now),
                ItemPhotoEntity(itemId = itemId, fileName = null, blobId = "b2", position = 2, createdAt = now)
            )
        )

        assertEquals(listOf("local.enc"), dao.getAllPhotoFileNames())
        val loaded = dao.getEntryWithItemsAndPhotos(entryId)!!
        assertEquals(3, loaded.items.single().photos.size)
        assertEquals(2, loaded.items.single().photos.count { it.fileName == null })
    }

    @Test
    fun persistentHlcClock_survivesEncryptedDatabaseReopen() = runTest {
        val deviceA = "123e4567-e89b-42d3-a456-426614174000"
        val deviceB = "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
        val fixedClock = Clock.fixed(Instant.ofEpochMilli(1_795_717_748_254L), ZoneOffset.UTC)
        val db = database!!
        val hlcClock = PersistentHlcClock(db.syncLocalStateDao(), fixedClock)

        val first = hlcClock.nextLocal(deviceA)
        val remoteAhead = Hlc(wallMs = 1_795_717_748_254L + 300_000L, counter = 2L, deviceId = deviceB)
        hlcClock.observeRemote(listOf(remoteAhead))

        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedClock = PersistentHlcClock(reopened.syncLocalStateDao(), fixedClock)
        val afterReopen = reopenedClock.nextLocal(deviceA)
        assertTrue(afterReopen > first)
        assertTrue(afterReopen > remoteAhead)
        assertEquals(remoteAhead.wallMs, afterReopen.wallMs)
        assertEquals(4L, afterReopen.counter)
    }

    @Test
    fun goals_roundTripAndPinCapInEncryptedDatabase() = runTest {
        val db = database!!
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val repository = GoalRepository(
            goalDao = db.goalDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )

        val goalId = repository.createGoal(
            GoalInput(
                title = "Eat out at most twice per week",
                motivationNote = "Save money",
                category = GoalCategory.PREPARATION,
                operator = GoalOperator.AT_MOST,
                targetCount = 2,
                targetUnit = GoalTargetUnit.ENTRIES,
                period = GoalPeriod.WEEKLY,
                preparations = setOf(Preparation.DINING_OUT, Preparation.TAKEOUT),
                startDate = LocalDate.of(2026, 11, 22),
                status = GoalStatus.ACTIVE,
                pinnedToHome = true
            )
        )

        // Close and reopen encrypted DB to confirm persistence.
        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedRepo = GoalRepository(
            goalDao = reopened.goalDao(),
            transactionRunner = RoomTransactionRunner(reopened),
            clock = Clock.fixed(now, ZoneOffset.UTC)
        )
        val loaded = reopenedRepo.getGoal(goalId)
        assertNotNull(loaded)
        assertEquals("Eat out at most twice per week", loaded!!.title)
        assertEquals("Save money", loaded.motivationNote)
        assertEquals(setOf(Preparation.DINING_OUT, Preparation.TAKEOUT), loaded.preparations)
        assertTrue(loaded.pinnedToHome)
    }

    @Test
    fun foodHistoryDao_aggregatesLoggedAndPlannedItemsAndRemovesDeletedEntries() = runTest {
        val db = database!!
        val now = Instant.parse("2026-11-22T12:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val txRunner = RoomTransactionRunner(db)
        val entryRepo = EntryRepository(db.entryDao(), txRunner, clock)
        val planRepo = PlannedEntryRepository(db.plannedEntryDao(), entryRepo, txRunner, clock)

        val firstEntryId = entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = now.minus(Duration.ofHours(2)),
            items = listOf(NewItemInput(ItemType.FOOD, description = "Saffron oatmeal"))
        )
        entryRepo.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = now.minus(Duration.ofHours(1)),
            items = listOf(NewItemInput(ItemType.FOOD, description = "saffron oatmeal"))
        )
        planRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 23)),
            slot = EntrySlot.LUNCH,
            plannedTime = LocalTime.of(12, 30),
            items = listOf(PlannedItemInput(ItemType.DRINK, "Iced matcha latte"))
        )

        val historySource = RoomPersonalFoodHistorySource(db.foodHistoryDao())
        val initial = historySource.observePersonalHistory().first()
        assertEquals(2, initial.size)
        val oatmeal = initial.first { it.description.equals("saffron oatmeal", ignoreCase = true) }
        assertEquals(2, oatmeal.useCount)
        assertEquals(EntrySlot.BREAKFAST, oatmeal.preferredSlot)

        // Deleting logged entries immediately removes them from personal autocomplete history.
        val allEntries = entryRepo.observeEntries().first()
        allEntries.forEach { entryRepo.deleteEntry(it.id) }
        assertTrue(firstEntryId > 0L)

        val afterDelete = historySource.observePersonalHistory().first()
        assertEquals(listOf("Iced matcha latte"), afterDelete.map { it.description })
    }

    @Test
    fun plannedEntries_roundTripLogUndoAndForeignKeysInEncryptedDatabase() = runTest {
        val db = database!!
        val clock = Clock.fixed(Instant.parse("2026-11-22T14:00:00Z"), ZoneOffset.UTC)
        val txRunner = RoomTransactionRunner(db)
        val entryRepo = EntryRepository(db.entryDao(), txRunner, clock)
        val planRepo = PlannedEntryRepository(db.plannedEntryDao(), entryRepo, txRunner, clock)

        val batch = planRepo.createPlannedEntries(
            dates = listOf(LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 23)),
            slot = EntrySlot.BREAKFAST,
            plannedTime = LocalTime.of(8, 0),
            items = listOf(
                PlannedItemInput(ItemType.FOOD, "Granola, frozen blueberries, and greek yogurt"),
                PlannedItemInput(ItemType.DRINK, "Black coffee")
            )
        )
        assertEquals(2, batch.plannedEntryIds.size)

        // 1-tap log and immediate Undo revert cleanly inside one transaction.
        val firstId = batch.plannedEntryIds[0]
        val logged = planRepo.logPlannedEntry(firstId, zoneId = ZoneOffset.UTC)
        assertNotNull(entryRepo.getEntry(logged.entryId))
        assertEquals(PlannedEntryStatus.LOGGED, planRepo.getPlannedEntry(firstId)!!.status)

        val undone = planRepo.undoLogPlannedEntry(firstId)
        assertEquals(logged.entryId, undone?.id)
        assertNull(entryRepo.getEntry(logged.entryId))
        assertEquals(PlannedEntryStatus.PLANNED, planRepo.getPlannedEntry(firstId)!!.status)

        // Log again, then delete the logged entry directly -> ON DELETE SET NULL keeps LOGGED status.
        val relogged = planRepo.logPlannedEntry(firstId, zoneId = ZoneOffset.UTC)
        entryRepo.deleteEntry(relogged.entryId)
        val afterEntryDelete = planRepo.getPlannedEntry(firstId)!!
        assertEquals(PlannedEntryStatus.LOGGED, afterEntryDelete.status)
        assertNull(afterEntryDelete.loggedEntryId)

        // Recent suggestions query works across real items + planned_entry_items tables.
        val suggestions = planRepo.getRecentMealSuggestions(zoneId = ZoneOffset.UTC)
        assertEquals(
            setOf("Granola, frozen blueberries, and greek yogurt", "Black coffee"),
            suggestions.map { it.description }.toSet()
        )
    }

    @Test(expected = SQLiteConstraintException::class)
    fun plannedEntryItems_enforceUniquePlannedEntryIdAndPosition() = runTest {
        val dao = database!!.plannedEntryDao()
        val now = 1_795_200_000_000L
        val plannedId = dao.insertPlannedEntry(
            PlannedEntryEntity(
                uuid = "00000000-0000-4000-a000-000000000099",
                plannedDate = "2026-11-22",
                slot = EntrySlot.BREAKFAST.name,
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertPlannedEntryItems(
            listOf(
                PlannedEntryItemEntity(plannedEntryId = plannedId, position = 0, description = "Toast"),
                PlannedEntryItemEntity(plannedEntryId = plannedId, position = 0, description = "Coffee")
            )
        )
    }

    @Test
    fun databaseFileOnDisk_isEncryptedAndNotPlainSqlite() = runTest {
        val db = database!!
        val repository = EntryRepository(
            entryDao = db.entryDao(),
            transactionRunner = RoomTransactionRunner(db),
            clock = Clock.fixed(Instant.parse("2026-11-21T12:00:00Z"), ZoneOffset.UTC)
        )
        repository.createEntry(items = listOf(NewItemInput(description = "Encrypted burrito bowl")))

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
        val dao = db.entryDao()
        val now = 1_795_200_000_000L

        val olderEntryId = dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = now - 60_000L,
                localDate = "2026-11-22",
                createdAt = now,
                updatedAt = now
            )
        )
        dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-9000-000000000001",
                entryId = olderEntryId,
                position = 0,
                description = "Coffee",
                createdAt = now,
                updatedAt = now
            )
        )
        val newerEntryId = dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000002",
                consumedAt = now,
                localDate = "2026-11-22",
                createdAt = now,
                updatedAt = now
            )
        )
        val newerItemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-9000-000000000002",
                entryId = newerEntryId,
                position = 0,
                description = "Pasta",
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

        val entries = dao.observeEntriesWithItemsAndPhotos().first()
        assertEquals(listOf(newerEntryId, olderEntryId), entries.map { it.entry.id })
        assertEquals(2, entries.first().items.single().photos.size)

        // Close and reopen to verify key persistence and decryption across sessions.
        db.close()
        val reopened = MorselDatabase.create(context, keyProvider, databaseName = dbName)
        database = reopened

        val reopenedEntry = reopened.entryDao().getEntryWithItemsAndPhotos(newerEntryId)!!
        assertEquals("Pasta", reopenedEntry.items.single().item.description)
        assertEquals(2, reopenedEntry.items.single().photos.size)

        // Deleting parent entry cascades to child items and item_photos.
        reopened.entryDao().deleteEntryById(newerEntryId)
        assertTrue(reopened.entryDao().getAllPhotoFileNames().isEmpty())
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

        database!!.entryDao().getAllPhotoFileNames()

        assertTrue(keyFile.exists())
        assertEquals(listOf(false), keyWrapper.callsOnMainThread)
    }

    @Test
    fun reopeningConnection_rekeysAfterFirstConnectionWasKeyed() = runTest {
        // Uses the raw helper rather than DAOs so no Room background work (e.g. invalidation
        // refreshes after a write) races with closing the helper underneath it.
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO entries (uuid, consumed_at, local_date, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 1, '1970-01-01', 1, 1)"
        )

        // Every new SQLCipher connection is keyed from the same passphrase buffer, so reopening
        // fails with "file is not a database" if the buffer was left wiped by the first connection.
        helper.close()
        val count = helper.writableDatabase.query("SELECT COUNT(*) FROM entries").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        assertEquals(1, count)
    }

    @Test
    fun everyConnection_usesRawKeyModeAndAntiLeakagePragmas() {
        val helper = database!!.openHelper
        helper.writableDatabase.execSQL(
            "INSERT INTO entries (uuid, consumed_at, local_date, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 1, '1970-01-01', 1, 1)"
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
        database!!.entryDao().insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = 1,
                localDate = "1970-01-01",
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
            "INSERT INTO entries (uuid, consumed_at, local_date, created_at, updated_at) " +
                "VALUES ('00000000-0000-4000-8000-000000000001', 1, '1970-01-01', 1, 1)"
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
            helper.writableDatabase.query("SELECT COUNT(*) FROM entries").use {
                it.moveToFirst()
                it.getInt(0)
            }
        )
        db.close()
        assertFalse(opensWith(rawKeySpec(oldKey)))
        assertTrue(opensWith(rawKeySpec(newKey)))

        // A fresh instance (next app launch) opens with the rotated key too.
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)
        assertEquals(1, database!!.entryDao().observeEntriesWithItemsAndPhotos().first().size)
    }

    @Test
    fun interruptedRotationBeforeRekey_isAbandonedOnNextOpen() = runTest {
        database!!.entryDao().insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = 1,
                localDate = "1970-01-01",
                createdAt = 1,
                updatedAt = 1
            )
        )
        database!!.close()
        val committedKey = keyProvider.getOrCreateKey()

        // Power loss right after the pending key was written, before PRAGMA rekey ran.
        keyProvider.beginRotation().fill(0)
        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.entryDao().observeEntriesWithItemsAndPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(committedKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun interruptedRotationAfterRekey_isCommittedOnNextOpen() = runTest {
        database!!.entryDao().insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = 1,
                localDate = "1970-01-01",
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

        assertEquals(1, database!!.entryDao().observeEntriesWithItemsAndPhotos().first().size)
        assertFalse(fixture.pendingDatabaseKeyFile.exists())
        assertArrayEquals(pendingKey, keyProvider.getOrCreateKey())
    }

    @Test
    fun unreadablePendingKey_isOnlyDiscardedOnceCommittedKeyOpensDatabase() = runTest {
        database!!.entryDao().insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = 1,
                localDate = "1970-01-01",
                createdAt = 1,
                updatedAt = 1
            )
        )
        database!!.close()
        fixture.pendingDatabaseKeyFile.writeBytes(byteArrayOf(1, 0, 1, 12) + ByteArray(40))

        database = MorselDatabase.create(context, fixture.databaseKeyProvider(), databaseName = dbName)

        assertEquals(1, database!!.entryDao().observeEntriesWithItemsAndPhotos().first().size)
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
        val dao = database!!.entryDao()
        val now = 1_795_200_000_000L
        val entryId = dao.insertEntry(
            EntryEntity(
                uuid = "00000000-0000-4000-8000-000000000001",
                consumedAt = now,
                localDate = "2026-11-22",
                createdAt = now,
                updatedAt = now
            )
        )
        val itemId = dao.insertItem(
            ItemEntity(
                uuid = "00000000-0000-4000-9000-000000000001",
                entryId = entryId,
                position = 0,
                description = "Soup",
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
