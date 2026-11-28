package fyi.morsel.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        EntryEntity::class,
        ItemEntity::class,
        ItemPhotoEntity::class,
        EntryDraftEntity::class,
        EntryDraftItemEntity::class,
        SavedPlaceEntity::class,
        SavedMealEntity::class,
        PlannedEntryEntity::class,
        PlannedEntryItemEntity::class,
        SignalEventEntity::class,
        ShoppingListStateEntity::class,
        ShoppingListItemEntity::class,
        GoalEntity::class,
        ItemPlateOverrideEntity::class,
        PhrasePlateOverrideEntity::class,
        SyncRecordEntity::class,
        SyncBucketStateEntity::class,
        SyncOwnSegmentEntity::class,
        SyncPeerEntity::class,
        SyncPeerBucketEntity::class,
        SyncLocalStateEntity::class,
        SyncBlobQueueEntity::class
    ],
    version = 10,
    exportSchema = true
)
abstract class MorselDatabase : RoomDatabase() {
    abstract fun entryDao(): EntryDao

    abstract fun entryDraftDao(): EntryDraftDao

    abstract fun savedPlaceDao(): SavedPlaceDao

    abstract fun savedMealDao(): SavedMealDao

    abstract fun plannedEntryDao(): PlannedEntryDao

    abstract fun signalEventDao(): SignalEventDao

    abstract fun shoppingListDao(): ShoppingListDao

    abstract fun goalDao(): GoalDao

    abstract fun foodHistoryDao(): FoodHistoryDao

    abstract fun mealBalanceDao(): MealBalanceDao

    abstract fun syncLocalStateDao(): SyncLocalStateDao

    abstract fun syncRecordDao(): SyncRecordDao

    abstract fun syncBucketStateDao(): SyncBucketStateDao

    abstract fun syncOwnSegmentDao(): SyncOwnSegmentDao

    abstract fun syncPeerDao(): SyncPeerDao

    abstract fun syncBlobQueueDao(): SyncBlobQueueDao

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

        fun create(
            context: Context,
            keyProvider: DatabaseKeyProvider,
            databaseName: String = DATABASE_NAME,
            onMigrationStarted: () -> Unit = {}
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
                .addMigrations(*MorselDatabaseMigrations.all(onMigrationStarted))
                // No -wal/-shm sidecar files left lingering next to the database.
                .setJournalMode(JournalMode.TRUNCATE)
                .addCallback(TruncateJournalCallback)
                .build()
                .also { it.keying = keying }
        }
    }
}
