package fyi.morsel

import android.app.Application
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MorselApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.applicationScope.launch {
            try {
                val referenced = container.mealRepository.getAllReferencedPhotoFileNames()
                container.photoStore.sweepOrphans(referenced)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best-effort cleanup; orphans are retried on the next launch.
                Log.w(TAG, "Orphan photo sweep failed", e)
            }
        }
    }

    private companion object {
        const val TAG = "MorselApplication"
    }
}
