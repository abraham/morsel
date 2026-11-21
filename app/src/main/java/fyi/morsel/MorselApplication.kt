package fyi.morsel

import android.app.Application
import android.util.Log
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MorselApplication :
    Application(),
    SingletonImageLoader.Factory {
    lateinit var container: AppContainer
        private set

    // Any AsyncImage that omits an explicit imageLoader still gets the loader without a disk cache,
    // so decrypted photos can never be cached to disk by Coil's default singleton.
    override fun newImageLoader(context: PlatformContext): ImageLoader = container.imageLoader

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
