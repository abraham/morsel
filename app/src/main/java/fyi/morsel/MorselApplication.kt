package fyi.morsel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.pm.ApplicationInfo
import android.os.StrictMode
import android.util.Log
import androidx.core.content.ContextCompat
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.notifications.MealReminderNotifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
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
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            enableStrictMode()
        }
        super.onCreate()
        container = AppContainer(this)
        container.applicationScope.launch {
            try {
                MealReminderNotifications.ensureChannel(this@MorselApplication)
                if (container.mealReminderStore.getSchedule().enabledCount > 0) {
                    container.mealReminderScheduler.rescheduleAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Meal reminder initialization failed", e)
            }
            container.storage.check()
            // Cleanup only runs once the encrypted storage has opened (possibly after a user-confirmed reset).
            container.storage.status.first { it == StorageStatus.Ready }
            try {
                container.entryDraftRepository.sweepAbandonedDrafts()
                val referenced = container.entryRepository.getAllReferencedPhotoFileNames()
                container.photoStore.sweepOrphans(referenced)
                if (container.mealReminderStore.getSchedule().enabledCount > 0) {
                    container.mealReminderScheduler.rescheduleAll()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Best-effort cleanup; orphans are retried on the next launch.
                Log.w(TAG, "Orphan cleanup failed", e)
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            // Don't keep decrypted photos or large AI weights in RAM while the app isn't visible.
            container.imageLoader.memoryCache?.clear()
            container.photoAnalyzer.unload()
        }
    }

    /**
     * Debug builds (including instrumented test runs) crash on disk I/O on the main thread caused by
     * Morsel's own code, such as Keystore or database setup during startup, so it's caught before
     * release. Every violation is logged; ones with no Morsel frames (framework internals, or test
     * tooling like the Accessibility Test Framework loading its strings) don't crash. Leaked
     * closeables are only logged because detection depends on GC timing.
     */
    private fun enableStrictMode() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectCustomSlowCalls()
                .penaltyLog()
                .penaltyListener(ContextCompat.getMainExecutor(this)) { violation ->
                    if (violation.stackTrace.any { it.className.startsWith(APP_PACKAGE_PREFIX) }) {
                        throw IllegalStateException("StrictMode: main-thread violation in app code", violation)
                    }
                }
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .detectLeakedRegistrationObjects()
                .penaltyLog()
                .build()
        )
    }

    private companion object {
        const val TAG = "MorselApplication"
        const val APP_PACKAGE_PREFIX = "fyi.morsel."
    }
}
