package fyi.morsel.ui.sync

import fyi.morsel.data.db.SyncLocalStateEntity
import fyi.morsel.data.db.SyncPeerEntity
import fyi.morsel.data.sync.FakeSyncBlobQueueDao
import fyi.morsel.data.sync.FakeSyncLocalStateDao
import fyi.morsel.data.sync.FakeSyncPeerDao
import fyi.morsel.data.sync.InMemorySyncPreferencesStore
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.data.sync.SyncPeerStatuses
import fyi.morsel.data.sync.SyncPreferences
import fyi.morsel.data.sync.SyncScheduler
import fyi.morsel.data.sync.SyncWorkBackend
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSettingsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class RecordingBackend : SyncWorkBackend {
        var lastPeriodicHours: Long? = null
        var lastPhotoHours: Long? = null
        override fun schedulePeriodicSync(intervalHours: Long) {
            lastPeriodicHours = intervalHours
        }
        override fun cancelPeriodicSync() {
            lastPeriodicHours = null
        }
        override fun schedulePeriodicPhotoSync(intervalHours: Long) {
            lastPhotoHours = intervalHours
        }
        override fun cancelPeriodicPhotoSync() {
            lastPhotoHours = null
        }
        override fun cancelAllSyncWork() {
            lastPeriodicHours = null
            lastPhotoHours = null
        }
    }

    @Test
    fun viewModel_filtersActivePeersAndUpdatesCadenceAndWifiOnly() = runTest {
        val prefsStore = InMemorySyncPreferencesStore(SyncPreferences(enabled = true, wifiOnlyPhotos = true))
        val peerDao = FakeSyncPeerDao()
        val localDao = FakeSyncLocalStateDao().apply {
            row = SyncLocalStateEntity(lastSyncedAt = 1_750_000_000_000L)
        }
        val blobDao = FakeSyncBlobQueueDao()
        val backend = RecordingBackend()
        val scheduler = SyncScheduler(
            preferencesStore = prefsStore,
            workBackend = backend,
            runSyncCycle = { throw AssertionError("not called") },
            scope = this,
            ioDispatcher = testDispatcher
        )

        peerDao.upsertPeer(
            SyncPeerEntity(
                deviceId = "22222222-2222-4222-8222-222222222222",
                deviceHash = "0".repeat(32),
                displayName = "Pixel Tablet",
                platform = "ANDROID",
                status = SyncPeerStatuses.ACTIVE,
                maxManifestSeq = 2L,
                mergedManifestSeq = 2L,
                lastSeenAt = 1_750_000_000_000L
            )
        )
        peerDao.upsertPeer(
            SyncPeerEntity(
                deviceId = "33333333-3333-4333-8333-333333333333",
                deviceHash = "1".repeat(32),
                displayName = "Old Phone",
                platform = "ANDROID",
                status = SyncPeerStatuses.LEFT,
                maxManifestSeq = 1L,
                mergedManifestSeq = 1L,
                lastSeenAt = 1_749_000_000_000L
            )
        )

        val vm = SyncSettingsViewModel(
            preferencesStore = prefsStore,
            syncEngine = null,
            syncScheduler = scheduler,
            syncKeyManager = null,
            syncPeerDao = peerDao,
            syncLocalStateDao = localDao,
            syncBlobQueueDao = blobDao,
            deviceDisplayName = "Pixel 10"
        )

        val collector = backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        val initial = vm.uiState.value
        assertTrue(initial.enabled)
        assertEquals(listOf("Pixel 10", "Pixel Tablet"), initial.pairedDevices.map { it.displayName })

        vm.onCadenceSelected(SyncCadence.HOURLY)
        advanceUntilIdle()
        assertEquals(SyncCadence.HOURLY, vm.uiState.value.cadence)
        assertEquals(1L, backend.lastPeriodicHours)
        assertEquals(1L, backend.lastPhotoHours)

        vm.onWifiOnlyPhotosChanged(false)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.wifiOnlyPhotos)
        assertEquals(null, backend.lastPhotoHours)

        collector.cancel()
    }
}
