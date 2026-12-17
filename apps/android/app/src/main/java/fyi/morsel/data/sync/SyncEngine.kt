package fyi.morsel.data.sync

import android.security.keystore.UserNotAuthenticatedException
import fyi.morsel.data.TransactionRunner
import fyi.morsel.data.crypto.UnrecoverableKeyException
import fyi.morsel.data.db.EntryDao
import fyi.morsel.data.db.GoalDao
import fyi.morsel.data.db.ItemPhotoEntity
import fyi.morsel.data.db.MealBalanceDao
import fyi.morsel.data.db.PlannedEntryDao
import fyi.morsel.data.db.SavedMealDao
import fyi.morsel.data.db.SavedPlaceDao
import fyi.morsel.data.db.SyncBlobQueueDao
import fyi.morsel.data.db.SyncBucketStateDao
import fyi.morsel.data.db.SyncLocalStateDao
import fyi.morsel.data.db.SyncOwnSegmentDao
import fyi.morsel.data.db.SyncPeerDao
import fyi.morsel.data.db.SyncRecordDao
import java.io.IOException
import java.security.SecureRandom
import java.time.Clock
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    seeder: SyncSeeder,
    private val puller: SyncPuller,
    private val publisher: SyncPublisher,
    projector: SyncProjector,
    syncRecordDao: SyncRecordDao,
    syncBucketStateDao: SyncBucketStateDao,
    syncOwnSegmentDao: SyncOwnSegmentDao,
    syncLocalStateDao: SyncLocalStateDao,
    syncPeerDao: SyncPeerDao,
    syncBlobQueueDao: SyncBlobQueueDao,
    private val entryDao: EntryDao,
    savedPlaceDao: SavedPlaceDao,
    plannedEntryDao: PlannedEntryDao,
    goalDao: GoalDao,
    mealBalanceDao: MealBalanceDao,
    transactionRunner: TransactionRunner,
    private val storageFactory: (SyncWebDavCredentials) -> SyncStorage,
    private val deviceDisplayNameProvider: () -> String,
    private val isStorageReady: () -> Boolean = { true },
    private val isDeviceLocked: () -> Boolean = { false },
    photoBlobIdResolver: suspend (fileName: String, keys: SyncVaultKeys) -> String? = { _, _ -> null },
    onPhotoFilesRemoved: (Set<String>) -> Unit = {},
    onDataProjected: () -> Unit = {},
    private val clock: Clock = Clock.systemUTC(),
    uuidGenerator: () -> String = { UUID.randomUUID().toString() },
    vaultKeyGenerator: () -> ByteArray = { generateRandomVaultKey() },
    private val maxSupportedSchemaVersion: Int = SyncDeviceManifest.CURRENT_SCHEMA_VERSION,
    private val postPullHook: suspend (SyncStorage, SyncVaultKeys, SyncPullResult) -> Unit = { _, _, _ -> },
    private val postPublishHook: suspend (SyncStorage, SyncVaultKeys, SyncPullResult, SyncPublishResult?) -> Unit =
        { _, _, _, _ -> },
    private val singlePhotoDownloader: (suspend (SyncStorage, SyncVaultKeys, String) -> SinglePhotoDownloadResult)? =
        null,
    private val rekeyPhotoUploader: suspend (SyncStorage, SyncVaultKeys, List<ItemPhotoEntity>) -> Unit =
        { _, _, _ -> },
    private val forcePhotoDownloadRunner: (suspend (SyncStorage, SyncVaultKeys) -> SyncBlobBatchResult)? = null,
    onSyncDisabled: () -> Unit = {},
    savedMealDao: SavedMealDao? = null,
    revokeOAuthGrant: suspend (SyncWebDavCredentials) -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val cycleMutex = Mutex()
    private val _status = MutableStateFlow<SyncEngineStatus>(SyncEngineStatus.Idle)
    val status: StateFlow<SyncEngineStatus> = _status.asStateFlow()

    private val lifecycleCoordinator = SyncVaultLifecycleCoordinator(
        keyManager = keyManager,
        preferencesStore = preferencesStore,
        seeder = seeder,
        puller = puller,
        publisher = publisher,
        projector = projector,
        syncRecordDao = syncRecordDao,
        syncBucketStateDao = syncBucketStateDao,
        syncOwnSegmentDao = syncOwnSegmentDao,
        syncLocalStateDao = syncLocalStateDao,
        syncPeerDao = syncPeerDao,
        syncBlobQueueDao = syncBlobQueueDao,
        entryDao = entryDao,
        savedPlaceDao = savedPlaceDao,
        plannedEntryDao = plannedEntryDao,
        goalDao = goalDao,
        mealBalanceDao = mealBalanceDao,
        transactionRunner = transactionRunner,
        storageFactory = storageFactory,
        photoBlobIdResolver = photoBlobIdResolver,
        onPhotoFilesRemoved = onPhotoFilesRemoved,
        onDataProjected = onDataProjected,
        clock = clock,
        uuidGenerator = uuidGenerator,
        vaultKeyGenerator = vaultKeyGenerator,
        maxSupportedSchemaVersion = maxSupportedSchemaVersion,
        onSyncDisabled = onSyncDisabled,
        setStatus = { _status.value = it },
        savedMealDao = savedMealDao,
        revokeOAuthGrant = revokeOAuthGrant
    )

    /**
     * Runs one serialized sync cycle (Section 7.5).
     *
     * Never throws for expected network/lock/precondition conditions; callers inspect [SyncCycleOutcome].
     */
    suspend fun runSyncCycle(): SyncCycleOutcome = withContext(ioDispatcher) {
        cycleMutex.withLock {
            // Step 1: Preconditions.
            if (!isStorageReady()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY)
            if (isDeviceLocked()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
            if (!preferencesStore.getPreferences().enabled) {
                return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.SYNC_DISABLED)
            }

            val bundle = try {
                keyManager.read()
            } catch (_: UserNotAuthenticatedException) {
                return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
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
            } catch (e: CancellationException) {
                _status.value = SyncEngineStatus.Idle
                throw e
            } catch (e: SyncStorageException) {
                val outcome = SyncCycleOutcome.Failed(e.kind, e.message ?: "Sync storage error")
                _status.value = SyncEngineStatus.Error(outcome.message)
                outcome
            } catch (e: IOException) {
                val outcome = SyncCycleOutcome.Failed(SyncStorageErrorKind.TRANSIENT, e.message ?: "Sync I/O error")
                _status.value = SyncEngineStatus.Error(outcome.message)
                outcome
            } catch (e: Exception) {
                val outcome = SyncCycleOutcome.Failed(null, e.message ?: "Unexpected sync error")
                _status.value = SyncEngineStatus.Error(outcome.message)
                outcome
            }
        }
    }

    /**
     * Runs only the decoupled photo blob transfer queue under the process-wide [cycleMutex] (used by the
     * unmetered periodic photo WorkManager task when Wi-Fi-only is enabled, Section 7.6).
     */
    suspend fun runPhotoSyncOnly(): SyncCycleOutcome = withContext(ioDispatcher) {
        cycleMutex.withLock {
            if (!isStorageReady()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.STORAGE_NOT_READY)
            if (isDeviceLocked()) return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
            if (!preferencesStore.getPreferences().enabled) {
                return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.SYNC_DISABLED)
            }
            val bundle = try {
                keyManager.read()
            } catch (_: UserNotAuthenticatedException) {
                return@withLock SyncCycleOutcome.Skipped(SyncSkipReason.DEVICE_LOCKED)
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncStorageException) {
                SyncCycleOutcome.Failed(e.kind, e.message ?: "Photo sync storage error")
            } catch (e: IOException) {
                SyncCycleOutcome.Failed(SyncStorageErrorKind.TRANSIENT, e.message ?: "Photo sync I/O error")
            } catch (e: Exception) {
                SyncCycleOutcome.Failed(null, e.message ?: "Unexpected photo sync error")
            }
        }
    }

    /**
     * Immediately downloads one pending photo identified by [photoUuid], overriding Wi-Fi-only for that
     * single photo (specs/device-sync.md Section 7.5 step 5 "Download photo" action).
     */
    suspend fun downloadPhotoNow(photoUuid: String): SinglePhotoDownloadResult = withContext(ioDispatcher) {
        val downloader = singlePhotoDownloader
            ?: return@withContext SinglePhotoDownloadResult.TransientError("Photo transfer unavailable")
        if (!isStorageReady() || isDeviceLocked() || !preferencesStore.getPreferences().enabled) {
            return@withContext SinglePhotoDownloadResult.TransientError("Sync is unavailable")
        }
        val bundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return@withContext SinglePhotoDownloadResult.TransientError("Sync key unavailable")
        } ?: return@withContext SinglePhotoDownloadResult.TransientError("Sync is not configured")

        bundle.use { activeBundle ->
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
    ): CreateVaultResult = withContext(ioDispatcher) {
        cycleMutex.withLock {
            lifecycleCoordinator.createVault(credentials = credentials, displayName = displayName)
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
        return withContext(ioDispatcher) {
            cycleMutex.withLock {
                lifecycleCoordinator.joinVault(
                    credentials = credentials,
                    vaultKey = vaultKey,
                    mode = mode,
                    displayName = displayName,
                    keepExistingSyncRecords = keepExistingSyncRecords
                )
            }
        }
    }

    /**
     * Marks [peerDeviceId] as removed and publishes a manifest listing it in `removedDevices` (Section 2.3 step 2).
     */
    suspend fun removeDevice(
        peerDeviceId: String,
        displayName: String = deviceDisplayNameProvider()
    ): SyncCycleOutcome = withContext(ioDispatcher) {
        cycleMutex.withLock {
            lifecycleCoordinator.removeDevice(
                peerDeviceId = peerDeviceId,
                displayName = displayName,
                executeCycle = ::executeCycleLocked
            )
        }
    }

    /**
     * Turns off sync on this device: best-effort publishes a `LEFT` manifest, destroys `morsel_sync.key`,
     * clears sync tables, and sets `enabled = false` while keeping all local meals and photos intact (Section 8.2).
     */
    suspend fun turnOffSync(displayName: String = deviceDisplayNameProvider()) = withContext(ioDispatcher) {
        cycleMutex.withLock {
            lifecycleCoordinator.turnOffSync(displayName = displayName)
        }
    }

    /**
     * Deletes remote `vaults/<vaultId>/` and `morsel-vault.json`, then turns sync off locally while keeping
     * local user data intact (Section 8.2).
     */
    suspend fun deleteRemoteSyncData() = withContext(ioDispatcher) {
        cycleMutex.withLock {
            lifecycleCoordinator.deleteRemoteSyncData()
        }
    }

    /**
     * Tests and updates WebDAV URL, username, or password/token inside `morsel_sync.key` without re-pairing
     * (Section 8.2). Fails closed if probe fails or if the target folder already holds a different vault.
     */
    suspend fun updateWebDavCredentials(newCredentials: SyncWebDavCredentials): UpdateCredentialsResult =
        withContext(ioDispatcher) {
            cycleMutex.withLock {
                lifecycleCoordinator.updateWebDavCredentials(newCredentials = newCredentials)
            }
        }

    /**
     * One-time download of all pending photo blobs overriding Wi-Fi-only (used before re-keying, Section 2.3 step 3).
     */
    suspend fun downloadAllPendingPhotosIgnoringWifi(): Boolean = withContext(ioDispatcher) {
        cycleMutex.withLock {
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
    }

    /**
     * Rotates `vaultKey` onto a fresh `vaultId`, uploads full state + photo blobs into `vaults/<newVaultId>/`,
     * atomically switches `morsel-vault.json`, updates `morsel_sync.key`, clears `recoveryPhraseBackedUp`, and
     * best-effort deletes `vaults/<oldVaultId>/` (Section 2.3 step 3).
     */
    suspend fun rekeyVault(
        displayName: String = deviceDisplayNameProvider(),
        uploadLocalPhotos: suspend (SyncStorage, SyncVaultKeys, List<ItemPhotoEntity>) -> Unit = rekeyPhotoUploader
    ): RekeyVaultResult = withContext(ioDispatcher) {
        cycleMutex.withLock {
            lifecycleCoordinator.rekeyVault(
                displayName = displayName,
                uploadLocalPhotos = uploadLocalPhotos
            )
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
            val pointer = parseSyncVaultPointerOrNull(pointerBytes)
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
                removedDevices = lifecycleCoordinator.getLocalRemovedDevices(),
                forceManifestPublish = forceManifestPublish || pullResult.coveredManifestsChanged
            )
        }

        // Step 7 hook (Garbage collection in Phase 3.6).
        postPublishHook(storage, keys, pullResult, publishResult)

        val now = clock.millis()
        lifecycleCoordinator.updateLastSyncedAt(now)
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

    companion object {
        private val secureRandom = SecureRandom()

        fun generateRandomVaultKey(): ByteArray = ByteArray(SyncKeyHierarchy.VAULT_KEY_BYTES).also {
            secureRandom.nextBytes(it)
        }
    }
}
