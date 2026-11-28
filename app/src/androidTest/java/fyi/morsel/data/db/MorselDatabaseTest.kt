package fyi.morsel.data.db

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.os.Looper
import androidx.room.testing.MigrationTestHelper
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
import java.time.ZoneId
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
                MorselDatabaseMigrations.MIGRATION_1_2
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
    fun migrate2To3_wrapsItemsIntoEntriesPreservingLocationsPhotosAndDrafts() {
        val migrationDbName = "migration-2-to-3-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 2).apply {
                execSQL(
                    "INSERT INTO items (id, uuid, type, description, consumed_at, location_label, location_address, " +
                        "location_latitude, location_longitude, location_osm_type, location_osm_id, location_source, " +
                        "created_at, updated_at) VALUES " +
                        "(10, '00000000-0000-4000-8000-000000000010', 'FOOD', 'Avocado toast', 1000, 'Tartine', " +
                        "'Mission', 37.76, -122.42, 'NODE', 99, 'OSM_SEARCH', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, type, description, consumed_at, created_at, updated_at) " +
                        "VALUES (11, '00000000-0000-4000-8000-000000000011', 'DRINK', 'Water', 2000, 2001, 2002)"
                )
                execSQL(
                    "INSERT INTO item_photos (id, item_id, file_name, position, created_at) " +
                        "VALUES (1, 10, 'toast-0.enc', 0, 1001)"
                )
                execSQL(
                    "INSERT INTO item_drafts (id, item_id, type, description, consumed_at, initial_consumed_at, " +
                        "location_label, location_source, updated_at) " +
                        "VALUES ('draft-1', 11, 'DRINK', 'Sparkling water', 2100, 2000, 'Home', 'MANUAL', 2200)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                3,
                true,
                MorselDatabaseMigrations.MIGRATION_2_3
            )

            migrated.query(
                "SELECT id, uuid, slot, consumed_at, location_label, location_address, location_osm_id, " +
                    "created_at, updated_at FROM entries ORDER BY id ASC"
            ).use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                assertEquals(4, UUID.fromString(cursor.getString(1)).version())
                assertTrue(cursor.isNull(2))
                assertEquals(1000L, cursor.getLong(3))
                assertEquals("Tartine", cursor.getString(4))
                assertEquals("Mission", cursor.getString(5))
                assertEquals(99L, cursor.getLong(6))
                assertEquals(1001L, cursor.getLong(7))
                assertEquals(1002L, cursor.getLong(8))

                assertTrue(cursor.moveToNext())
                assertEquals(11L, cursor.getLong(0))
                assertEquals(4, UUID.fromString(cursor.getString(1)).version())
                assertTrue(cursor.isNull(2))
                assertEquals(2000L, cursor.getLong(3))
                assertTrue(cursor.isNull(4))
            }

            migrated.query(
                "SELECT id, uuid, entry_id, position, type, origin, description FROM items ORDER BY id ASC"
            ).use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                assertEquals("00000000-0000-4000-8000-000000000010", cursor.getString(1))
                assertEquals(10L, cursor.getLong(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals("FOOD", cursor.getString(4))
                assertTrue(cursor.isNull(5))
                assertEquals("Avocado toast", cursor.getString(6))

                assertTrue(cursor.moveToNext())
                assertEquals(11L, cursor.getLong(0))
                assertEquals(11L, cursor.getLong(2))
                assertEquals("DRINK", cursor.getString(4))
                assertTrue(cursor.isNull(5))
                assertEquals("Water", cursor.getString(6))
            }

            migrated.query("SELECT item_id, file_name, position FROM item_photos").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                assertEquals("toast-0.enc", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
            }

            migrated.query(
                "SELECT id, entry_id, slot, location_label, updated_at FROM entry_drafts"
            ).use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("draft-1", cursor.getString(0))
                assertEquals(11L, cursor.getLong(1))
                assertTrue(cursor.isNull(2))
                assertEquals("Home", cursor.getString(3))
                assertEquals(2200L, cursor.getLong(4))
            }

            migrated.query(
                "SELECT draft_id, item_id, position, type, origin, description FROM entry_draft_items"
            ).use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("draft-1", cursor.getString(0))
                assertEquals(11L, cursor.getLong(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals("DRINK", cursor.getString(3))
                assertTrue(cursor.isNull(4))
                assertEquals("Sparkling water", cursor.getString(5))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun migrate3To4_addsPlannedEntriesAndEnforcesForeignKeysPreservingExistingRows() {
        val migrationDbName = "migration-3-to-4-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 3).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'BREAKFAST', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, origin, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'HOMEMADE', " +
                        "'Granola and yogurt', 1001, 1002)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                4,
                true,
                MorselDatabaseMigrations.MIGRATION_3_4
            )
            migrated.execSQL("PRAGMA foreign_keys = ON")

            // Existing entries and items remain intact.
            migrated.query("SELECT id, description FROM items").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(20L, cursor.getLong(0))
                assertEquals("Granola and yogurt", cursor.getString(1))
            }

            // Insert a planned entry linked to entry 10 with a child item.
            migrated.execSQL(
                "INSERT INTO planned_entries (id, uuid, batch_id, planned_date, slot, planned_time, status, " +
                    "logged_entry_id, logged_as_planned, created_at, updated_at) VALUES " +
                    "(1, '00000000-0000-4000-a000-000000000001', '00000000-0000-4000-b000-000000000001', " +
                    "'2026-11-22', 'BREAKFAST', '08:00', 'LOGGED', 10, 1, 1001, 1002)"
            )
            migrated.execSQL(
                "INSERT INTO planned_entry_items (id, planned_entry_id, position, type, description) " +
                    "VALUES (1, 1, 0, 'FOOD', 'Granola and yogurt')"
            )

            // Deleting the linked entry sets logged_entry_id to NULL while preserving LOGGED status.
            migrated.execSQL("DELETE FROM entries WHERE id = 10")
            migrated.query("SELECT status, logged_entry_id, logged_as_planned FROM planned_entries WHERE id = 1")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("LOGGED", cursor.getString(0))
                    assertTrue(cursor.isNull(1))
                    assertEquals(1, cursor.getInt(2))
                }

            // Deleting the planned entry cascades to planned_entry_items.
            migrated.execSQL("DELETE FROM planned_entries WHERE id = 1")
            migrated.query("SELECT COUNT(*) FROM planned_entry_items").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun migrate4To5_addsSignalEventsAndIndicesPreservingExistingRows() {
        val migrationDbName = "migration-4-to-5-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 4).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'LUNCH', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, origin, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'HOMEMADE', " +
                        "'Lentil soup', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO item_photos (id, item_id, file_name, position, created_at) " +
                        "VALUES (30, 20, 'soup.enc', 0, 1001)"
                )
                execSQL(
                    "INSERT INTO entry_drafts (id, entry_id, slot, consumed_at, initial_consumed_at, updated_at) " +
                        "VALUES ('draft-1', NULL, 'DINNER', 2000, 2000, 2001)"
                )
                execSQL(
                    "INSERT INTO entry_draft_items (id, draft_id, item_id, position, type, origin, description, " +
                        "photo_file_names) VALUES (40, 'draft-1', NULL, 0, 'FOOD', NULL, 'Draft pasta', '')"
                )
                execSQL(
                    "INSERT INTO saved_places (id, label, created_at, updated_at) " +
                        "VALUES (50, 'Home', 1000, 1000)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                5,
                true,
                MorselDatabaseMigrations.MIGRATION_4_5
            )

            // Existing entries, items, photos, drafts, and saved places remain intact.
            migrated.query("SELECT id, description FROM items").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(20L, cursor.getLong(0))
                assertEquals("Lentil soup", cursor.getString(1))
            }
            migrated.query("SELECT file_name FROM item_photos WHERE id = 30").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("soup.enc", cursor.getString(0))
            }
            migrated.query("SELECT description FROM entry_draft_items WHERE draft_id = 'draft-1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Draft pasta", cursor.getString(0))
            }
            migrated.query("SELECT label FROM saved_places WHERE id = 50").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Home", cursor.getString(0))
            }

            // signal_events table and its required indices exist and accept typed rows.
            val indices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list('signal_events')").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    indices += cursor.getString(nameIndex)
                }
            }
            assertTrue("idx_signal_events_occurred_at" in indices)
            assertTrue("idx_signal_events_type_occurred_at" in indices)

            migrated.execSQL(
                "INSERT INTO signal_events (event_type, occurred_at, utc_offset_minutes, item_type, " +
                    "entry_source, slot_id, duration_ms, count_value, bool_flag) VALUES " +
                    "('ENTRY_SAVED', 5000, -360, 'FOOD', 'CAMERA_FIRST', 'LUNCH', 120000, 1, 1)"
            )
            migrated.query("SELECT event_type, entry_source, bool_flag FROM signal_events").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("ENTRY_SAVED", cursor.getString(0))
                assertEquals("CAMERA_FIRST", cursor.getString(1))
                assertEquals(1, cursor.getInt(2))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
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
    fun migrate5To6_addsShoppingListTablesAndIndicesPreservingExistingRows() {
        val migrationDbName = "migration-5-to-6-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 5).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'BREAKFAST', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, origin, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'HOMEMADE', " +
                        "'Oatmeal', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO planned_entries (id, uuid, planned_date, slot, status, created_at, updated_at) " +
                        "VALUES (30, '00000000-0000-4000-a000-000000000030', '2026-11-23', 'BREAKFAST', " +
                        "'PLANNED', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO signal_events (event_type, occurred_at, utc_offset_minutes) " +
                        "VALUES ('ENTRY_SAVED', 1001, 0)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                6,
                true,
                MorselDatabaseMigrations.MIGRATION_5_6
            )

            // Existing entries, planned entries, and signal events remain intact.
            migrated.query("SELECT description FROM items WHERE id = 20").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Oatmeal", cursor.getString(0))
            }
            migrated.query("SELECT planned_date FROM planned_entries WHERE id = 30").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("2026-11-23", cursor.getString(0))
            }
            migrated.query("SELECT COUNT(*) FROM signal_events").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }

            val indices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list('shopping_list_items')").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    indices += cursor.getString(nameIndex)
                }
            }
            assertTrue("idx_shopping_list_items_checked_category_pos" in indices)
            assertTrue("idx_shopping_list_items_normalized_name" in indices)

            migrated.execSQL(
                "INSERT INTO shopping_list_state (id, source_plan_fingerprint, source_meal_count, " +
                    "source_start_date, source_end_date, organizer_mode, generated_at, updated_at) " +
                    "VALUES (1, 'abc123', 3, '2026-11-23', '2026-11-25', 'DETERMINISTIC', 5000, 5000)"
            )
            migrated.execSQL(
                "INSERT INTO shopping_list_items (name, normalized_name, category, meal_count, " +
                    "is_checked, is_manual, position, created_at, updated_at) " +
                    "VALUES ('Granola', 'granola', 'BAKERY_AND_GRAINS', 3, 0, 0, 0, 5000, 5000)"
            )
            migrated.query("SELECT name, category, meal_count FROM shopping_list_items").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("Granola", cursor.getString(0))
                assertEquals("BAKERY_AND_GRAINS", cursor.getString(1))
                assertEquals(3, cursor.getInt(2))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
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
    fun migrate6To7_addsGoalsTableAndIndicesPreservingExistingRows() {
        val migrationDbName = "migration-6-to-7-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 6).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'DINNER', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, origin, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'DINING_OUT', " +
                        "'Ramen', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO shopping_list_state (id, source_plan_fingerprint, source_meal_count, " +
                        "source_start_date, source_end_date, organizer_mode, generated_at, updated_at) " +
                        "VALUES (1, 'fp1', 1, '2026-11-23', '2026-11-23', 'DETERMINISTIC', 5000, 5000)"
                )
                close()
            }

            var migrationStartedCount = 0
            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                7,
                true,
                *MorselDatabaseMigrations.all { migrationStartedCount += 1 }
            )
            assertEquals(1, migrationStartedCount)

            migrated.query("SELECT description FROM items WHERE id = 20").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Ramen", cursor.getString(0))
            }
            migrated.query("SELECT source_plan_fingerprint FROM shopping_list_state WHERE id = 1").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("fp1", cursor.getString(0))
            }

            val indices = mutableSetOf<String>()
            migrated.query("PRAGMA index_list('goals')").use { cursor ->
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) {
                    indices += cursor.getString(nameIndex)
                }
            }
            assertTrue("idx_goals_uuid" in indices)
            assertTrue("idx_goals_status_pinned" in indices)

            migrated.execSQL(
                "INSERT INTO goals (uuid, title, category, operator, target_count, target_unit, period, " +
                    "origins_csv, start_date, status, pinned_to_home, created_at, updated_at) VALUES " +
                    "('00000000-0000-4000-b000-000000000001', 'Eat out at most twice per week', 'ORIGIN', " +
                    "'AT_MOST', 2, 'ENTRIES', 'WEEKLY', 'DINING_OUT,TAKEOUT', '2026-11-22', 'ACTIVE', 1, 5000, 5000)"
            )
            migrated.query("SELECT title, target_count, pinned_to_home FROM goals").use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("Eat out at most twice per week", cursor.getString(0))
                assertEquals(2, cursor.getInt(1))
                assertEquals(1, cursor.getInt(2))
            }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun migrate7To8_preservesDataAndAddsMealBalanceOverrideTablesWithCascades() {
        val migrationDbName = "migration-7-to-8-${UUID.randomUUID()}.db"
        try {
            migrationHelper.createDatabase(migrationDbName, 7).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'LUNCH', 1000, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'Toast', 1001, 1002)"
                )
                close()
            }

            var migrationStartedCount = 0
            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                8,
                true,
                *MorselDatabaseMigrations.all { migrationStartedCount += 1 }
            )
            assertEquals(1, migrationStartedCount)

            migrated.execSQL("PRAGMA foreign_keys = ON")
            migrated.execSQL(
                "INSERT INTO item_plate_overrides (item_id, planned_item_id, description_hash, " +
                    "spans_json, source, updated_at) VALUES (20, NULL, 'hash1', '[]', 'USER_OVERRIDE', 5000)"
            )
            migrated.execSQL(
                "INSERT INTO phrase_plate_overrides (normalized_phrase, display_phrase, " +
                    "categories_csv, updated_at) VALUES ('toast', 'Toast', 'WHOLE_GRAINS', 5000)"
            )

            // Deleting the parent entry cascades through items to item_plate_overrides.
            migrated.execSQL("DELETE FROM entries WHERE id = 10")
            migrated.query("SELECT COUNT(*) FROM item_plate_overrides").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
            migrated.query("SELECT categories_csv FROM phrase_plate_overrides WHERE normalized_phrase = 'toast'")
                .use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("WHOLE_GRAINS", cursor.getString(0))
                }

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun migrate8To9_preservesRecordsBackfillsLocalDateAndUuidsAndAddsEmptySyncTables() {
        val migrationDbName = "migration-8-to-9-${UUID.randomUUID()}.db"
        val firstConsumedAt = Instant.parse("2026-11-22T01:30:00Z").toEpochMilli()
        val secondConsumedAt = Instant.parse("2026-11-22T18:45:00Z").toEpochMilli()
        val expectedZone = ZoneId.systemDefault()
        val expectedFirstDate = Instant.ofEpochMilli(firstConsumedAt).atZone(expectedZone).toLocalDate().toString()
        val expectedSecondDate = Instant.ofEpochMilli(secondConsumedAt).atZone(expectedZone).toLocalDate().toString()
        try {
            migrationHelper.createDatabase(migrationDbName, 8).apply {
                execSQL("PRAGMA foreign_keys = ON")
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, location_label, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'DINNER', $firstConsumedAt, " +
                        "'Home', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (11, '00000000-0000-4000-8000-000000000011', NULL, $secondConsumedAt, 2001, 2002)"
                )
                execSQL(
                    "INSERT INTO items (id, uuid, entry_id, position, type, origin, description, " +
                        "created_at, updated_at) VALUES " +
                        "(20, '00000000-0000-4000-9000-000000000020', 10, 0, 'FOOD', 'HOMEMADE', " +
                        "'Roasted salmon', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO item_photos (id, item_id, file_name, position, created_at) " +
                        "VALUES (30, 20, 'salmon-0.enc', 0, 1001)"
                )
                execSQL(
                    "INSERT INTO item_photos (id, item_id, file_name, position, created_at) " +
                        "VALUES (31, 20, 'salmon-1.enc', 1, 1002)"
                )
                execSQL(
                    "INSERT INTO saved_places (id, label, address, created_at, updated_at) " +
                        "VALUES (40, 'Home', '123 Main St', 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO saved_places (id, label, created_at, updated_at) " +
                        "VALUES (41, 'Office', 2001, 2002)"
                )
                execSQL(
                    "INSERT INTO planned_entries (id, uuid, planned_date, slot, status, logged_entry_id, " +
                        "created_at, updated_at) VALUES (50, '00000000-0000-4000-a000-000000000050', " +
                        "'2026-11-23', 'BREAKFAST', 'PLANNED', 10, 1001, 1002)"
                )
                execSQL(
                    "INSERT INTO planned_entry_items (id, planned_entry_id, position, type, description) " +
                        "VALUES (60, 50, 0, 'FOOD', 'Oatmeal')"
                )
                execSQL(
                    "INSERT INTO planned_entry_items (id, planned_entry_id, position, type, description) " +
                        "VALUES (61, 50, 1, 'DRINK', 'Coffee')"
                )
                execSQL(
                    "INSERT INTO item_plate_overrides (id, item_id, planned_item_id, description_hash, " +
                        "spans_json, source, updated_at) VALUES (70, 20, NULL, 'h1', '[]', 'USER_OVERRIDE', 3000)"
                )
                execSQL(
                    "INSERT INTO item_plate_overrides (id, item_id, planned_item_id, description_hash, " +
                        "spans_json, source, updated_at) VALUES (71, NULL, 60, 'h2', '[]', 'USER_OVERRIDE', 3000)"
                )
                execSQL(
                    "INSERT INTO phrase_plate_overrides (normalized_phrase, display_phrase, categories_csv, " +
                        "updated_at) VALUES ('oatmeal', 'Oatmeal', 'WHOLE_GRAINS', 3000)"
                )
                execSQL(
                    "INSERT INTO goals (id, uuid, title, category, operator, target_count, target_unit, period, " +
                        "start_date, status, pinned_to_home, created_at, updated_at) VALUES " +
                        "(80, '00000000-0000-4000-b000-000000000080', 'Cook at home', 'ORIGIN', 'AT_LEAST', 5, " +
                        "'ENTRIES', 'WEEKLY', '2026-11-22', 'ACTIVE', 1, 1001, 1002)"
                )
                close()
            }

            var migrationStartedCount = 0
            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                9,
                true,
                *MorselDatabaseMigrations.all { migrationStartedCount += 1 }
            )
            assertEquals(1, migrationStartedCount)
            migrated.execSQL("PRAGMA foreign_keys = ON")

            // entries: preserved with local_date backfilled in the device's ZoneId.
            migrated.query("SELECT id, local_date, slot, location_label FROM entries ORDER BY id ASC").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
                assertEquals(expectedFirstDate, cursor.getString(1))
                assertEquals("DINNER", cursor.getString(2))
                assertEquals("Home", cursor.getString(3))
                assertTrue(cursor.moveToNext())
                assertEquals(11L, cursor.getLong(0))
                assertEquals(expectedSecondDate, cursor.getString(1))
                assertTrue(cursor.isNull(2))
            }

            // saved_places: preserved with distinct valid UUIDv4 values.
            val savedPlaceUuids = HashSet<String>()
            migrated.query("SELECT id, uuid, label, address FROM saved_places ORDER BY id ASC").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(40L, cursor.getLong(0))
                savedPlaceUuids += assertValidUuidV4(cursor.getString(1))
                assertEquals("Home", cursor.getString(2))
                assertEquals("123 Main St", cursor.getString(3))
                assertTrue(cursor.moveToNext())
                assertEquals(41L, cursor.getLong(0))
                savedPlaceUuids += assertValidUuidV4(cursor.getString(1))
                assertEquals("Office", cursor.getString(2))
            }
            assertEquals(2, savedPlaceUuids.size)

            // planned_entry_items: preserved with distinct valid UUIDv4 values and item_plate_overrides intact.
            val plannedItemUuids = HashSet<String>()
            migrated.query("SELECT id, uuid, description FROM planned_entry_items ORDER BY id ASC").use { cursor ->
                assertEquals(2, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals(60L, cursor.getLong(0))
                plannedItemUuids += assertValidUuidV4(cursor.getString(1))
                assertEquals("Oatmeal", cursor.getString(2))
                assertTrue(cursor.moveToNext())
                assertEquals(61L, cursor.getLong(0))
                plannedItemUuids += assertValidUuidV4(cursor.getString(1))
                assertEquals("Coffee", cursor.getString(2))
            }
            assertEquals(2, plannedItemUuids.size)

            migrated.query("SELECT id, item_id, planned_item_id FROM item_plate_overrides ORDER BY id ASC")
                .use { cursor ->
                    assertEquals(2, cursor.count)
                    assertTrue(cursor.moveToFirst())
                    assertEquals(70L, cursor.getLong(0))
                    assertEquals(20L, cursor.getLong(1))
                    assertTrue(cursor.isNull(2))
                    assertTrue(cursor.moveToNext())
                    assertEquals(71L, cursor.getLong(0))
                    assertTrue(cursor.isNull(1))
                    assertEquals(60L, cursor.getLong(2))
                }
            migrated.query("SELECT logged_entry_id FROM planned_entries WHERE id = 50").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(10L, cursor.getLong(0))
            }
            migrated.query("SELECT title FROM goals WHERE id = 80").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Cook at home", cursor.getString(0))
            }

            // item_photos: preserved with distinct UUIDv4s, null blob_id, and supports multiple null file_names.
            val photoUuids = HashSet<String>()
            migrated.query("SELECT id, uuid, file_name, blob_id, position FROM item_photos ORDER BY id ASC")
                .use { cursor ->
                    assertEquals(2, cursor.count)
                    assertTrue(cursor.moveToFirst())
                    assertEquals(30L, cursor.getLong(0))
                    photoUuids += assertValidUuidV4(cursor.getString(1))
                    assertEquals("salmon-0.enc", cursor.getString(2))
                    assertTrue(cursor.isNull(3))
                    assertEquals(0, cursor.getInt(4))
                    assertTrue(cursor.moveToNext())
                    assertEquals(31L, cursor.getLong(0))
                    photoUuids += assertValidUuidV4(cursor.getString(1))
                    assertEquals("salmon-1.enc", cursor.getString(2))
                    assertTrue(cursor.isNull(3))
                    assertEquals(1, cursor.getInt(4))
                }
            assertEquals(2, photoUuids.size)

            // Multiple pending remote photos with file_name = NULL are allowed despite UNIQUE(file_name).
            migrated.execSQL(
                "INSERT INTO item_photos (uuid, item_id, file_name, blob_id, position, created_at) " +
                    "VALUES ('00000000-0000-4000-8000-000000000090', 20, NULL, 'blob-a', 2, 4000)"
            )
            migrated.execSQL(
                "INSERT INTO item_photos (uuid, item_id, file_name, blob_id, position, created_at) " +
                    "VALUES ('00000000-0000-4000-8000-000000000091', 20, NULL, 'blob-b', 3, 4001)"
            )
            migrated.query("SELECT COUNT(*) FROM item_photos WHERE file_name IS NULL").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(2, cursor.getInt(0))
            }

            // Duplicate non-null file_name is still rejected.
            assertThrows(SQLiteConstraintException::class.java) {
                migrated.execSQL(
                    "INSERT INTO item_photos (uuid, item_id, file_name, blob_id, position, created_at) " +
                        "VALUES ('00000000-0000-4000-8000-000000000092', 20, 'salmon-0.enc', NULL, 4, 4002)"
                )
            }

            // All 7 sync tables exist and start empty.
            val syncTables = listOf(
                "sync_records",
                "sync_bucket_state",
                "sync_own_segments",
                "sync_peers",
                "sync_peer_buckets",
                "sync_local_state",
                "sync_blob_queue"
            )
            for (table in syncTables) {
                migrated.query("SELECT COUNT(*) FROM $table").use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals("Expected $table to be empty after migration", 0, cursor.getInt(0))
                }
            }

            // Required indexes exist on entries and sync_records.
            assertTrue("idx_entries_local_date_slot" in indexNames(migrated, "entries"))
            assertTrue("idx_saved_places_uuid" in indexNames(migrated, "saved_places"))
            assertTrue("idx_planned_entry_items_uuid" in indexNames(migrated, "planned_entry_items"))
            assertTrue("idx_item_photos_uuid" in indexNames(migrated, "item_photos"))
            val syncRecordIndices = indexNames(migrated, "sync_records")
            assertTrue("idx_sync_records_bucket" in syncRecordIndices)
            assertTrue("idx_sync_records_parent_key" in syncRecordIndices)
            assertTrue("idx_sync_records_group_key" in syncRecordIndices)

            // Sync tables accept valid rows.
            migrated.execSQL(
                "INSERT INTO sync_records (entity_type, entity_key, bucket, record_json, max_hlc, parent_key, " +
                    "group_key) VALUES ('ENTRY', '00000000-0000-4000-8000-000000000010', '3f', '{}', " +
                    "'000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f', NULL, '2026-11-22|DINNER')"
            )
            migrated.execSQL(
                "INSERT INTO sync_bucket_state (bucket, dirty, record_count) VALUES ('3f', 1, 1)"
            )
            migrated.execSQL(
                "INSERT INTO sync_own_segments (segment_id, bucket, state, changed_at) " +
                    "VALUES ('0123456789abcdef0123456789abcdef', '3f', 'PENDING', 5000)"
            )
            migrated.execSQL(
                "INSERT INTO sync_peers (device_id, device_hash, display_name, platform, status, max_manifest_seq, " +
                    "merged_manifest_seq, manifest_etag, min_writer_schema_version, last_seen_at) VALUES " +
                    "('9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f', '0123456789abcdef0123456789abcdef', 'Pixel 10', " +
                    "'ANDROID', 'ACTIVE', 1, 0, NULL, 1, 5000)"
            )
            migrated.execSQL(
                "INSERT INTO sync_peer_buckets (device_id, bucket, content_hash) VALUES " +
                    "('9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f', '3f', 'abc')"
            )
            migrated.execSQL(
                "INSERT INTO sync_local_state (id, hlc_wall_ms, hlc_counter, next_manifest_seq, last_synced_at) " +
                    "VALUES (1, 5000, 0, 1, NULL)"
            )
            migrated.execSQL(
                "INSERT INTO sync_blob_queue (blob_id, photo_uuid, direction, state, byte_size, attempt_count, " +
                    "next_retry_at) VALUES ('blob-a', '00000000-0000-4000-8000-000000000090', 'DOWNLOAD', " +
                    "'PENDING', NULL, 0, 0)"
            )

            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
    }

    @Test
    fun migrate8To9_backfillsLocalDateUsingInjectedZoneIdAcrossMidnight() {
        val migrationDbName = "migration-8-to-9-tz-${UUID.randomUUID()}.db"
        // 2026-11-23T02:30:00Z is 2026-11-22 in America/Los_Angeles (UTC-8) and 2026-11-23 in Asia/Tokyo (UTC+9).
        val consumedAt = Instant.parse("2026-11-23T02:30:00Z").toEpochMilli()
        try {
            migrationHelper.createDatabase(migrationDbName, 8).apply {
                execSQL(
                    "INSERT INTO entries (id, uuid, slot, consumed_at, created_at, updated_at) " +
                        "VALUES (10, '00000000-0000-4000-8000-000000000010', 'DINNER', $consumedAt, 1001, 1002)"
                )
                close()
            }

            val migrated = migrationHelper.runMigrationsAndValidate(
                migrationDbName,
                9,
                true,
                MorselDatabaseMigrations.migration8To9 { ZoneId.of("America/Los_Angeles") }
            )
            migrated.query("SELECT local_date FROM entries WHERE id = 10").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("2026-11-22", cursor.getString(0))
            }
            migrated.close()
        } finally {
            context.deleteDatabase(migrationDbName)
        }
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

    private fun assertValidUuidV4(value: String): String {
        val parsed = UUID.fromString(value)
        assertEquals(4, parsed.version())
        assertEquals(2, parsed.variant())
        assertEquals(value, value.lowercase())
        return value
    }

    private fun indexNames(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String): Set<String> {
        val names = HashSet<String>()
        db.query("PRAGMA index_list('$table')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                names += cursor.getString(nameIndex)
            }
        }
        return names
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
