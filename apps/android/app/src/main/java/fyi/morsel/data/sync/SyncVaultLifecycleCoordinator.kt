package fyi.morsel.data.sync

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
import java.time.Clock

@Suppress("LongParameterList")
internal class SyncVaultLifecycleCoordinator(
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
    private val photoBlobIdResolver: suspend (fileName: String, keys: SyncVaultKeys) -> String?,
    private val onPhotoFilesRemoved: (Set<String>) -> Unit,
    private val onDataProjected: () -> Unit,
    private val clock: Clock,
    private val uuidGenerator: () -> String,
    private val vaultKeyGenerator: () -> ByteArray,
    private val maxSupportedSchemaVersion: Int,
    private val onSyncDisabled: () -> Unit,
    private val setStatus: (SyncEngineStatus) -> Unit,
    private val savedMealDao: SavedMealDao? = null,
    private val revokeOAuthGrant: suspend (SyncWebDavCredentials) -> Unit = {}
) {
    suspend fun createVault(credentials: SyncWebDavCredentials, displayName: String): CreateVaultResult {
        val storage = storageFactory(credentials)
        when (val probe = storage.probe()) {
            is SyncProbeResult.Failure -> return CreateVaultResult.ProbeFailed(probe)
            is SyncProbeResult.Success -> Unit
        }

        val existingPointerBytes = try {
            storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        } catch (e: IOException) {
            return CreateVaultResult.Failed(e.message ?: "Could not check existing vault pointer")
        }
        if (existingPointerBytes != null) {
            val parsed = parseSyncVaultPointerOrNull(existingPointerBytes)
            return CreateVaultResult.VaultAlreadyExists(parsed)
        }

        val vaultId = uuidGenerator()
        val deviceId = uuidGenerator()
        val vaultKey = vaultKeyGenerator()
        try {
            return SyncVaultKeys.derive(vaultId = vaultId, vaultKey = vaultKey).use { keys ->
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
                    return@use CreateVaultResult.Failed(e.message ?: "Failed to publish initial vault")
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
                    return@use CreateVaultResult.Failed(e.message ?: "Failed to write vault pointer")
                }

                // Mandatory re-read per Section 4.2 to resolve concurrent creation even if server ignored If-None-Match.
                val confirmedBytes = try {
                    storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
                } catch (e: IOException) {
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    return@use CreateVaultResult.Failed(e.message ?: "Failed to confirm vault pointer")
                }
                val confirmed = confirmedBytes?.let(::parseSyncVaultPointerOrNull)
                if (confirmed == null || confirmed.vaultId != vaultId || !keys.verifyVaultPointerMac(confirmed.mac)) {
                    bestEffortDelete(storage, SyncStoragePaths.vaultRoot(vaultId))
                    transactionRunner.runInTransaction { clearSyncTablesLocked() }
                    return@use CreateVaultResult.ConcurrentCreationLost(confirmed)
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
                setStatus(SyncEngineStatus.Synced(syncedAtEpochMs = now))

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

    suspend fun joinVault(
        credentials: SyncWebDavCredentials,
        vaultKey: ByteArray,
        mode: SyncJoinMode,
        displayName: String,
        keepExistingSyncRecords: Boolean
    ): JoinVaultResult {
        if (mode == SyncJoinMode.CANCEL) {
            return JoinVaultResult.Cancelled
        }
        val storage = storageFactory(credentials)
        when (val probe = storage.probe()) {
            is SyncProbeResult.Failure -> return JoinVaultResult.ProbeFailed(probe)
            is SyncProbeResult.Success -> Unit
        }

        val pointerBytes = try {
            storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
        } catch (e: IOException) {
            return JoinVaultResult.Failed(e.message ?: "Failed to read vault pointer")
        } ?: return JoinVaultResult.VaultNotFound

        val pointer = parseSyncVaultPointerOrNull(pointerBytes) ?: return JoinVaultResult.InvalidVaultKey
        if (!SyncKeyHierarchy.verifyVaultPointerMac(pointer.vaultId, vaultKey, pointer.mac)) {
            return JoinVaultResult.InvalidVaultKey
        }

        val vaultId = pointer.vaultId
        val deviceId = uuidGenerator()
        val keyCopy = vaultKey.copyOf()
        return try {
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

    suspend fun removeDevice(
        peerDeviceId: String,
        displayName: String,
        executeCycle: suspend (SyncStorage, SyncVaultKeys, String, String, Boolean) -> SyncCycleOutcome
    ): SyncCycleOutcome {
        SyncCrypto.requireCanonicalUuid(peerDeviceId, "peerDeviceId")
        val bundle = keyManager.read()
            ?: return SyncCycleOutcome.Skipped(SyncSkipReason.KEY_MISSING_OR_UNAVAILABLE)

        return bundle.use { activeBundle ->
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
                executeCycle(storage, keys, activeBundle.deviceId, displayName, true)
            }
        }
    }

    suspend fun turnOffSync(displayName: String) {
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
                if (activeBundle.webDav.isOAuth) {
                    try {
                        revokeOAuthGrant(activeBundle.webDav)
                    } catch (_: IOException) {
                        // Best-effort RFC 7009 grant revocation; proceed with local turn-off even when offline.
                    }
                }
            }
        }
        keyManager.destroy()
        transactionRunner.runInTransaction { clearSyncTablesLocked() }
        preferencesStore.setEnabled(false)
        onSyncDisabled()
        setStatus(SyncEngineStatus.Idle)
    }

    suspend fun deleteRemoteSyncData() {
        val bundle = runCatching { keyManager.read() }.getOrNull()
        if (bundle != null) {
            bundle.use { activeBundle ->
                val storage = storageFactory(activeBundle.webDav)
                storage.delete(SyncStoragePaths.vaultRoot(activeBundle.vaultId))
                storage.delete(SyncStoragePaths.VAULT_POINTER_PATH)
                if (activeBundle.webDav.isOAuth) {
                    try {
                        revokeOAuthGrant(activeBundle.webDav)
                    } catch (_: IOException) {
                        // Best-effort RFC 7009 grant revocation after deleting remote data.
                    }
                }
            }
        }
        keyManager.destroy()
        transactionRunner.runInTransaction { clearSyncTablesLocked() }
        preferencesStore.setEnabled(false)
        onSyncDisabled()
        setStatus(SyncEngineStatus.Idle)
    }

    suspend fun updateWebDavCredentials(newCredentials: SyncWebDavCredentials): UpdateCredentialsResult {
        val existingBundle = try {
            keyManager.read()
        } catch (_: UnrecoverableKeyException) {
            return UpdateCredentialsResult.Failed("Sync key unavailable")
        } ?: return UpdateCredentialsResult.Failed("Sync is not configured")

        return existingBundle.use { current ->
            val storage = storageFactory(newCredentials)
            when (val probe = storage.probe()) {
                is SyncProbeResult.Failure -> return@use UpdateCredentialsResult.ProbeFailed(probe)
                is SyncProbeResult.Success -> Unit
            }
            val pointerBytes = try {
                storage.get(SyncStoragePaths.VAULT_POINTER_PATH)
            } catch (e: IOException) {
                return@use UpdateCredentialsResult.Failed(e.message ?: "Could not verify vault pointer")
            }
            if (pointerBytes != null) {
                val pointer = parseSyncVaultPointerOrNull(pointerBytes)
                val matches = current.deriveVaultKeys().use { keys ->
                    pointer != null && pointer.vaultId == keys.vaultId && keys.verifyVaultPointerMac(pointer.mac)
                }
                if (!matches) {
                    return@use UpdateCredentialsResult.VaultMismatch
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
            val oldOAuth = current.webDav.oauth
            val newOAuth = newCredentials.oauth
            if (oldOAuth != null && oldOAuth.clientId != newOAuth?.clientId) {
                try {
                    revokeOAuthGrant(current.webDav)
                } catch (_: IOException) {
                    // Best-effort revocation of superseded OAuth grant.
                }
            }
            UpdateCredentialsResult.Updated
        }
    }

    suspend fun rekeyVault(
        displayName: String,
        uploadLocalPhotos: suspend (SyncStorage, SyncVaultKeys, List<ItemPhotoEntity>) -> Unit
    ): RekeyVaultResult {
        val pendingCount = entryDao.getAllPhotos().count { it.fileName == null }
        if (pendingCount > 0) {
            return RekeyVaultResult.PendingPhotosRemaining(pendingCount)
        }

        val oldBundle = keyManager.read() ?: return RekeyVaultResult.Failed("Sync is not configured")
        val newVaultId = uuidGenerator()
        val newDeviceId = uuidGenerator()
        val newVaultKey = vaultKeyGenerator()

        return try {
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
                    setStatus(SyncEngineStatus.Synced(syncedAtEpochMs = now))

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

    suspend fun getLocalRemovedDevices(): List<String> = syncPeerDao.getAllPeers()
        .filter { it.status == SyncPeerStatuses.REMOVED }
        .map { it.deviceId }

    suspend fun updateLastSyncedAt(epochMs: Long) {
        transactionRunner.runInTransaction {
            val current = syncLocalStateDao.getState() ?: SyncLocalStateEntity()
            syncLocalStateDao.upsertState(current.copy(lastSyncedAt = epochMs))
        }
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
            savedMealDao?.deleteAllSavedMeals()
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
        setStatus(SyncEngineStatus.Synced(syncedAtEpochMs = now, readOnlyMode = pullResult.readOnlyRequired))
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
        setStatus(SyncEngineStatus.Synced(syncedAtEpochMs = now, readOnlyMode = pullResult.readOnlyRequired))

        return JoinVaultResult.Joined(
            vaultId = vaultId,
            deviceId = deviceId,
            mode = SyncJoinMode.MERGE,
            pullResult = pullResult,
            publishResult = publishResult,
            readOnlyMode = pullResult.readOnlyRequired
        )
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
}

internal fun parseSyncVaultPointerOrNull(bytes: ByteArray): SyncVaultPointer? = try {
    SyncVaultPointer.fromCanonicalBytes(bytes)
} catch (_: IllegalArgumentException) {
    null
}
