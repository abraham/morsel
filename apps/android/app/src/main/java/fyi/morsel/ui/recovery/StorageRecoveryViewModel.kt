package fyi.morsel.ui.recovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EncryptedStorage
import fyi.morsel.data.StorageStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class StorageRecoveryUiState(val isBusy: Boolean = false, val openSyncRestoreTrigger: Int = 0)

/**
 * Coordinates user-initiated storage recovery actions on [actionScope] so a configuration change
 * mid-reset cannot cancel them, while exposing thread-safe busy and sync-restore trigger state.
 */
internal class StorageRecoveryViewModel(
    private val checkStorage: suspend () -> Unit,
    private val resetStorage: suspend () -> Unit,
    private val isStorageReady: () -> Boolean,
    private val actionScope: CoroutineScope
) : ViewModel() {
    private val _uiState = MutableStateFlow(StorageRecoveryUiState())
    val uiState: StateFlow<StorageRecoveryUiState> = _uiState.asStateFlow()

    fun retry() {
        runExclusiveAction {
            checkStorage()
        }
    }

    fun reset() {
        runExclusiveAction {
            resetStorage()
        }
    }

    fun resetAndRestoreFromSync() {
        runExclusiveAction(openSyncRestoreOnSuccess = true) {
            resetStorage()
        }
    }

    fun consumeOpenSyncRestoreTrigger() {
        _uiState.update { state ->
            if (state.openSyncRestoreTrigger == 0) state else state.copy(openSyncRestoreTrigger = 0)
        }
    }

    private fun runExclusiveAction(openSyncRestoreOnSuccess: Boolean = false, action: suspend () -> Unit) {
        var started = false
        _uiState.update { state ->
            if (state.isBusy) {
                state
            } else {
                started = true
                state.copy(isBusy = true)
            }
        }
        if (!started) return

        actionScope.launch {
            var succeeded = false
            try {
                action()
                succeeded = isStorageReady()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                succeeded = false
            } finally {
                _uiState.update { state ->
                    state.copy(
                        isBusy = false,
                        openSyncRestoreTrigger = if (openSyncRestoreOnSuccess && succeeded) {
                            state.openSyncRestoreTrigger + 1
                        } else {
                            state.openSyncRestoreTrigger
                        }
                    )
                }
            }
        }
    }

    companion object {
        fun factory(storage: EncryptedStorage, actionScope: CoroutineScope): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    StorageRecoveryViewModel(
                        checkStorage = storage::check,
                        resetStorage = storage::reset,
                        isStorageReady = { storage.status.value == StorageStatus.Ready },
                        actionScope = actionScope
                    )
                }
            }
    }
}
