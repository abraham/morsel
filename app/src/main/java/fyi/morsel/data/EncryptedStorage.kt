package fyi.morsel.data

import android.security.keystore.UserNotAuthenticatedException
import android.util.Log
import fyi.morsel.data.crypto.UnrecoverableKeyException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException

sealed interface StorageStatus {
    data object Checking : StorageStatus

    /** Room is running one or more schema migrations on the encrypted database. */
    data object Migrating : StorageStatus

    /**
     * The device is locked so Keystore KEKs with `setUnlockedDeviceRequired(true)` cannot be
     * unwrapped yet (e.g., process started in the background for `MY_PACKAGE_REPLACED` or
     * `BOOT_COMPLETED`). Automatically re-checked once the user unlocks and opens the app.
     */
    data object Locked : StorageStatus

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
    private val isDeviceLocked: () -> Boolean = { false },
    private val transientRetryDelayMillis: Long = DEFAULT_TRANSIENT_RETRY_DELAY_MILLIS,
    private val maxTransientRetries: Int = DEFAULT_MAX_TRANSIENT_RETRIES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logFailure: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) {
    private val _status = MutableStateFlow<StorageStatus>(StorageStatus.Checking)
    val status: StateFlow<StorageStatus> = _status.asStateFlow()

    private val mutex = Mutex()

    suspend fun check() = mutex.withLock { runCheck() }

    /** Opens storage if it is not already [StorageStatus.Ready]; safe to call on foreground resume. */
    suspend fun checkIfNeeded() = mutex.withLock {
        if (_status.value == StorageStatus.Ready) return@withLock
        runCheck()
    }

    /** Called synchronously by the Room migration wrapper as soon as a schema migration starts. */
    fun notifyMigrationStarted() {
        if (_status.value == StorageStatus.Checking) {
            _status.value = StorageStatus.Migrating
        }
    }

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
        if (isDeviceLocked()) {
            _status.value = StorageStatus.Locked
            return
        }
        _status.value = StorageStatus.Checking
        var attempt = 0
        while (true) {
            val outcome = withContext(ioDispatcher) {
                try {
                    openDatabase()
                    loadPhotoKeys()
                    StorageStatus.Ready
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    when {
                        e.isDeviceLockedFailure() || isDeviceLocked() -> StorageStatus.Locked

                        e.isUnrecoverable() -> {
                            logFailure("Encrypted storage is unrecoverable", e)
                            StorageStatus.Failed(unrecoverable = true)
                        }

                        else -> {
                            logFailure("Encrypted storage is temporarily unavailable (attempt ${attempt + 1})", e)
                            StorageStatus.Failed(unrecoverable = false)
                        }
                    }
                }
            }
            if (outcome == StorageStatus.Failed(unrecoverable = false) && attempt < maxTransientRetries) {
                attempt += 1
                if (transientRetryDelayMillis > 0L) {
                    delay(transientRetryDelayMillis)
                }
                if (isDeviceLocked()) {
                    _status.value = StorageStatus.Locked
                    return
                }
                continue
            }
            _status.value = outcome
            return
        }
    }

    private companion object {
        const val TAG = "EncryptedStorage"
        const val DEFAULT_TRANSIENT_RETRY_DELAY_MILLIS = 250L
        const val DEFAULT_MAX_TRANSIENT_RETRIES = 1

        fun Throwable.isUnrecoverable(): Boolean = generateSequence(this) { it.cause }.any {
            it is UnrecoverableKeyException || it is SQLiteNotADatabaseException
        }

        fun Throwable.isDeviceLockedFailure(): Boolean = generateSequence(this) { it.cause }.any {
            it is UserNotAuthenticatedException
        }
    }
}
