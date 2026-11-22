package fyi.morsel.data.db

import android.database.sqlite.SQLiteException
import fyi.morsel.data.crypto.UnrecoverableKeyException
import java.io.File
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook

/**
 * Keys SQLCipher connections with the DBK in raw-key mode (`x'<64 hex>'`): the DBK already has full
 * 256-bit entropy, so SQLCipher's PBKDF2 passphrase derivation would only add startup latency.
 */
internal class SqlCipherKeying(private val keyProvider: DatabaseKeyProvider) : SQLiteDatabaseHook {
    // SQLCipher keys every new connection from a key array it holds on to: its open helper keeps this one
    // for each new database instance. The buffers are filled just before keying and wiped right after, so
    // each connection gets the real key without it lingering in memory between opens.
    val keySpecBuffer = ByteArray(RAW_KEY_SPEC_BYTES)

    // After a rotation, the open database instance keys reconnects from the array given to changePassword.
    @Volatile
    private var rotatedKeySpecBuffer: ByteArray? = null

    override fun preKey(connection: SQLiteConnection) {
        val key = keyProvider.getOrCreateKey()
        try {
            encodeRawKeySpec(key, keySpecBuffer)
            rotatedKeySpecBuffer?.let { encodeRawKeySpec(key, it) }
        } finally {
            key.fill(0)
        }
    }

    override fun postKey(connection: SQLiteConnection) {
        keySpecBuffer.fill(0)
        rotatedKeySpecBuffer?.fill(0)
        // Zero SQLCipher's freed native memory, overwrite deleted rows on disk instead of leaving them in
        // free pages, and keep temporary tables (sorts, subqueries) in memory instead of unencrypted files.
        connection.executeRaw("PRAGMA cipher_memory_security = ON", null, null)
        connection.executeRaw("PRAGMA secure_delete = ON", null, null)
        connection.executeRaw("PRAGMA temp_store = MEMORY", null, null)
    }

    /** Rekeys [database] under a new DBK. Must not run while other work holds the connection. */
    fun rotateKey(database: SQLiteDatabase) = keyProvider.withRotationLock { rotateKeyLocked(database) }

    private fun rotateKeyLocked(database: SQLiteDatabase) {
        val nextKeySpec = ByteArray(RAW_KEY_SPEC_BYTES)
        val key = keyProvider.beginRotation()
        try {
            encodeRawKeySpec(key, nextKeySpec)
        } finally {
            key.fill(0)
        }
        try {
            // SQLCipher only rekeys when the new array's contents differ from the configured one, and then
            // keys this instance's later connections from the array it was given, so it's tracked for preKey.
            database.changePassword(nextKeySpec)
        } catch (e: RuntimeException) {
            nextKeySpec.fill(0)
            keyProvider.abandonRotation()
            throw e
        }
        rotatedKeySpecBuffer = nextKeySpec
        nextKeySpec.fill(0)
        keyProvider.commitRotation()
    }

    /**
     * Resolves a rotation interrupted by process death, before the database is opened. The committed DBK is
     * tried first: an interrupted rekey leaves a rollback journal that only the old key can replay.
     */
    fun recoverInterruptedRotation(databaseFile: File) = keyProvider.withRotationLock {
        if (!keyProvider.hasPendingRotation()) return@withRotationLock
        if (databaseFile.length() == 0L) {
            keyProvider.abandonRotation()
            return@withRotationLock
        }
        val committedKey = keyProvider.getOrCreateKey()
        val committedOpens = try {
            opensWith(databaseFile, committedKey)
        } finally {
            committedKey.fill(0)
        }
        // Only once the committed key is known to work is the pending key safe to discard.
        if (committedOpens) {
            keyProvider.abandonRotation()
            return@withRotationLock
        }
        val pendingKey = try {
            keyProvider.pendingKey()
        } catch (_: UnrecoverableKeyException) {
            // Neither key is usable: keep both files and let the open fail closed.
            return@withRotationLock
        }
        try {
            if (opensWith(databaseFile, pendingKey)) keyProvider.commitRotation()
        } finally {
            pendingKey.fill(0)
        }
    }

    private fun opensWith(databaseFile: File, key: ByteArray): Boolean {
        val keySpec = ByteArray(RAW_KEY_SPEC_BYTES)
        encodeRawKeySpec(key, keySpec)
        return try {
            SQLiteDatabase.openDatabase(databaseFile.path, keySpec, null, SQLiteDatabase.OPEN_READWRITE, null, null)
                .use { db -> db.rawQuery("SELECT count(*) FROM sqlite_master", null).use { it.moveToFirst() } }
        } catch (_: SQLiteException) {
            false
        } finally {
            keySpec.fill(0)
        }
    }

    companion object {
        const val RAW_KEY_SPEC_BYTES = 3 + DatabaseKeyProvider.KEY_BYTES * 2
        private val HEX_DIGITS = "0123456789abcdef".toByteArray(Charsets.US_ASCII)
        private const val NIBBLE_BITS = 4
        private const val NIBBLE_MASK = 0x0F
        private const val BYTE_MASK = 0xFF

        /** Writes `x'<hex>'` into [into] without creating an immutable String copy of the key. */
        fun encodeRawKeySpec(key: ByteArray, into: ByteArray) {
            require(key.size == DatabaseKeyProvider.KEY_BYTES) { "Unexpected database key length" }
            require(into.size == RAW_KEY_SPEC_BYTES) { "Unexpected key spec buffer length" }
            into[0] = 'x'.code.toByte()
            into[1] = '\''.code.toByte()
            for (i in key.indices) {
                val value = key[i].toInt() and BYTE_MASK
                into[2 + i * 2] = HEX_DIGITS[value ushr NIBBLE_BITS]
                into[3 + i * 2] = HEX_DIGITS[value and NIBBLE_MASK]
            }
            into[into.lastIndex] = '\''.code.toByte()
        }
    }
}
