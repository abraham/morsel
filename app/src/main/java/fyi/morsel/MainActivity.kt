package fyi.morsel

import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.onboarding.OnboardingGateState
import fyi.morsel.ui.recovery.StorageLoadingScreen
import fyi.morsel.ui.recovery.StorageRecoveryScreen
import fyi.morsel.ui.theme.MorselTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var logFoodReminderTrigger by mutableIntStateOf(0)
    private var logFoodReminderSlot by mutableStateOf<EntrySlot?>(null)
    private var openSyncRestoreTrigger by mutableIntStateOf(0)
    private var autoRetriedTransientFailure = false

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
                val onboardingState by container.onboardingGateResolver.state.collectAsStateWithLifecycle()

                SideEffect(status) {
                    if (status == StorageStatus.Ready) {
                        autoRetriedTransientFailure = false
                        container.applicationScope.launch {
                            container.onboardingGateResolver.resolve()
                        }
                    } else {
                        maybeRecheckStorageIfUnlocked(container)
                    }
                }

                LaunchedEffect(status, onboardingState, logFoodReminderTrigger) {
                    if (status == StorageStatus.Ready &&
                        onboardingState == OnboardingGateState.SHOW_ONBOARDING &&
                        logFoodReminderTrigger > 0
                    ) {
                        container.onboardingGateResolver.markCompleted()
                    }
                }

                when (val current = status) {
                    StorageStatus.Checking,
                    StorageStatus.Locked -> StorageLoadingScreen(migrating = false)

                    StorageStatus.Migrating -> StorageLoadingScreen(migrating = true)

                    StorageStatus.Ready -> {
                        if (onboardingState == OnboardingGateState.CHECKING) {
                            StorageLoadingScreen(migrating = false)
                        } else {
                            val dependencies = remember(container) { container.toDependencies() }
                            MorselApp(
                                dependencies = dependencies,
                                showOnboarding = onboardingState == OnboardingGateState.SHOW_ONBOARDING &&
                                    logFoodReminderTrigger == 0 &&
                                    openSyncRestoreTrigger == 0,
                                logFoodTrigger = logFoodReminderTrigger,
                                logFoodSlot = logFoodReminderSlot,
                                onLogFoodTriggerConsumed = {
                                    logFoodReminderTrigger = 0
                                    logFoodReminderSlot = null
                                },
                                openSyncRestoreTrigger = openSyncRestoreTrigger,
                                onOpenSyncRestoreConsumed = {
                                    openSyncRestoreTrigger = 0
                                }
                            )
                        }
                    }

                    is StorageStatus.Failed -> {
                        // Never bypass storage recovery via a notification deep link.
                        if (logFoodReminderTrigger != 0) {
                            logFoodReminderTrigger = 0
                            logFoodReminderSlot = null
                        }
                        val showDeviceSync = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
                        StorageRecoveryScreen(
                            unrecoverable = current.unrecoverable,
                            // Runs on the app scope so a rotation mid-reset can't cancel it.
                            onRetry = { container.applicationScope.launch { container.storage.check() } },
                            onReset = { container.applicationScope.launch { container.storage.reset() } },
                            onResetAndRestoreFromSync = if (showDeviceSync) {
                                {
                                    container.applicationScope.launch {
                                        container.storage.reset()
                                        openSyncRestoreTrigger += 1
                                    }
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val container = (application as MorselApplication).container
        maybeRecheckStorageIfUnlocked(container)
        if (container.storage.status.value == StorageStatus.Ready) {
            container.syncScheduler.onAppForeground()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val container = (application as MorselApplication).container
            maybeRecheckStorageIfUnlocked(container)
        }
    }

    override fun onStop() {
        super.onStop()
        autoRetriedTransientFailure = false
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeReminderIntent(intent)
    }

    private fun maybeRecheckStorageIfUnlocked(container: AppContainer) {
        val isLocked = getSystemService(KeyguardManager::class.java)?.isDeviceLocked == true
        if (isLocked) return

        when (val current = container.storage.status.value) {
            StorageStatus.Locked -> {
                container.applicationScope.launch { container.storage.checkIfNeeded() }
            }

            is StorageStatus.Failed -> {
                if (!current.unrecoverable && !autoRetriedTransientFailure) {
                    autoRetriedTransientFailure = true
                    container.applicationScope.launch { container.storage.checkIfNeeded() }
                }
            }

            StorageStatus.Checking,
            StorageStatus.Migrating,
            StorageStatus.Ready -> Unit
        }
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
