package fyi.morsel

import android.app.KeyguardManager
import android.content.Intent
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
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.StorageStatus
import fyi.morsel.data.notifications.MealReminderNotifications
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.onboarding.OnboardingGateState
import fyi.morsel.data.sync.WebDavOAuthCallbackPayload
import fyi.morsel.ui.recovery.StorageLoadingScreen
import fyi.morsel.ui.recovery.StorageRecoveryScreen
import fyi.morsel.ui.recovery.StorageRecoveryViewModel
import fyi.morsel.ui.theme.MorselTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var logFoodReminderTrigger by mutableIntStateOf(0)
    private var logFoodReminderSlot by mutableStateOf<EntrySlot?>(null)
    private var autoRetriedTransientFailure = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Recents thumbnails are stored unencrypted, so keep meal photos and notes out of them.
        setRecentsScreenshotEnabled(false)
        // Keep meal descriptions away from autofill services, which may cache or sync what they capture.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val container = (application as MorselApplication).container
        if (savedInstanceState == null) {
            consumeReminderIntent(intent)
            consumeOAuthRedirectIntent(intent, container)
        }
        setContent {
            MorselTheme {
                val status by container.storage.status.collectAsStateWithLifecycle()
                val onboardingState by container.onboardingGateResolver.state.collectAsStateWithLifecycle()
                val recoveryViewModel: StorageRecoveryViewModel = viewModel(
                    factory = StorageRecoveryViewModel.factory(
                        storage = container.storage,
                        actionScope = container.applicationScope
                    )
                )
                val recoveryState by recoveryViewModel.uiState.collectAsStateWithLifecycle()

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

                LaunchedEffect(status, logFoodReminderTrigger) {
                    if (status is StorageStatus.Failed && logFoodReminderTrigger != 0) {
                        // Never bypass storage recovery via a notification deep link.
                        logFoodReminderTrigger = 0
                        logFoodReminderSlot = null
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
                        if (onboardingState == OnboardingGateState.CHECKING || recoveryState.isBusy) {
                            StorageLoadingScreen(migrating = false)
                        } else {
                            val dependencies = remember(container) { container.toDependencies() }
                            MorselApp(
                                dependencies = dependencies,
                                showOnboarding = onboardingState == OnboardingGateState.SHOW_ONBOARDING &&
                                    logFoodReminderTrigger == 0 &&
                                    recoveryState.openSyncRestoreTrigger == 0,
                                logFoodTrigger = logFoodReminderTrigger,
                                logFoodSlot = logFoodReminderSlot,
                                onLogFoodTriggerConsumed = {
                                    logFoodReminderTrigger = 0
                                    logFoodReminderSlot = null
                                },
                                openSyncRestoreTrigger = recoveryState.openSyncRestoreTrigger,
                                onOpenSyncRestoreConsumed = recoveryViewModel::consumeOpenSyncRestoreTrigger
                            )
                        }
                    }

                    is StorageStatus.Failed -> {
                        StorageRecoveryScreen(
                            unrecoverable = current.unrecoverable,
                            isBusy = recoveryState.isBusy,
                            onRetry = recoveryViewModel::retry,
                            onReset = recoveryViewModel::reset,
                            onResetAndRestoreFromSync = recoveryViewModel::resetAndRestoreFromSync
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
        val container = (application as MorselApplication).container
        consumeOAuthRedirectIntent(intent, container)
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

    private fun consumeOAuthRedirectIntent(launchIntent: Intent?, container: AppContainer) {
        if (launchIntent?.action != Intent.ACTION_VIEW) return
        val uri = launchIntent.data ?: return
        if (uri.scheme != packageName || uri.host != OAUTH_CALLBACK_HOST || uri.path != OAUTH_CALLBACK_PATH) {
            return
        }
        val payload = WebDavOAuthCallbackPayload(
            code = uri.getQueryParameter("code"),
            state = uri.getQueryParameter("state"),
            iss = uri.getQueryParameter("iss"),
            error = uri.getQueryParameter("error"),
            errorDescription = uri.getQueryParameter("error_description")
        )
        // Clear the callback URI immediately so activity recreation never replays a single-use auth code.
        setIntent(Intent(launchIntent).apply { data = null })
        container.webDavOAuthSessionBus.deliverCallback(payload)
    }

    companion object {
        internal const val OAUTH_CALLBACK_HOST = "oauth"
        internal const val OAUTH_CALLBACK_PATH = "/callback"
    }
}
