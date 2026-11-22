package fyi.morsel.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        ItemEntity::class,
        ItemPhotoEntity::class,
        ItemDraftEntity::class,
        SavedPlaceEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class MorselDatabase : RoomDatabase() {
    abstract fun itemDao(): ItemDao

    private var keying: SqlCipherKeying? = null

    /**
     * Rekeys the database under a new random DBK with a two-phase commit, so power loss at any point leaves
     * it openable. Must be called while no queries or transactions are running.
     */
    fun rotateDatabaseKey() {
        val keying = checkNotNull(keying) { "Database is not encrypted" }
        keying.rotateKey(openHelper.writableDatabase as SQLiteDatabase)
    }

    /**
     * Room's journal mode only chooses WAL or not; SQLCipher then applies SQLite's default (DELETE) after the
     * connection is keyed, so TRUNCATE is set explicitly every time a connection opens.
     */
    private object TruncateJournalCallback : Callback() {
        override fun onOpen(db: SupportSQLiteDatabase) {
            db.query("PRAGMA journal_mode = TRUNCATE").use { it.moveToFirst() }
        }
    }

    companion object {
        const val DATABASE_NAME = "morsel.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `uuid` TEXT NOT NULL,
                        `type` TEXT NOT NULL DEFAULT 'FOOD',
                        `description` TEXT NOT NULL,
                        `consumed_at` INTEGER NOT NULL,
                        `location_label` TEXT,
                        `location_address` TEXT,
                        `location_latitude` REAL,
                        `location_longitude` REAL,
                        `location_osm_type` TEXT,
                        `location_osm_id` INTEGER,
                        `location_source` TEXT,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `idx_items_uuid` ON `items` (`uuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_items_consumed_at` ON `items` (`consumed_at`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_items_type_consumed_at` ON `items` (`type`, `consumed_at`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `item_photos` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `item_id` INTEGER NOT NULL,
                        `file_name` TEXT NOT NULL,
                        `position` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`item_id`) REFERENCES `items`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_item_photos_item_id` ON `item_photos` (`item_id`)")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_file_name` ON `item_photos` (`file_name`)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_item_photos_item_id_position` " +
                        "ON `item_photos` (`item_id`, `position`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `item_drafts` (
                        `id` TEXT NOT NULL,
                        `item_id` INTEGER,
                        `type` TEXT NOT NULL DEFAULT 'FOOD',
                        `description` TEXT NOT NULL,
                        `consumed_at` INTEGER NOT NULL,
                        `initial_consumed_at` INTEGER NOT NULL,
                        `location_label` TEXT,
                        `location_address` TEXT,
                        `location_latitude` REAL,
                        `location_longitude` REAL,
                        `location_osm_type` TEXT,
                        `location_osm_id` INTEGER,
                        `location_source` TEXT,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `idx_item_drafts_updated_at` ON `item_drafts` (`updated_at`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `saved_places` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `label` TEXT NOT NULL,
                        `address` TEXT,
                        `latitude` REAL,
                        `longitude` REAL,
                        `osm_type` TEXT,
                        `osm_id` INTEGER,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `idx_saved_places_updated_at` ON `saved_places` (`updated_at`)"
                )

                db.execSQL(
                    """
                    INSERT INTO `items` (
                        `id`, `uuid`, `type`, `description`, `consumed_at`, `created_at`, `updated_at`
                    )
                    SELECT
                        `id`,
                        lower(
                            hex(randomblob(4)) || '-' ||
                            hex(randomblob(2)) || '-4' ||
                            substr(hex(randomblob(2)), 2) || '-' ||
                            substr('89ab', (random() & 3) + 1, 1) ||
                            substr(hex(randomblob(2)), 2) || '-' ||
                            hex(randomblob(6))
                        ),
                        'FOOD',
                        `description`,
                        `eaten_at`,
                        `created_at`,
                        `updated_at`
                    FROM `meals`
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT INTO `item_photos` (`id`, `item_id`, `file_name`, `position`, `created_at`)
                    SELECT `id`, `meal_id`, `file_name`, `position`, `created_at`
                    FROM `meal_photos`
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    INSERT INTO `item_drafts` (
                        `id`, `item_id`, `type`, `description`, `consumed_at`, `initial_consumed_at`, `updated_at`
                    )
                    SELECT `id`, `meal_id`, 'FOOD', `description`, `eaten_at`, `initial_eaten_at`, `updated_at`
                    FROM `meal_drafts`
                    """.trimIndent()
                )

                db.execSQL("DROP TABLE `meal_photos`")
                db.execSQL("DROP TABLE `meal_drafts`")
                db.execSQL("DROP TABLE `meals`")
            }
        }

        fun create(
            context: Context,
            keyProvider: DatabaseKeyProvider,
            databaseName: String = DATABASE_NAME
        ): MorselDatabase {
            val appContext = context.applicationContext
            val keying = SqlCipherKeying(keyProvider)
            // Native library loading, rotation recovery, and Keystore unwrapping run on Room's query
            // executor when the database is first opened, keeping them off the main thread at startup.
            val factory = DeferredOpenHelperFactory {
                System.loadLibrary("sqlcipher")
                keying.recoverInterruptedRotation(appContext.getDatabasePath(databaseName))
                SupportOpenHelperFactory(keying.keySpecBuffer, keying, false)
            }

            return Room.databaseBuilder(appContext, MorselDatabase::class.java, databaseName)
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_1_2)
                // No -wal/-shm sidecar files left lingering next to the database.
                .setJournalMode(JournalMode.TRUNCATE)
                .addCallback(TruncateJournalCallback)
                .build()
                .also { it.keying = keying }
        }
    }
}
