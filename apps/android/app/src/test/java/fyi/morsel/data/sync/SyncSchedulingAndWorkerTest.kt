package fyi.morsel.data.sync

import androidx.work.ListenableWorker
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.Executors
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSchedulingAndWorkerTest {

    private class RecordingWorkBackend : SyncWorkBackend {
        var periodicSyncHours: Long? = null
        var periodicPhotoHours: Long? = null
        var cancelAllCalls: Int = 0

        override fun schedulePeriodicSync(intervalHours: Long) {
            periodicSyncHours = intervalHours
        }

        override fun cancelPeriodicSync() {
            periodicSyncHours = null
        }

        override fun schedulePeriodicPhotoSync(intervalHours: Long) {
            periodicPhotoHours = intervalHours
        }

        override fun cancelPeriodicPhotoSync() {
            periodicPhotoHours = null
        }

        override fun cancelAllSyncWork() {
            cancelAllCalls += 1
            periodicSyncHours = null
            periodicPhotoHours = null
        }
    }

    @Test
    fun syncWorkerRunner_lockedDeviceSkipsSilentlyReturningSuccessNeverRetry() = runTest {
        var storageChecked = false
        var engineCalled = false

        val result = SyncWorkerRunner.execute(
            mode = SyncWorker.MODE_FULL,
            isDeviceLocked = { true },
            ensureStorageReady = {
                storageChecked = true
                true
            },
            isSyncEnabled = { true },
            runFullCycle = {
                engineCalled = true
                SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L)
            },
            runPhotoSyncOnly = {
                engineCalled = true
                SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L)
            }
        )

        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue("Storage must not be opened while device is locked", !storageChecked)
        assertTrue("SyncEngine must not run while device is locked", !engineCalled)
    }

    @Test
    fun syncWorkerRunner_mapsOutcomesAndRoutesPhotoOnlyMode() = runTest {
        var photoOnlyCalled = 0
        var fullCalled = 0

        val photoRes = SyncWorkerRunner.execute(
            mode = SyncWorker.MODE_PHOTOS_ONLY,
            isDeviceLocked = { false },
            ensureStorageReady = { true },
            isSyncEnabled = { true },
            runFullCycle = {
                fullCalled += 1
                SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L)
            },
            runPhotoSyncOnly = {
                photoOnlyCalled += 1
                SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L)
            }
        )
        assertEquals(ListenableWorker.Result.success(), photoRes)
        assertEquals(1, photoOnlyCalled)
        assertEquals(0, fullCalled)

        // Transient failure -> Result.retry().
        val transientRes = SyncWorkerRunner.execute(
            mode = SyncWorker.MODE_FULL,
            isDeviceLocked = { false },
            ensureStorageReady = { true },
            isSyncEnabled = { true },
            runFullCycle = { SyncCycleOutcome.Failed(SyncStorageErrorKind.TRANSIENT, "offline") },
            runPhotoSyncOnly = { SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L) }
        )
        assertEquals(ListenableWorker.Result.retry(), transientRes)

        // Auth failure / Paused / Skipped -> Result.success() (never spin retries).
        for (outcome in listOf(
            SyncCycleOutcome.Failed(SyncStorageErrorKind.AUTH_FAILED, "bad pw"),
            SyncCycleOutcome.Paused(SyncPauseReason.VAULT_REKEYED, "re-keyed"),
            SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
        )) {
            val res = SyncWorkerRunner.execute(
                mode = SyncWorker.MODE_FULL,
                isDeviceLocked = { false },
                ensureStorageReady = { true },
                isSyncEnabled = { true },
                runFullCycle = { outcome },
                runPhotoSyncOnly = { outcome }
            )
            assertEquals(ListenableWorker.Result.success(), res)
        }
    }

    @Test
    fun scheduler_appliesPeriodicCadenceAndWifiOnlyConstraints() = runTest {
        val prefs = InMemorySyncPreferencesStore(SyncPreferences(enabled = false))
        val backend = RecordingWorkBackend()
        val scheduler = SyncScheduler(
            preferencesStore = prefs,
            workBackend = backend,
            runSyncCycle = { SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L) },
            scope = backgroundScope
        )

        // Disabled -> cancels everything.
        scheduler.refreshPeriodicSchedule()
        assertNull(backend.periodicSyncHours)
        assertNull(backend.periodicPhotoHours)

        // Enabled with default 6h + wifiOnlyPhotos=true -> both periodic sync and unmetered photo sync scheduled.
        prefs.setEnabled(true)
        scheduler.refreshPeriodicSchedule()
        assertEquals(6L, backend.periodicSyncHours)
        assertEquals(6L, backend.periodicPhotoHours)

        // Hourly + wifiOnlyPhotos=false -> 1h sync only, photo-only worker cancelled.
        prefs.setCadence(SyncCadence.HOURLY)
        prefs.setWifiOnlyPhotos(false)
        scheduler.refreshPeriodicSchedule()
        assertEquals(1L, backend.periodicSyncHours)
        assertNull(backend.periodicPhotoHours)

        // Daily + wifiOnlyPhotos=true -> 24h both.
        prefs.setCadence(SyncCadence.DAILY)
        prefs.setWifiOnlyPhotos(true)
        scheduler.refreshPeriodicSchedule()
        assertEquals(24L, backend.periodicSyncHours)
        assertEquals(24L, backend.periodicPhotoHours)

        // Foreground-only -> cancels periodic workers.
        prefs.setCadence(SyncCadence.FOREGROUND_ONLY)
        scheduler.refreshPeriodicSchedule()
        assertNull(backend.periodicSyncHours)
        assertNull(backend.periodicPhotoHours)
    }

    @Test
    fun scheduler_debouncesForeground30sCoalescesMutations5sAndAllowsImmediateSyncNow() = runTest {
        var nowMs = 1_750_000_000_000L
        val clock = object : Clock() {
            override fun getZone() = ZoneOffset.UTC
            override fun withZone(zone: java.time.ZoneId?) = this
            override fun instant(): Instant = Instant.ofEpochMilli(nowMs)
        }
        val prefs = InMemorySyncPreferencesStore(SyncPreferences(enabled = true))
        val backend = RecordingWorkBackend()
        var syncCount = 0
        val scheduler = SyncScheduler(
            preferencesStore = prefs,
            workBackend = backend,
            runSyncCycle = {
                syncCount += 1
                SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = nowMs)
            },
            scope = this,
            clock = clock
        )

        // 1. Foreground triggers immediately, then suppresses calls within 30s, then fires at >= 30s.
        val job1 = scheduler.onAppForeground()
        assertTrue("Expected non-null foreground job", job1 != null)
        advanceUntilIdle()
        assertEquals(1, syncCount)

        nowMs += 29_999L
        assertNull(scheduler.onAppForeground())
        assertEquals(1, syncCount)

        nowMs += 1L
        scheduler.onAppForeground()
        advanceUntilIdle()
        assertEquals(2, syncCount)

        // 2. Rapid local mutations coalesce into ONE cycle 5s after the last edit!
        repeat(5) {
            scheduler.onLocalMutation()
            advanceTimeBy(1_000L)
        }
        assertEquals(2, syncCount)
        advanceTimeBy(4_001L)
        advanceUntilIdle()
        assertEquals(3, syncCount)

        // 3. Manual syncNow() bypasses both 30s foreground and pending 5s mutation debounce.
        scheduler.onLocalMutation()
        advanceTimeBy(1_000L)
        val manual = scheduler.syncNow()
        assertTrue(manual is SyncCycleOutcome.Completed)
        assertEquals(4, syncCount)
        // Pending debounced job was cancelled by syncNow(), so advancing time doesn't run an extra cycle!
        advanceTimeBy(10_000L)
        advanceUntilIdle()
        assertEquals(4, syncCount)

        // 4. cancelAll() cancels pending mutation job and WorkManager work.
        scheduler.onLocalMutation()
        scheduler.cancelAll()
        advanceTimeBy(10_000L)
        advanceUntilIdle()
        assertEquals(4, syncCount)
        assertEquals(1, backend.cancelAllCalls)
    }

    @Test
    fun scheduler_catchesUnexpectedExceptionsInBackgroundTriggersWithoutCrashingScope() = runTest {
        val prefs = InMemorySyncPreferencesStore(SyncPreferences(enabled = true))
        val backend = RecordingWorkBackend()
        val logged = mutableListOf<String>()
        val scheduler = SyncScheduler(
            preferencesStore = prefs,
            workBackend = backend,
            runSyncCycle = { throw UnsupportedOperationException("parser failure") },
            scope = this,
            logWarning = { message, _ -> logged += message }
        )

        scheduler.onAppForeground()
        advanceUntilIdle()
        assertEquals(1, logged.size)

        scheduler.onLocalMutation()
        advanceTimeBy(SyncScheduler.MUTATION_DEBOUNCE_MS + 1L)
        advanceUntilIdle()
        assertEquals(2, logged.size)
    }

    @Test
    fun refreshPeriodicSchedule_dispatchesWorkBackendOffCallerThread() = runTest {
        val callerThread = Thread.currentThread().name
        val observedThreads = mutableListOf<String>()
        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sync-scheduler-io-test")
        }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val prefs = InMemorySyncPreferencesStore(SyncPreferences(enabled = true))
            val backend = object : SyncWorkBackend {
                override fun schedulePeriodicSync(intervalHours: Long) {
                    observedThreads += Thread.currentThread().name
                }

                override fun cancelPeriodicSync() {
                    observedThreads += Thread.currentThread().name
                }

                override fun schedulePeriodicPhotoSync(intervalHours: Long) {
                    observedThreads += Thread.currentThread().name
                }

                override fun cancelPeriodicPhotoSync() {
                    observedThreads += Thread.currentThread().name
                }

                override fun cancelAllSyncWork() {
                    observedThreads += Thread.currentThread().name
                }
            }
            val scheduler = SyncScheduler(
                preferencesStore = prefs,
                workBackend = backend,
                runSyncCycle = { SyncCycleOutcome.Completed(SyncPullResult(), null, syncedAtEpochMs = 1L) },
                scope = backgroundScope,
                ioDispatcher = ioDispatcher
            )

            scheduler.refreshPeriodicSchedule()
            assertTrue(observedThreads.isNotEmpty())
            assertTrue(
                "Expected WorkManager calls on sync-scheduler-io-test (caller=$callerThread, observed=$observedThreads)",
                observedThreads.all { it == "sync-scheduler-io-test" && it != callerThread }
            )
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
        }
    }
}
