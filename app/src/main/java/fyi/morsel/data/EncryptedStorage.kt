package fyi.morsel.data

import android.util.Log
import fyi.morsel.data.crypto.UnrecoverableKeyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException

sealed interface StorageStatus {
    data object Checking : StorageStatus

    data object Ready : StorageStatus

    /**
     * Encrypted storage can't be opened. If [unrecoverable], its keys are gone or damaged and only an explicit
     * reset helps; otherwise the cause may be transient (e.g. a full disk) and retrying can succeed.
     */
    data class Failed(val unrecoverable: Boolean) : StorageStatus
}

/**
 * Opens the encrypted database and photo keyset before any screen uses them, so missing or damaged keys fail
 * closed with a recovery prompt instead of crashing, silently regenerating keys, or deleting data.
 */
class EncryptedStorage(
    private val openDatabase: () -> Unit,
    private val loadPhotoKeys: () -> Unit,
    private val wipe: suspend () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logFailure: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) {
    private val _status = MutableStateFlow<StorageStatus>(StorageStatus.Checking)
    val status: StateFlow<StorageStatus> = _status.asStateFlow()

    private val mutex = Mutex()

    suspend fun check() = mutex.withLock { runCheck() }

    /** Permanently deletes all meals, photos, and keys, then starts over with fresh keys. User-confirmed only. */
    suspend fun reset() = mutex.withLock {
        _status.value = StorageStatus.Checking
        try {
            withContext(ioDispatcher) { wipe() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logFailure("Encrypted storage reset failed", e)
            _status.value = StorageStatus.Failed(unrecoverable = true)
            return@withLock
        }
        runCheck()
    }

    private suspend fun runCheck() {
        _status.value = StorageStatus.Checking
        _status.value = withContext(ioDispatcher) {
            try {
                openDatabase()
                loadPhotoKeys()
                StorageStatus.Ready
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logFailure("Encrypted storage is unavailable", e)
                StorageStatus.Failed(unrecoverable = e.isUnrecoverable())
            }
        }
    }

    private companion object {
        const val TAG = "EncryptedStorage"

        fun Throwable.isUnrecoverable(): Boolean = generateSequence(this) { it.cause }.any {
            it is UnrecoverableKeyException || it is SQLiteNotADatabaseException
        }
    }
}
