package fyi.morsel.data.sync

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
