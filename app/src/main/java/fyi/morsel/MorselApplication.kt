package fyi.morsel

import android.app.Application
import kotlinx.coroutines.launch

class MorselApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.applicationScope.launch {
            runCatching {
                val referenced = container.mealRepository.getAllReferencedPhotoFileNames()
                container.photoStore.sweepOrphans(referenced)
            }
        }
    }
}
