package fyi.morsel.data.db

import android.content.Context
import fyi.morsel.data.crypto.AndroidKeystoreKeyEncryptionKeys
import fyi.morsel.data.crypto.KeyEncryptionKeys
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.crypto.WrappedKeyFile
import fyi.morsel.data.moveFileAtomically
import java.io.File
import java.security.SecureRandom

/**
 * Owns the random 256-bit SQLCipher database key (DBK), stored wrapped by a Keystore KEK in
 * `noBackupFilesDir`. Callers must zero every returned [ByteArray] once they're done with it.
 *
 * Key rotation is two-phase so power loss can't strand the database: the new key is first written to a
 * pending file, the database is rekeyed, and only then is the pending file moved over the committed one.
 */
class DatabaseKeyProvider(
    private val keyFile: WrappedKeyFile,
    private val pendingKeyFile: WrappedKeyFile,
    databaseFile: Lazy<File>,
    private val secureRandom: SecureRandom = SecureRandom()
) {
    private val databaseFile: File by databaseFile
    private val lock = Any()

    // Serializes whole rotations. Separate from [lock] because a rekey calls into SQLCipher, which may open a
    // connection whose preKey needs [lock].
    private val rotationLock = Any()

    internal fun <T> withRotationLock(block: () -> T): T = synchronized(rotationLock, block)

    fun getOrCreateKey(): ByteArray = synchronized(lock) {
        if (keyFile.exists()) {
            return@synchronized readValidated(keyFile)
        }
        // SQLite creates an empty file before the connection is keyed, so only a non-empty file holds data.
        if (databaseFile.length() > 0) {
            // Never mint a new key for an existing database: it would silently orphan the user's data.
            throw UnrecoverableKeyException("Database exists but its key file is missing")
        }
        val key = newKey()
        try {
            keyFile.write(key, WrappedKeyFile.FIRST_KEK_VERSION)
            key.copyOf()
        } finally {
            key.fill(0)
        }
    }

    /**
     * Re-wraps the DBK under a new Keystore KEK without touching the database. Refused while a rekey is
     * pending: the pending DBK is wrapped under the current KEK, which this would delete.
     */
    fun rotateKek(): Int = withRotationLock {
        synchronized(lock) {
            check(!pendingKeyFile.exists()) { "A database key rotation is pending" }
            keyFile.rotateKek()
        }
    }

    /** Phase one of a rekey: generates and durably stores the next DBK, which is returned. */
    internal fun beginRotation(): ByteArray = synchronized(lock) {
        val key = newKey()
        try {
            pendingKeyFile.write(key, keyFile.kekVersion())
            key.copyOf()
        } finally {
            key.fill(0)
        }
    }

    /** Phase two, once the database has been rekeyed: the pending DBK becomes the committed one. */
    internal fun commitRotation() = synchronized(lock) {
        moveFileAtomically(pendingKeyFile.file, keyFile.file)
    }

    internal fun abandonRotation() = synchronized(lock) {
        pendingKeyFile.delete()
    }

    /** Deletes the wrapped keys and their KEKs. Only for an explicit, user-confirmed reset. */
    fun destroy() = synchronized(lock) {
        pendingKeyFile.delete()
        keyFile.destroy()
    }

    internal fun hasPendingRotation(): Boolean = synchronized(lock) { pendingKeyFile.exists() }

    /** The DBK of an interrupted rotation. Throws [UnrecoverableKeyException] if it can't be read. */
    internal fun pendingKey(): ByteArray = synchronized(lock) { readValidated(pendingKeyFile) }

    private fun newKey(): ByteArray = ByteArray(KEY_BYTES).also(secureRandom::nextBytes)

    private fun readValidated(file: WrappedKeyFile): ByteArray {
        val key = file.read()
        if (key.size != KEY_BYTES) {
            key.fill(0)
            throw UnrecoverableKeyException("Unexpected database key length: ${key.size}")
        }
        return key
    }

    companion object {
        const val KEY_FILE_NAME = "morsel_db.key"
        const val KEY_BYTES = 32
        internal const val KEY_DOMAIN = "db-key"

        fun create(
            context: Context,
            databaseName: String = MorselDatabase.DATABASE_NAME,
            keks: KeyEncryptionKeys =
                AndroidKeystoreKeyEncryptionKeys(AndroidKeystoreKeyEncryptionKeys.DATABASE_ALIAS_PREFIX),
            keyFileName: String = KEY_FILE_NAME
        ): DatabaseKeyProvider {
            val appContext = context.applicationContext
            val noBackupDir = lazy { appContext.noBackupFilesDir }
            return DatabaseKeyProvider(
                keyFile = WrappedKeyFile(lazy { File(noBackupDir.value, keyFileName) }, KEY_DOMAIN, keks),
                // Same domain: the pending envelope is later moved over the committed one as-is.
                pendingKeyFile = WrappedKeyFile(
                    lazy { File(noBackupDir.value, "$keyFileName$PENDING_SUFFIX") },
                    KEY_DOMAIN,
                    keks
                ),
                databaseFile = lazy { appContext.getDatabasePath(databaseName) }
            )
        }

        private const val PENDING_SUFFIX = ".pending"
    }
}
