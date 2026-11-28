package fyi.morsel.data.sync

import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBlobQueueEntity
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncBucketStateEntity
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncLocalStateEntity
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncPeerEntity
import fyi.morsel.data.db.SyncRecordDao
import java.io.IOException
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class SyncJoinMode {
    MERGE,
    REPLACE,
    CANCEL
}

enum class SyncSkipReason {
    STORAGE_NOT_READY,
    DEVICE_LOCKED,
    SYNC_DISABLED,
    KEY_MISSING_OR_UNAVAILABLE
}

enum class SyncPauseReason {
    VAULT_REKEYED,
    DEVICE_REMOVED
}

sealed interface SyncCycleOutcome {
    data class Skipped(val reason: SyncSkipReason) : SyncCycleOutcome
    data class Paused(val reason: SyncPauseReason, val message: String) : SyncCycleOutcome
    data class Completed(
        val pullResult: SyncPullResult,
        val publishResult: SyncPublishResult?,
        val pointerRepaired: Boolean = false,
        val readOnlyMode: Boolean = false,
        val checkDeviceClockWarning: Boolean = false,
        val peerClockAheadWarning: Boolean = false,
        val syncedAtEpochMs: Long
    ) : SyncCycleOutcome

    data class Failed(val errorKind: SyncStorageErrorKind?, val message: String) : SyncCycleOutcome
}

sealed interface CreateVaultResult {
    data class Created(
        val vaultId: String,
        val deviceId: String,
        val seedResult: SyncSeedResult,
        val publishResult: SyncPublishResult
    ) : CreateVaultResult

    data class ProbeFailed(val failure: SyncProbeResult.Failure) : CreateVaultResult
    data class VaultAlreadyExists(val existingPointer: SyncVaultPointer?) : CreateVaultResult
    data class ConcurrentCreationLost(val winningPointer: SyncVaultPointer?) : CreateVaultResult
    data class Failed(val message: String) : CreateVaultResult
}

sealed interface JoinVaultResult {
    data class Joined(
        val vaultId: String,
        val deviceId: String,
        val mode: SyncJoinMode,
        val pullResult: SyncPullResult,
        val publishResult: SyncPublishResult?,
        val readOnlyMode: Boolean
    ) : JoinVaultResult

    data object Cancelled : JoinVaultResult
    data class ProbeFailed(val failure: SyncProbeResult.Failure) : JoinVaultResult
    data object VaultNotFound : JoinVaultResult
    data object InvalidVaultKey : JoinVaultResult
    data class Failed(val message: String) : JoinVaultResult
}

sealed interface RekeyVaultResult {
    data class Rekeyed(val oldVaultId: String, val newVaultId: String, val newDeviceId: String) : RekeyVaultResult
    data class PendingPhotosRemaining(val pendingCount: Int) : RekeyVaultResult
    data class Failed(val message: String) : RekeyVaultResult
}

sealed interface UpdateCredentialsResult {
    data object Updated : UpdateCredentialsResult
    data class ProbeFailed(val failure: SyncProbeResult.Failure) : UpdateCredentialsResult
    data object VaultMismatch : UpdateCredentialsResult
    data class Failed(val message: String) : UpdateCredentialsResult
}

sealed interface SyncEngineStatus {
    data object Idle : SyncEngineStatus
    data object Syncing : SyncEngineStatus
    data class Synced(
        val syncedAtEpochMs: Long,
        val readOnlyMode: Boolean = false,
        val checkDeviceClockWarning: Boolean = false,
        val peerClockAheadWarning: Boolean = false
    ) : SyncEngineStatus

    data class Paused(val reason: SyncPauseReason, val message: String) : SyncEngineStatus
    data class Error(val message: String) : SyncEngineStatus
}

/**
 * Headless sync orchestrator owning the process-wide [Mutex], preconditions, pointer verification & repair,
 * vault creation (including concurrent-creation resolution), Merge/Replace/Cancel join flows,
 * `minWriterSchemaVersion` gating, device removal, turn-off, remote delete, and vault re-keying
 * (specs/device-sync.md Sections 2.3, 4.2, 7.4, and 7.5).
 */
@Suppress("LongParameterList")
class SyncEngine(
    private val keyManager: SyncKeyManager,
    private val preferencesStore: SyncPreferencesStore,
    private val seeder: SyncSeeder,
    private val puller: SyncPuller,
    private val publisher: SyncPublisher,
    private val projector: SyncProjector,
    private val syncRecordDao: SyncRecordDao,
    private val syncBucketStateDao: SyncBucketStateDao,
    private val syncOwnSegmentDao: SyncOwnSegmentDao,
    private val syncLocalStateDao: SyncLocalStateDao,
    private val syncPeerDao: SyncPeerDao,
    private val syncBlobQueueDao: SyncBlobQueueDao,
    private val entryDao: EntryDao,
    private val savedPlaceDao: SavedPlaceDao,
    private val plannedEntryDao: PlannedEntryDao,
    private val goalDao: GoalDao,
    private val mealBalanceDao: MealBalanceDao,
    private val transactionRunner: TransactionRunner,
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val deviceDisplayNameProvider: () -> String,
    private val isStorageReady: () -> Boolean = { true },
    private val isDeviceLocked: () -> Boolean = { false },
    private val photoBlobIdResolver: suspend (fileName: String, keys: SyncVaultKeys) -> String? = { _, _ -> null },
    private val onPhotoFilesRemoved: (Set<String>) -> Unit = {},
    private val onDataProjected: () -> Unit = {},
    private val clock: Clock = Clock.systemUTC(),
    private val uuidGenerator: () -> String = { UUID.randomUUID().toString() },
    private val vaultKeyGenerator: () -> ByteArray = { generateRandomVaultKey() },
    private val maxSupportedSchemaVersion: Int = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
    private val postPullHook: suspend (SyncStorage, SyncVaultKeys, SyncPullResult) -> Unit = { _, _, _ -> },
    private val postPublishHook: suspend (SyncStorage, SyncVaultKeys, SyncPullResult, SyncPublishResult?) -> Unit =
        { _, _, _, _ -> },
    private val singlePhotoDownloader: (suspend (SyncStorage, SyncVaultKeys, String) -> SinglePhotoDownloadResult)? =
        null,
    private val rekeyPhotoUploader: suspend (SyncStorage, SyncVaultKeys, List<ItemPhotoEntity>) -> Unit =
        { _, _, _ -> },
    private val forcePhotoDownloadRunner: (suspend (SyncStorage, SyncVaultKeys) -> SyncBlobBatchResult)? = null,
    private val onSyncDisabled: () -> Unit = {}
) {
    private val cycleMutex = Mutex()
    private val _status = MutableStateFlow<SyncEngineStatus>(SyncEngineStatus.Idle)
    val status: StateFlow<SyncEngineStatus> = _status.asStateFlow()

    /**
     * Runs one serialized sync cycle (Section 7.5).
     *
     * Never throws for expected network/lock/precondition conditions; callers inspect [SyncCycleOutcome].
     */
    suspend fun runSyncCycle(): SyncCycleOutcome = cycleMutex.withLock {
        // Step 1: Preconditions.
        if (!isStorageReady()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY)
        if (isDeviceLocked()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
        if (!preferencesStore.getPreferences().enabled) {
            return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.SYNC_DISABLED)
        }

        val bundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)
        } ?: return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)

        _status.value = SyncEngineStatus.Syncing
        try {
            bundle.use { activeBundle ->
                val storage = storageFactory(activeBundle.webDav)
                activeBundle.deriveVaultKeys().use { keys ->
                    executeCycleLocked(
                        storage = storage,
                        keys = keys,
                        deviceId = activeBundle.deviceId,
                        displayName = deviceDisplayNameProvider()
                    )
                }
            }
        } catch (e: SyncStorageException) {
            val outcome = SyncCycleOutcome.Failed(e.kind, e.message ?: "Sync storage error")
            _status.value = SyncEngineStatus.Error(outcome.message)
            outcome
        } catch (e: IOException) {
            val outcome = SyncCycleOutcome.Failed(SyncStorageErrorKind.TRANSIENT, e.message ?: "Sync I/O error")
            _status.value = SyncEngineStatus.Error(outcome.message)
            outcome
        }
    }

    /**
     * Runs only the decoupled photo blob transfer queue under the process-wide [cycleMutex] (used by the
     * unmetered periodic photo WorkManager task when Wi-Fi-only is enabled, Section 7.6).
     */
    suspend fun runPhotoSyncOnly(): SyncCycleOutcome = cycleMutex.withLock {
        if (!isStorageReady()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY)
        if (isDeviceLocked()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
        if (!preferencesStore.getPreferences().enabled) {
            return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.SYNC_DISABLED)
        }
        val bundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)
        } ?: return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)

        try {
            bundle.use { activeBundle ->
                val storage = storageFactory(activeBundle.webDav)
                activeBundle.deriveVaultKeys().use { keys ->
                    postPullHook(storage, keys, SyncPullResult())
                    SyncCycleOutcome.Completed(
                        pullResult = SyncPullResult(),
                        publishResult = null,
                        syncedAtEpochMs = clock.millis()
                    )
                }
            }
        } catch (e: SyncStorageException) {
            SyncCycleOutcome.Failed(e.kind, e.message ?: "Photo sync storage error")
        } catch (e: IOException) {
            SyncCycleOutcome.Failed(SyncStorageErrorKind.TRANSIENT, e.message ?: "Photo sync I/O error")
        }
    }

    /**
     * Immediately downloads one pending photo identified by [photoUuid], overriding Wi-Fi-only for that
     * single photo (specs/device-sync.md Section 7.5 step 5 "Download photo" action).
     */
    suspend fun downloadPhotoNow(photoUuid: String): SinglePhotoDownloadResult {
        val downloader = singlePhotoDownloader
            ?: return SinglePhotoDownloadResult.TransientError("Photo transfer unavailable")
        if (!isStorageReady() || isDeviceLocked() || !preferencesStore.getPreferences().enabled) {
            return SinglePhotoDownloadResult.TransientError("Sync is unavailable")
        }
        val bundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return SinglePhotoDownloadResult.TransientError("Sync key unavailable")
        } ?: return SinglePhotoDownloadResult.TransientError("Sync is not configured")

        return bundle.use { activeBundle ->
            val storage = storageFactory(activeBundle.webDav)
            activeBundle.deriveVaultKeys().use { keys ->
                downloader(storage, keys, photoUuid)
            }
        }
    }

    /**
     * Creates a brand-new vault on an empty WebDAV folder (Section 7.4 step 1 & Section 4.2).
     *
     * Handles concurrent vault creation by re-reading `morsel-vault.json` after writing; if another device won,
     * cleans up the provisional remote folder and local sync tables and returns [CreateVaultResult.ConcurrentCreationLost].
     */
    suspend fun createVault(
        credentials: SyncWebDavCredentials,
        displayName: String = deviceDisplayNameProvider()
    ): CreateVaultResult = cycleMutex.withLock {
        val storage = storageFactory(credentials)
        when (val probe = storage.probe()) {
            is SyncProbeResult.Failure -> return@withLock CreateVaultResult.ProbeFailed(probe)
            is SyncProbeResult.Success -> Unit
        }

        val existingPointerBytes = try {
            storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        } catch (e: IOException) {
            return@withLock CreateVaultResult.Failed(e.message ?: "Could not check existing vault pointer")
        }
        if (existingPointerBytes != null) {
            val parsed = parsePointerOrNull(existingPointerBytes)
            return@withLock CreateVaultResult.VaultAlreadyExists(parsed)
        }

        val vaultId = uuidGenerator()
        val deviceId = uuidGenerator()
        val vaultKey = vaultKeyGenerator()
        try {
            SyncVaultKeys.derive(vaultId = vaultId, vaultKey = vaultKey).use { keys ->
                val seedResult = transactionRunner.runInTransaction {
                    clearSyncTablesLocked()
                    seeder.seedFromLocalDatabase(
                        selfDeviceId = deviceId,
                        adoptRemoteSavedPlaceKeys = false,
                        photoBlobIdResolver = { fileName -> photoBlobIdResolver(fileName, keys) }
                    )
                }

                val publishResult = try {
                    publisher.publish(
                        storage = storage,
                        keys = keys,
                        deviceId = deviceId,
                        displayName = displayName
                    )
                } catch (e: IOException) {
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    return@withLock CreateVaultResult.Failed(e.message ?: "Failed to publish initial vault")
                }

                val pointer = SyncVaultPointer(vaultId = vaultId, mac = keys.computeVaultPointerMac())
                try {
                    storage.put(
                        relativePath = SyncStoragePaths.VAULT_POINTER_PATH,
                        content = pointer.toCanonicalBytes(),
                        ifNoneMatch = true
                    )
                } catch (e: IOException) {
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    return@withLock CreateVaultResult.Failed(e.message ?: "Failed to write vault pointer")
                }

                // Mandatory re-read per Section 4.2 to resolve concurrent creation even if server ignored If-None-Match.
                val confirmedBytes = try {
                    storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                } catch (e: IOException) {
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    return@withLock CreateVaultResult.Failed(e.message ?: "Failed to confirm vault pointer")
                }
                val confirmed = confirmedBytes?.let(::parsePointerOrNull)
                if (confirmed == null || confirmed.vaultId != vaultId || !keys.verifyVaultPointerMac(confirmed.mac)) {
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    return@withLock CreateVaultResult.ConcurrentCreationLost(confirmed)
                }

                SyncSecretBundle(
                    vaultId = vaultId,
                    vaultKey = vaultKey,
                    deviceId = deviceId,
                    webDav = credentials
                ).use { bundle ->
                    keyManager.write(bundle)
                }
                preferencesStore.setEnabled(true)
                val now = clock.millis()
                updateLastSyncedAt(now)
                _status.value = SyncEngineStatus.Synced(syncedAtEpochMs = now)

                CreateVaultResult.Created(
                    vaultId = vaultId,
                    deviceId = deviceId,
                    seedResult = seedResult,
                    publishResult = publishResult
                )
            }
        } finally {
            vaultKey.fill(0)
        }
    }

    /**
     * Joins an existing vault using [SyncJoinMode.MERGE], [SyncJoinMode.REPLACE], or [SyncJoinMode.CANCEL]
     * (Section 7.4 steps 2–3).
     *
     * When [keepExistingSyncRecords] is `true` (re-pairing after a re-key, Section 2.3), local `sync_records`
     * and HLC versions are preserved instead of re-seeding from Room so offline edits merge cleanly.
     */
    suspend fun joinVault(
        credentials: SyncWebDavCredentials,
        vaultKey: ByteArray,
        mode: SyncJoinMode,
        displayName: String = deviceDisplayNameProvider(),
        keepExistingSyncRecords: Boolean = false
    ): JoinVaultResult {
        if (mode == SyncJoinMode.CANCEL) {
            return JoinVaultResult.Cancelled
        }
        return cycleMutex.withLock {
            val storage = storageFactory(credentials)
            when (val probe = storage.probe()) {
                is SyncProbeResult.Failure -> return@withLock JoinVaultResult.ProbeFailed(probe)
                is SyncProbeResult.Success -> Unit
            }

            val pointerBytes = try {
                storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
            } catch (e: IOException) {
                return@withLock JoinVaultResult.Failed(e.message ?: "Failed to read vault pointer")
            } ?: return@withLock JoinVaultResult.VaultNotFound

            val pointer = parsePointerOrNull(pointerBytes) ?: return@withLock JoinVaultResult.InvalidVaultKey
            if (!SyncKeyHierarchy.verifyVaultPointerMac(pointer.vaultId, vaultKey, pointer.mac)) {
                return@withLock JoinVaultResult.InvalidVaultKey
            }

            val vaultId = pointer.vaultId
            val deviceId = uuidGenerator()
            val keyCopy = vaultKey.copyOf()
            try {
                SyncVaultKeys.derive(vaultId = vaultId, vaultKey = keyCopy).use { keys ->
                    when (mode) {
                        SyncJoinMode.REPLACE -> executeReplaceJoinLocked(
                            storage = storage,
                            keys = keys,
                            vaultId = vaultId,
                            vaultKey = keyCopy,
                            deviceId = deviceId,
                            credentials = credentials,
                            displayName = displayName
                        )

                        SyncJoinMode.MERGE -> executeMergeJoinLocked(
                            storage = storage,
                            keys = keys,
                            vaultId = vaultId,
                            vaultKey = keyCopy,
                            deviceId = deviceId,
                            credentials = credentials,
                            displayName = displayName,
                            keepExistingSyncRecords = keepExistingSyncRecords
                        )

                        SyncJoinMode.CANCEL -> JoinVaultResult.Cancelled
                    }
                }
            } catch (e: IOException) {
                JoinVaultResult.Failed(e.message ?: "Join failed")
            } finally {
                keyCopy.fill(0)
            }
        }
    }

    /**
     * Marks [peerDeviceId] as removed and publishes a manifest listing it in `removedDevices` (Section 2.3 step 2).
     */
    suspend fun removeDevice(
        peerDeviceId: String,
        displayName: String = deviceDisplayNameProvider()
    ): SyncCycleOutcome = cycleMutex.withLock {
        SyncCrypto.requireCanonicalUuid(peerDeviceId, "peerDeviceId")
        val bundle = keyManager.read()
            ?: return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)

        bundle.use { activeBundle ->
            require(peerDeviceId != activeBundle.deviceId) { "Cannot remove self device" }
            val storage = storageFactory(activeBundle.webDav)
            activeBundle.deriveVaultKeys().use { keys ->
                val existing = syncPeerDao.getPeer(peerDeviceId)
                syncPeerDao.upsertPeer(
                    existing?.copy(status = SyncPeerStatuses.REMOVED) ?: SyncPeerEntity(
                        deviceId = peerDeviceId,
                        deviceHash = keys.computeDeviceHash(peerDeviceId),
                        displayName = "Removed device",
                        platform = SyncDeviceManifest.PLATFORM_ANDROID,
                        status = SyncPeerStatuses.REMOVED,
                        maxManifestSeq = 0L,
                        mergedManifestSeq = 0L,
                        lastSeenAt = clock.millis()
                    )
                )
                executeCycleLocked(
                    storage = storage,
                    keys = keys,
                    deviceId = activeBundle.deviceId,
                    displayName = displayName,
                    forceManifestPublish = true
                )
            }
        }
    }

    /**
     * Turns off sync on this device: best-effort publishes a `LEFT` manifest, destroys `morsel_sync.key`,
     * clears sync tables, and sets `enabled = false` while keeping all local meals and photos intact (Section 8.2).
     */
    suspend fun turnOffSync(displayName: String = deviceDisplayNameProvider()) = cycleMutex.withLock {
        val bundle = runCatching { keyManager.read() }.getOrNull()
        if (bundle != null) {
            bundle.use { activeBundle ->
                try {
                    val storage = storageFactory(activeBundle.webDav)
                    activeBundle.deriveVaultKeys().use { keys ->
                        publisher.publish(
                            storage = storage,
                            keys = keys,
                            deviceId = activeBundle.deviceId,
                            displayName = displayName,
                            status = SyncDeviceStatus.LEFT,
                            removedDevices = getLocalRemovedDevices(),
                            forceManifestPublish = true
                        )
                    }
                } catch (_: IOException) {
                    // Best-effort LEFT publish per Section 8.2; proceed with local turn-off even when offline.
                }
            }
        }
        keyManager.destroy()
        transactionRunner.runInTransaction { clearSyncTablesLocked() }
        preferencesStore.setEnabled(false)
        onSyncDisabled()
        _status.value = SyncEngineStatus.Idle
    }

    /**
     * Deletes remote `vaults/<vaultId>/` and `morsel-vault.json`, then turns sync off locally while keeping
     * local user data intact (Section 8.2).
     */
    suspend fun deleteRemoteSyncData() = cycleMutex.withLock {
        val bundle = runCatching { keyManager.read() }.getOrNull()
        if (bundle != null) {
            bundle.use { activeBundle ->
                val storage = storageFactory(activeBundle.webDav)
                storage.delete(SyncStoragePaths.vaultRoot(activeBundle.vaultId))
                storage.delete(SyncStoragePaths.VAULT_POINTER_PATH)
            }
        }
        keyManager.destroy()
        transactionRunner.runInTransaction { clearSyncTablesLocked() }
        preferencesStore.setEnabled(false)
        onSyncDisabled()
        _status.value = SyncEngineStatus.Idle
    }

    /**
     * Tests and updates WebDAV URL, username, or password/token inside `morsel_sync.key` without re-pairing
     * (Section 8.2). Fails closed if probe fails or if the target folder already holds a different vault.
     */
    suspend fun updateWebDavCredentials(newCredentials: SyncWebDavCredentials): UpdateCredentialsResult =
        cycleMutex.withLock {
            val existingBundle = try {
                keyManager.read()
            } catch (_: UnrecoverableKeyException) {
                return@withLock UpdateCredentialsResult.Failed("Sync key unavailable")
            } ?: return@withLock UpdateCredentialsResult.Failed("Sync is not configured")

            existingBundle.use { current ->
                val storage = storageFactory(newCredentials)
                when (val probe = storage.probe()) {
                    is SyncProbeResult.Failure -> return@withLock UpdateCredentialsResult.ProbeFailed(probe)
                    is SyncProbeResult.Success -> Unit
                }
                val pointerBytes = try {
                    storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                } catch (e: IOException) {
                    return@withLock UpdateCredentialsResult.Failed(e.message ?: "Could not verify vault pointer")
                }
                if (pointerBytes != null) {
                    val pointer = parsePointerOrNull(pointerBytes)
                    val matches = current.deriveVaultKeys().use { keys ->
                        pointer != null && pointer.vaultId == keys.vaultId && keys.verifyVaultPointerMac(pointer.mac)
                    }
                    if (!matches) {
                        return@withLock UpdateCredentialsResult.VaultMismatch
                    }
                }
                val keyCopy = current.vaultKeyCopy()
                try {
                    SyncSecretBundle(
                        vaultId = current.vaultId,
                        vaultKey = keyCopy,
                        deviceId = current.deviceId,
                        webDav = newCredentials
                    ).use { updated ->
                        keyManager.write(updated)
                    }
                } finally {
                    keyCopy.fill(0)
                }
                UpdateCredentialsResult.Updated
            }
        }

    /**
     * One-time download of all pending photo blobs overriding Wi-Fi-only (used before re-keying, Section 2.3 step 3).
     */
    suspend fun downloadAllPendingPhotosIgnoringWifi(): Boolean = cycleMutex.withLock {
        val runner = forcePhotoDownloadRunner ?: return@withLock false
        val bundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return@withLock false
        } ?: return@withLock false

        try {
            bundle.use { active ->
                val storage = storageFactory(active.webDav)
                active.deriveVaultKeys().use { keys ->
                    runner(storage, keys)
                    entryDao.getAllPhotos().none { it.fileName == null }
                }
            }
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Rotates `vaultKey` onto a fresh `vaultId`, uploads full state + photo blobs into `vaults/<newVaultId>/`,
     * atomically switches `morsel-vault.json`, updates `morsel_sync.key`, clears `recoveryPhraseBackedUp`, and
     * best-effort deletes `vaults/<oldVaultId>/` (Section 2.3 step 3).
     */
    suspend fun rekeyVault(
        displayName: String = deviceDisplayNameProvider(),
        uploadLocalPhotos: suspend (SyncStorage, SyncVaultKeys, List<ItemPhotoEntity>) -> Unit = rekeyPhotoUploader
    ): RekeyVaultResult = cycleMutex.withLock {
        val pendingCount = entryDao.getAllPhotos().count { it.fileName == null }
        if (pendingCount > 0) {
            return@withLock RekeyVaultResult.PendingPhotosRemaining(pendingCount)
        }

        val oldBundle = keyManager.read() ?: return@withLock RekeyVaultResult.Failed("Sync is not configured")
        val newVaultId = uuidGenerator()
        val newDeviceId = uuidGenerator()
        val newVaultKey = vaultKeyGenerator()

        try {
            oldBundle.use { activeOld ->
                val storage = storageFactory(activeOld.webDav)
                SyncVaultKeys.derive(vaultId = newVaultId, vaultKey = newVaultKey).use { newKeys ->
                    val localPhotos = entryDao.getAllPhotos().filter { it.fileName != null }
                    val updatedPhotos = ArrayList<ItemPhotoEntity>(localPhotos.size)

                    // Re-seed into the new vault key's blob IDs and mark every non-empty bucket dirty.
                    transactionRunner.runInTransaction {
                        // Keep all existing sync_records (preserving HLCs), but update ITEM_PHOTO blobIds for the new key.
                        val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
                        val writer = SyncRecordWriter(
                            syncRecordDao = syncRecordDao,
                            syncBucketStateDao = syncBucketStateDao,
                            hlcClock = hlcClock,
                            isSyncEnabled = { true },
                            selfDeviceIdProvider = { newDeviceId }
                        )
                        for (photo in localPhotos) {
                            val fileName = photo.fileName ?: continue
                            val newBlobId = photoBlobIdResolver(fileName, newKeys)
                            if (newBlobId != null) {
                                val updatedPhoto = photo.copy(blobId = newBlobId)
                                entryDao.updatePhoto(updatedPhoto)
                                updatedPhotos += updatedPhoto
                                val parentItem = entryDao.getItemById(photo.itemId)
                                if (parentItem != null) {
                                    writer.captureItemPhoto(updatedPhoto, itemUuid = parentItem.uuid)
                                }
                            }
                        }

                        syncPeerDao.clearAllPeers()
                        syncPeerDao.clearAllPeerBuckets()
                        syncOwnSegmentDao.clearAll()
                        syncBlobQueueDao.clearAll()
                        syncBucketStateDao.clearAll()
                        val localState = syncLocalStateDao.getState() ?: SyncLocalStateEntity()
                        syncLocalStateDao.upsertState(localState.copy(nextManifestSeq = 1L))

                        val nonEmptyBuckets = syncRecordDao.getAllRecords().map { it.bucket }.toSet()
                        for (bucket in nonEmptyBuckets) {
                            syncBucketStateDao.upsertBucket(SyncBucketStateEntity(bucket = bucket, dirty = true))
                        }
                    }

                    // Upload all re-encrypted photo blobs and full segments + manifest into vaults/<newVaultId>/.
                    uploadLocalPhotos(storage, newKeys, updatedPhotos)
                    publisher.publish(
                        storage = storage,
                        keys = newKeys,
                        deviceId = newDeviceId,
                        displayName = displayName,
                        forceManifestPublish = true
                    )

                    // Single atomic switch-over: overwrite morsel-vault.json to point at newVaultId.
                    val newPointer = SyncVaultPointer(vaultId = newVaultId, mac = newKeys.computeVaultPointerMac())
                    storage.put(
                        relativePath = SyncStoragePaths.VAULT_POINTER_PATH,
                        content = newPointer.toCanonicalBytes(),
                        ifNoneMatch = false
                    )

                    // Persist new secret bundle and clear recoveryPhraseBackedUp flag.
                    SyncSecretBundle(
                        vaultId = newVaultId,
                        vaultKey = newVaultKey,
                        deviceId = newDeviceId,
                        webDav = activeOld.webDav
                    ).use { newBundle ->
                        keyManager.write(newBundle)
                    }
                    preferencesStore.setRecoveryPhraseBackedUp(false)
                    val now = clock.millis()
                    updateLastSyncedAt(now)
                    _status.value = SyncEngineStatus.Synced(syncedAtEpochMs = now)

                    // Best-effort cleanup of old vault folder.
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(activeOld.vaultId))

                    RekeyVaultResult.Rekeyed(
                        oldVaultId = activeOld.vaultId,
                        newVaultId = newVaultId,
                        newDeviceId = newDeviceId
                    )
                }
            }
        } catch (e: IOException) {
            RekeyVaultResult.Failed(e.message ?: "Re-key failed")
        } finally {
            newVaultKey.fill(0)
        }
    }

    private suspend fun executeCycleLocked(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        deviceId: String,
        displayName: String,
        forceManifestPublish: Boolean = false
    ): SyncCycleOutcome {
        // Step 2: Pointer check & repair.
        val pointerBytes = storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        var pointerRepaired = false
        if (pointerBytes != null) {
            val pointer = parsePointerOrNull(pointerBytes)
            if (pointer == null || pointer.vaultId != keys.vaultId || !keys.verifyVaultPointerMac(pointer.mac)) {
                val msg = "Sync vault was re-keyed · Pair again"
                _status.value = SyncEngineStatus.Paused(SyncPauseReason.VAULT_REKEYED, msg)
                return SyncCycleOutcome.Paused(SyncPauseReason.VAULT_REKEYED, msg)
            }
        } else {
            val vaultRoot = SyncStoragePaths.vaultRoot(keys.vaultId)
            val vaultExists = storage.head(vaultRoot) != null || storage.list(vaultRoot).isNotEmpty()
            if (vaultExists) {
                val repaired = SyncVaultPointer(vaultId = keys.vaultId, mac = keys.computeVaultPointerMac())
                storage.put(SyncStoragePaths.VAULT_POINTER_PATH, repaired.toCanonicalBytes(), ifNoneMatch = false)
                pointerRepaired = true
            } else {
                val msg = "Sync vault was re-keyed · Pair again"
                _status.value = SyncEngineStatus.Paused(SyncPauseReason.VAULT_REKEYED, msg)
                return SyncCycleOutcome.Paused(SyncPauseReason.VAULT_REKEYED, msg)
            }
        }

        val checkDeviceClock = HlcClockWarnings.evaluate(
            localNowMs = clock.millis(),
            serverNowMs = storage.lastServerDateEpochMs,
            maxObservedRemoteWallMs = null
        ).checkDeviceClock

        // Steps 3–4: Discover peers, pull & merge changed buckets.
        val pullResult = puller.pull(
            storage = storage,
            keys = keys,
            selfDeviceId = deviceId,
            maxSupportedSchemaVersion = maxSupportedSchemaVersion
        )

        if (pullResult.removedByPeer) {
            val msg = "This device was removed from sync · Pair again"
            _status.value = SyncEngineStatus.Paused(SyncPauseReason.DEVICE_REMOVED, msg)
            return SyncCycleOutcome.Paused(SyncPauseReason.DEVICE_REMOVED, msg)
        }

        // Step 5 hook (Photos in Phase 3.5).
        postPullHook(storage, keys, pullResult)

        // Step 6: Publish (skipped when minWriterSchemaVersion forces read-only mode).
        val publishResult = if (pullResult.readOnlyRequired) {
            null
        } else {
            publisher.publish(
                storage = storage,
                keys = keys,
                deviceId = deviceId,
                displayName = displayName,
                removedDevices = getLocalRemovedDevices(),
                forceManifestPublish = forceManifestPublish || pullResult.coveredManifestsChanged
            )
        }

        // Step 7 hook (Garbage collection in Phase 3.6).
        postPublishHook(storage, keys, pullResult, publishResult)

        val now = clock.millis()
        updateLastSyncedAt(now)
        _status.value = SyncEngineStatus.Synced(
            syncedAtEpochMs = now,
            readOnlyMode = pullResult.readOnlyRequired,
            checkDeviceClockWarning = checkDeviceClock,
            peerClockAheadWarning = pullResult.remoteClockAheadWarning
        )
        return SyncCycleOutcome.Completed(
            pullResult = pullResult,
            publishResult = publishResult,
            pointerRepaired = pointerRepaired,
            readOnlyMode = pullResult.readOnlyRequired,
            checkDeviceClockWarning = checkDeviceClock,
            peerClockAheadWarning = pullResult.remoteClockAheadWarning,
            syncedAtEpochMs = now
        )
    }

    private suspend fun executeReplaceJoinLocked(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        vaultId: String,
        vaultKey: ByteArray,
        deviceId: String,
        credentials: SyncWebDavCredentials,
        displayName: String
    ): JoinVaultResult {
        val oldPhotoFiles = transactionRunner.runInTransaction {
            val files = entryDao.getAllPhotoFileNames().toSet()
            mealBalanceDao.deleteAllItemOverrides()
            plannedEntryDao.deleteAllPlannedEntries()
            entryDao.deleteAllEntries()
            savedPlaceDao.deleteAllSavedPlaces()
            goalDao.deleteAllGoals()
            mealBalanceDao.deleteAllPhraseOverrides()
            clearSyncTablesLocked()
            files
        }
        if (oldPhotoFiles.isNotEmpty()) {
            onPhotoFilesRemoved(oldPhotoFiles)
        }

        val pullResult = puller.pull(
            storage = storage,
            keys = keys,
            selfDeviceId = deviceId,
            maxSupportedSchemaVersion = maxSupportedSchemaVersion
        )
        val publishResult = if (pullResult.readOnlyRequired) {
            null
        } else {
            publisher.publish(
                storage = storage,
                keys = keys,
                deviceId = deviceId,
                displayName = displayName,
                forceManifestPublish = true
            )
        }

        SyncSecretBundle(
            vaultId = vaultId,
            vaultKey = vaultKey,
            deviceId = deviceId,
            webDav = credentials
        ).use { bundle ->
            keyManager.write(bundle)
        }
        preferencesStore.setEnabled(true)
        val now = clock.millis()
        updateLastSyncedAt(now)
        _status.value = SyncEngineStatus.Synced(syncedAtEpochMs = now, readOnlyMode = pullResult.readOnlyRequired)
        return JoinVaultResult.Joined(
            vaultId = vaultId,
            deviceId = deviceId,
            mode = SyncJoinMode.REPLACE,
            pullResult = pullResult,
            publishResult = publishResult,
            readOnlyMode = pullResult.readOnlyRequired
        )
    }

    private suspend fun executeMergeJoinLocked(
        storage: SyncStorage,
        keys: SyncVaultKeys,
        vaultId: String,
        vaultKey: ByteArray,
        deviceId: String,
        credentials: SyncWebDavCredentials,
        displayName: String,
        keepExistingSyncRecords: Boolean
    ): JoinVaultResult {
        transactionRunner.runInTransaction {
            syncPeerDao.clearAllPeers()
            syncPeerDao.clearAllPeerBuckets()
            syncOwnSegmentDao.clearAll()
            syncBlobQueueDao.clearAll()
            syncBucketStateDao.clearAll()
            if (keepExistingSyncRecords) {
                val state = syncLocalStateDao.getState() ?: SyncLocalStateEntity()
                syncLocalStateDao.upsertState(state.copy(nextManifestSeq = 1L))
            } else {
                syncRecordDao.clearAll()
                syncLocalStateDao.clear()
            }
        }

        // 1. Pull and merge all remote buckets into sync_records first (skipping projection until local rows are seeded).
        val pullResult = puller.pull(
            storage = storage,
            keys = keys,
            selfDeviceId = deviceId,
            maxSupportedSchemaVersion = maxSupportedSchemaVersion,
            skipProjection = true
        )

        // 2. Seed local rows (adopting remote saved_places by PlaceKey), then reproject full merged state atomically.
        val projectionResult = transactionRunner.runInTransaction {
            if (!keepExistingSyncRecords) {
                seeder.seedFromLocalDatabase(
                    selfDeviceId = deviceId,
                    adoptRemoteSavedPlaceKeys = true,
                    photoBlobIdResolver = { fileName -> photoBlobIdResolver(fileName, keys) }
                )
            } else {
                // Re-pairing after re-key: local sync_records already carry exact HLCs; mark every non-empty bucket
                // dirty so offline edits publish to the new vault, and enqueue any local-only photos for upload.
                val hlcClock = PersistentHlcClock(syncLocalStateDao, clock)
                val writer = SyncRecordWriter(
                    syncRecordDao = syncRecordDao,
                    syncBucketStateDao = syncBucketStateDao,
                    hlcClock = hlcClock,
                    isSyncEnabled = { true },
                    selfDeviceIdProvider = { deviceId }
                )
                for (photo in entryDao.getAllPhotos()) {
                    val fileName = photo.fileName ?: continue
                    val newBlobId = photoBlobIdResolver(fileName, keys) ?: continue
                    if (photo.blobId != newBlobId) {
                        val updated = photo.copy(blobId = newBlobId)
                        entryDao.updatePhoto(updated)
                        val parentItem = entryDao.getItemById(photo.itemId)
                        if (parentItem != null) {
                            writer.captureItemPhoto(updated, itemUuid = parentItem.uuid)
                        }
                    }
                    syncBlobQueueDao.insertIfAbsent(
                        SyncBlobQueueEntity(
                            blobId = newBlobId,
                            photoUuid = photo.uuid,
                            direction = SyncBlobDirections.UPLOAD,
                            state = SyncBlobStates.PENDING
                        )
                    )
                }
            }

            val proj = projector.reprojectAllFromScratch()
            for (pending in proj.pendingPhotoDownloads) {
                syncBlobQueueDao.insertIfAbsent(
                    SyncBlobQueueEntity(
                        blobId = pending.blobId,
                        photoUuid = pending.photoUuid,
                        direction = SyncBlobDirections.DOWNLOAD,
                        state = SyncBlobStates.PENDING
                    )
                )
            }
            // Ensure every non-empty bucket is marked dirty so this device publishes its merged state.
            val allBuckets = syncRecordDao.getAllRecords().map { it.bucket }.toSet()
            for (bucket in allBuckets) {
                val state = syncBucketStateDao.getBucket(bucket)
                if (state == null || state.publishedContentHash == null) {
                    syncBucketStateDao.upsertBucket(
                        state?.copy(dirty = true) ?: SyncBucketStateEntity(bucket = bucket, dirty = true)
                    )
                }
            }
            proj
        }

        if (projectionResult.removedPhotoFileNames.isNotEmpty()) {
            onPhotoFilesRemoved(projectionResult.removedPhotoFileNames)
        }
        onDataProjected()

        val publishResult = if (pullResult.readOnlyRequired) {
            null
        } else {
            publisher.publish(
                storage = storage,
                keys = keys,
                deviceId = deviceId,
                displayName = displayName,
                forceManifestPublish = true
            )
        }

        SyncSecretBundle(
            vaultId = vaultId,
            vaultKey = vaultKey,
            deviceId = deviceId,
            webDav = credentials
        ).use { bundle ->
            keyManager.write(bundle)
        }
        preferencesStore.setEnabled(true)
        val now = clock.millis()
        updateLastSyncedAt(now)
        _status.value = SyncEngineStatus.Synced(syncedAtEpochMs = now, readOnlyMode = pullResult.readOnlyRequired)

        return JoinVaultResult.Joined(
            vaultId = vaultId,
            deviceId = deviceId,
            mode = SyncJoinMode.MERGE,
            pullResult = pullResult,
            publishResult = publishResult,
            readOnlyMode = pullResult.readOnlyRequired
        )
    }

    private suspend fun getLocalRemovedDevices(): List<String> = syncPeerDao.getAllPeers()
        .filter { it.status == SyncPeerStatuses.REMOVED }
        .map { it.deviceId }

    private suspend fun updateLastSyncedAt(epochMs: Long) {
        transactionRunner.runInTransaction {
            val current = syncLocalStateDao.getState() ?: SyncLocalStateEntity()
            syncLocalStateDao.upsertState(current.copy(lastSyncedAt = epochMs))
        }
    }

    private suspend fun clearSyncTablesLocked() {
        syncRecordDao.clearAll()
        syncBucketStateDao.clearAll()
        syncOwnSegmentDao.clearAll()
        syncPeerDao.clearAllPeers()
        syncPeerDao.clearAllPeerBuckets()
        syncLocalStateDao.clear()
        syncBlobQueueDao.clearAll()
    }

    private suspend fun bestEffortDelete(storage: SyncStorage, path: String) {
        try {
            storage.delete(path)
        } catch (_: IOException) {
            // Best-effort remote cleanup; orphaned paths are harmless or cleaned up later.
        }
    }

    private fun parsePointerOrNull(bytes: ByteArray): SyncVaultPointer? = try {
        SyncVaultPointer.fromCanonicalBytes(bytes)
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        private val secureRandom = SecureRandom()

        fun generateRandomVaultKey(): ByteArray = ByteArray(SyncKeyHierarchy.VAULT_KEY_BYTES).also {
            secureRandom.nextBytes(it)
        }
    }
}
