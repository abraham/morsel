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
            System.loadLibrary("sqlcipher")

            val passphrase = keyProvider.getOrCreatePassphrase()
            // TRUNCATE mode keeps a single SQLite connection so the passphrase array can be
            // wiped immediately after SQLCipher keys the connection in postKey.
            val hook = object : SQLiteDatabaseHook {
                override fun preKey(connection: SQLiteConnection) = Unit

                override fun postKey(connection: SQLiteConnection) {
                    passphrase.fill(0)
                }
            }
            val factory = SupportOpenHelperFactory(passphrase, hook, false)

            return try {
                Room.databaseBuilder(
                    context.applicationContext,
                    MorselDatabase::class.java,
                    databaseName
                )
                    .openHelperFactory(factory)
                    .setJournalMode(JournalMode.TRUNCATE)
                    .build()
            } catch (e: Throwable) {
                passphrase.fill(0)
                throw e
            }
        }
    }
}
