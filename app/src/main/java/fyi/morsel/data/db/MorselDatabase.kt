package fyi.morsel.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        MealEntity::class,
        MealPhotoEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class MorselDatabase : RoomDatabase() {
    abstract fun mealDao(): MealDao

    companion object {
        const val DATABASE_NAME = "morsel.db"

        fun create(
            context: Context,
            keyProvider: DatabaseKeyProvider,
            databaseName: String = DATABASE_NAME
        ): MorselDatabase {
            // Native library loading and Keystore unwrapping run on Room's query executor when the
            // database is first opened, keeping them off the main thread during app startup.
            val factory = DeferredOpenHelperFactory {
                System.loadLibrary("sqlcipher")

                // SQLCipher keys every new connection (first open, reopen, extra pool connections)
                // from this same array. Fill it just before keying and wipe it right after, so each
                // connection gets the real passphrase without it lingering in memory between opens.
                val passphraseBuffer = ByteArray(DatabaseKeyProvider.PASSPHRASE_BYTES)
                val hook = object : SQLiteDatabaseHook {
                    override fun preKey(connection: SQLiteConnection) {
                        val passphrase = keyProvider.getOrCreatePassphrase()
                        try {
                            passphrase.copyInto(passphraseBuffer)
                        } finally {
                            passphrase.fill(0)
                        }
                    }

                    override fun postKey(connection: SQLiteConnection) {
                        passphraseBuffer.fill(0)
                    }
                }
                SupportOpenHelperFactory(passphraseBuffer, hook, false)
            }

            return Room.databaseBuilder(
                context.applicationContext,
                MorselDatabase::class.java,
                databaseName
            )
                .openHelperFactory(factory)
                .setJournalMode(JournalMode.TRUNCATE)
                .build()
        }
    }
}
