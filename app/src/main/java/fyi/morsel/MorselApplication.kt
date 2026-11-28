package fyi.morsel

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.pm.ApplicationInfo
import android.os.StrictMode
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import fyi.morsel.data.EncryptedStorage
import fyi.morsel.data.notifications.MealReminderEntryPoint
import fyi.morsel.data.notifications.MealReminderHandler
import fyi.morsel.data.sync.SyncEngine
import fyi.morsel.data.sync.SyncEntryPoint
import fyi.morsel.data.sync.SyncPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class MorselApplication :
    Application(),
    SingletonImageLoader.Factory,
    MealReminderEntryPoint,
    SyncEntryPoint,
    Configuration.Provider {
    lateinit var container: AppContainer
        private set

    override val reminderScope: CoroutineScope
        get() = container.applicationScope

    override val mealReminderHandler: MealReminderHandler
        get() = container.mealReminderHandler

    override val encryptedStorage: EncryptedStorage
        get() = container.storage

    override val syncEngine: SyncEngine
        get() = container.syncEngine

    override val syncPreferencesStore: SyncPreferencesStore
        get() = container.syncPreferencesStore

    // On-demand WorkManager initialization (default androidx.startup initializer is removed in AndroidManifest).
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(
                if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) Log.INFO else Log.ERROR
            )
            .build()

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
            container.startupCoordinator.run()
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
        const val APP_PACKAGE_PREFIX = "fyi.morsel."
    }
}
