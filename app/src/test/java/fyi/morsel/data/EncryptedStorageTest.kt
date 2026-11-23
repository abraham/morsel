package fyi.morsel.data

import android.security.keystore.UserNotAuthenticatedException
import fyi.morsel.data.crypto.UnrecoverableKeyException
import java.io.IOException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class EncryptedStorageTest {
    @Test
    fun check_classifiesMissingKeysAsUnrecoverableAndOtherFailuresAsRetryable() = runTest {
        var failure: Exception? = UnrecoverableKeyException("KEK missing")
        val storage = EncryptedStorage(
            openDatabase = { failure?.let { throw IOException("open failed", it) } },
            loadPhotoKeys = {},
            wipe = {},
            transientRetryDelayMillis = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            logFailure = { _, _ -> }
        )

        storage.check()
        assertEquals(StorageStatus.Failed(unrecoverable = true), storage.status.value)

        failure = IOException("No space left on device")
        storage.check()
        assertEquals(StorageStatus.Failed(unrecoverable = false), storage.status.value)

        failure = null
        storage.check()
        assertEquals(StorageStatus.Ready, storage.status.value)
    }

    @Test
    fun check_recoversAutomaticallyFromSingleTransientStartupFailure() = runTest {
        var attempts = 0
        val storage = EncryptedStorage(
            openDatabase = {
                attempts += 1
                if (attempts == 1) throw IOException("Transient post-update Keystore hiccup")
            },
            loadPhotoKeys = {},
            wipe = {},
            transientRetryDelayMillis = 10L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            logFailure = { _, _ -> }
        )

        storage.check()

        assertEquals(2, attempts)
        assertEquals(StorageStatus.Ready, storage.status.value)
    }

    @Test
    fun check_staysLockedWhileDeviceLockedAndOpensWhenUnlockedViaCheckIfNeeded() = runTest {
        var locked = true
        var openCount = 0
        val storage = EncryptedStorage(
            openDatabase = {
                openCount += 1
                if (locked) throw UserNotAuthenticatedException("Device locked")
            },
            loadPhotoKeys = {},
            wipe = {},
            isDeviceLocked = { locked },
            transientRetryDelayMillis = 0L,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            logFailure = { _, _ -> }
        )

        // Background startup while locked enters Locked without touching Keystore or failing.
        storage.check()
        assertEquals(StorageStatus.Locked, storage.status.value)
        assertEquals(0, openCount)

        // Once unlocked, foreground checkIfNeeded() opens storage cleanly and stays idempotent.
        locked = false
        storage.checkIfNeeded()
        assertEquals(StorageStatus.Ready, storage.status.value)
        assertEquals(1, openCount)

        storage.checkIfNeeded()
        assertEquals(1, openCount)
    }

    @Test
    fun check_transitionsThroughMigratingWhenMigrationStartsDuringOpen() = runTest {
        val observed = mutableListOf<StorageStatus>()
        lateinit var storage: EncryptedStorage
        storage = EncryptedStorage(
            openDatabase = {
                observed += storage.status.value
                storage.notifyMigrationStarted()
                observed += storage.status.value
            },
            loadPhotoKeys = {},
            wipe = {},
            ioDispatcher = StandardTestDispatcher(testScheduler),
            logFailure = { _, _ -> }
        )

        storage.check()
        observed += storage.status.value

        assertEquals(
            listOf(StorageStatus.Checking, StorageStatus.Migrating, StorageStatus.Ready),
            observed
        )
    }

    @Test
    fun reset_wipesThenOpensFreshStorage() = runTest {
        var wiped = false
        val storage = EncryptedStorage(
            openDatabase = { if (!wiped) throw UnrecoverableKeyException("KEK missing") },
            loadPhotoKeys = {},
            wipe = { wiped = true },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            logFailure = { _, _ -> }
        )
        storage.check()

        storage.reset()

        assertEquals(true, wiped)
        assertEquals(StorageStatus.Ready, storage.status.value)
    }
}
