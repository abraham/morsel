package fyi.morsel.data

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
