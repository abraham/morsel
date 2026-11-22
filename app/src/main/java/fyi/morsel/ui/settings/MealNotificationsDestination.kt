package fyi.morsel.ui.settings

import android.app.AlarmManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.notifications.MealReminderNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun MealNotificationsDestination(dependencies: AppDependencies, onNavigateBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            MealReminderNotifications.ensureChannel(context)
        }
    }
    val viewModel: MealNotificationsViewModel = viewModel(
        factory = MealNotificationsViewModel.factory(
            store = dependencies.mealReminderStore,
            scheduler = dependencies.mealReminderScheduler,
            initialNotificationsAllowed = MealReminderNotifications.areNotificationsEnabled(context),
            initialExactAlarmsAllowed = dependencies.mealReminderScheduler?.canScheduleExactAlarms()
                ?: (context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true)
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    MealNotificationsScreen(
        uiState = uiState,
        onToggleSlot = viewModel::onToggleSlot,
        onPermissionResult = viewModel::onNotificationPermissionResult,
        onChangeTime = viewModel::onChangeTime,
        onRefreshSystemState = viewModel::onSystemStateRefreshed,
        onOpenNotificationSettings = { openAppNotificationSettings(context) },
        onOpenExactAlarmSettings = { openExactAlarmSettings(context) },
        onNavigateBack = onNavigateBack
    )
}
