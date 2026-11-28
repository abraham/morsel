package fyi.morsel.data.signals

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Fire-and-forget collector for local non-PII action signals.
 * Implementations MUST never block the caller, throw exceptions, or buffer events unencrypted.
 */
interface SignalEventCollector {
    fun record(event: SignalEventDraft)
}

object NoOpSignalEventCollector : SignalEventCollector {
    override fun record(event: SignalEventDraft) = Unit
}

class DefaultSignalEventCollector(
    private val scope: CoroutineScope,
    private val preferencesStore: SignalsPreferencesStore,
    private val repositoryProvider: () -> SignalEventRepository,
    private val isStorageReady: () -> Boolean = { true },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val logWarning: (String, Throwable) -> Unit = { message, e -> Log.w(TAG, message, e) }
) : SignalEventCollector {
    override fun record(event: SignalEventDraft) {
        scope.launch(ioDispatcher) {
            try {
                if (!preferencesStore.getPreferences().actionCollectionEnabled) return@launch
                if (!isStorageReady()) return@launch
                val repository = repositoryProvider()
                repository.recordEvent(event)
                repository.pruneIfDue()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Fail closed and never crash or delay user flows (e.g., locked device or storage full).
                logWarning("Failed to record signal event ${event.eventType}", e)
            }
        }
    }

    private companion object {
        const val TAG = "SignalEventCollector"
    }
}
