package fyi.morsel.ui.log

import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PendingPhotoDownloadError(val eventId: Long, val photoUuid: String)

internal data class LogPendingPhotoState(
    val states: Map<String, PendingPhotoUiStatus> = emptyMap(),
    val error: PendingPhotoDownloadError? = null
)

/**
 * Coordinates on-demand downloads of synced pending photos for [LogViewModel], preventing
 * duplicate downloads for the same photo and surfacing retryable download errors.
 */
internal class LogPendingPhotoController(
    private val scope: CoroutineScope,
    private val downloadPhotoNow: (suspend (String) -> SinglePhotoDownloadResult)?
) {
    private val _state = MutableStateFlow(LogPendingPhotoState())
    val state: StateFlow<LogPendingPhotoState> = _state.asStateFlow()

    private val nextErrorEventId = AtomicLong(0L)

    fun download(photoUuid: String) {
        val downloader = downloadPhotoNow ?: return

        var started = false
        _state.update { current ->
            if (current.states[photoUuid] == PendingPhotoUiStatus.DOWNLOADING) {
                current
            } else {
                started = true
                current.copy(
                    states = current.states + (photoUuid to PendingPhotoUiStatus.DOWNLOADING),
                    error = current.error?.takeUnless { it.photoUuid == photoUuid }
                )
            }
        }
        if (!started) return

        scope.launch {
            var completed = false
            try {
                val result = downloader(photoUuid)
                completed = true
                applyResult(photoUuid, result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                completed = true
                applyResult(photoUuid, SinglePhotoDownloadResult.TransientError("Download failed"))
            } finally {
                if (!completed) {
                    _state.update { current ->
                        current.copy(states = current.states - photoUuid)
                    }
                }
            }
        }
    }

    private fun applyResult(photoUuid: String, result: SinglePhotoDownloadResult) {
        val errorEvent = when (result) {
            is SinglePhotoDownloadResult.TransientError,
            is SinglePhotoDownloadResult.IntegrityError -> PendingPhotoDownloadError(
                eventId = nextErrorEventId.incrementAndGet(),
                photoUuid = photoUuid
            )

            else -> null
        }

        _state.update { current ->
            when (result) {
                is SinglePhotoDownloadResult.Downloaded,
                is SinglePhotoDownloadResult.AlreadyPresent,
                SinglePhotoDownloadResult.NotFoundLocally -> current.copy(
                    states = current.states - photoUuid,
                    error = current.error?.takeUnless { it.photoUuid == photoUuid }
                )

                SinglePhotoDownloadResult.Unavailable -> current.copy(
                    states = current.states + (photoUuid to PendingPhotoUiStatus.UNAVAILABLE),
                    error = current.error?.takeUnless { it.photoUuid == photoUuid }
                )

                is SinglePhotoDownloadResult.TransientError,
                is SinglePhotoDownloadResult.IntegrityError -> current.copy(
                    states = current.states - photoUuid,
                    error = errorEvent
                )
            }
        }
    }

    fun dismissError(eventId: Long) {
        _state.update { current ->
            if (current.error?.eventId == eventId) current.copy(error = null) else current
        }
    }
}
