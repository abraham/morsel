package fyi.morsel

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.ui.recovery.StorageRecoveryScreen
import fyi.morsel.ui.theme.MorselTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var logFoodReminderTrigger by mutableIntStateOf(0)
    private var logFoodReminderSlot by mutableStateOf<EntrySlot?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Recents thumbnails are stored unencrypted, so keep meal photos and notes out of them.
        setRecentsScreenshotEnabled(false)
        // Keep meal descriptions away from autofill services, which may cache or sync what they capture.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (savedInstanceState == null) {
            consumeReminderIntent(intent)
        }
        val container = (application as MorselApplication).container
        setContent {
            MorselTheme {
                val status by container.storage.status.collectAsStateWithLifecycle()
                when (val current = status) {
                    StorageStatus.Checking -> Surface(modifier = Modifier.fillMaxSize()) {}

                    StorageStatus.Ready -> MorselApp(
                        entryRepository = container.entryRepository,
                        plannedEntryRepository = container.plannedEntryRepository,
                        photoStore = container.photoStore,
                        imageLoader = container.imageLoader,
                        geocodingClient = container.osmGeocodingClient,
                        deviceLocationProvider = container.deviceLocationProvider,
                        mealReminderStore = container.mealReminderStore,
                        mealReminderScheduler = container.mealReminderScheduler,
                        npuCapabilityDetector = container.npuCapabilityDetector,
                        aiPreferencesStore = container.aiPreferencesStore,
                        gemmaModelDownloader = container.gemmaModelDownloader,
                        photoAnalyzer = container.photoAnalyzer,
                        mealPlanAiParser = container.mealPlanAiParser,
                        aiDownloadScope = container.applicationScope,
                        logFoodTrigger = logFoodReminderTrigger,
                        logFoodSlot = logFoodReminderSlot,
                        onLogFoodTriggerConsumed = {
                            logFoodReminderTrigger = 0
                            logFoodReminderSlot = null
                        },
                        clock = container.clock
                    )

                    is StorageStatus.Failed -> {
                        // Never bypass storage recovery via a notification deep link.
                        if (logFoodReminderTrigger != 0) {
                            logFoodReminderTrigger = 0
                            logFoodReminderSlot = null
                        }
                        StorageRecoveryScreen(
                            unrecoverable = current.unrecoverable,
                            // Runs on the app scope so a rotation mid-reset can't cancel it.
                            onRetry = { container.applicationScope.launch { container.storage.check() } },
                            onReset = { container.applicationScope.launch { container.storage.reset() } }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeReminderIntent(intent)
    }

    private fun consumeReminderIntent(launchIntent: Intent?) {
        if (launchIntent?.action != MealReminderNotifications.ACTION_LOG_FOOD_REMINDER) return
        val reminderSlot = MealReminderSlot.fromId(
            launchIntent.getStringExtra(MealReminderNotifications.EXTRA_SLOT_ID)
        )
        logFoodReminderSlot = reminderSlot?.toEntrySlot()
        logFoodReminderTrigger += 1
        // Clear the action so activity recreation does not re-open the camera repeatedly.
        setIntent(Intent(launchIntent).apply { action = null })
    }
}
