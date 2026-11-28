package fyi.morsel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.notifications.MealReminderSlot
import fyi.morsel.data.signals.SignalEventDraft
import fyi.morsel.navigation.AiSettingsRoute
import fyi.morsel.navigation.CaptureRoute
import fyi.morsel.navigation.CapturedPhotosNavResult
import fyi.morsel.navigation.EditorRoute
import fyi.morsel.navigation.FoodSuggestionsSettingsRoute
import fyi.morsel.navigation.GoalEditorRoute
import fyi.morsel.navigation.GoalsRoute
import fyi.morsel.navigation.LocationsSettingsRoute
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.LogRoute
import fyi.morsel.navigation.MealBalanceSettingsRoute
import fyi.morsel.navigation.MealNotificationsRoute
import fyi.morsel.navigation.MealsRoute
import fyi.morsel.navigation.OnboardingRoute
import fyi.morsel.navigation.PlanMealRoute
import fyi.morsel.navigation.PlanNextWeekRoute
import fyi.morsel.navigation.ReminderDestination
import fyi.morsel.navigation.ReminderDestinationResolver
import fyi.morsel.navigation.SettingsRoute
import fyi.morsel.navigation.ShoppingListRoute
import fyi.morsel.navigation.SignalsRoute
import fyi.morsel.navigation.SyncPairDeviceRoute
import fyi.morsel.navigation.SyncPairMode
import fyi.morsel.navigation.SyncRecoveryPhraseMode
import fyi.morsel.navigation.SyncRecoveryPhraseRoute
import fyi.morsel.navigation.SyncSettingsRoute
import fyi.morsel.navigation.SyncSetupMode
import fyi.morsel.navigation.SyncSetupRoute
import fyi.morsel.ui.capture.CaptureDestination
import fyi.morsel.ui.common.SystemTimeChangedEffect
import fyi.morsel.ui.editor.EditorDestination
import fyi.morsel.ui.goals.GoalEditorDestination
import fyi.morsel.ui.goals.GoalsDestination
import fyi.morsel.ui.log.LogDestination
import fyi.morsel.ui.meals.MealsDestination
import fyi.morsel.ui.onboarding.OnboardingDestination
import fyi.morsel.ui.plan.PlanMealDestination
import fyi.morsel.ui.plan.PlanNextWeekDestination
import fyi.morsel.ui.settings.AiSettingsDestination
import fyi.morsel.ui.settings.FoodSuggestionsSettingsDestination
import fyi.morsel.ui.settings.LocationsSettingsDestination
import fyi.morsel.ui.settings.MealBalanceSettingsDestination
import fyi.morsel.ui.settings.MealNotificationsDestination
import fyi.morsel.ui.settings.SettingsDestination
import fyi.morsel.ui.shopping.ShoppingListDestination
import fyi.morsel.ui.signals.SignalsDestination
import fyi.morsel.ui.sync.SyncPairDeviceDestination
import fyi.morsel.ui.sync.SyncRecoveryPhraseDestination
import fyi.morsel.ui.sync.SyncSettingsDestination
import fyi.morsel.ui.sync.SyncSetupDestination
import java.time.ZoneId

@Composable
fun MorselApp(
    dependencies: AppDependencies,
    modifier: Modifier = Modifier,
    showOnboarding: Boolean = false,
    logFoodTrigger: Int = 0,
    logFoodSlot: EntrySlot? = null,
    onLogFoodTriggerConsumed: () -> Unit = {},
    openSyncRestoreTrigger: Int = 0,
    onOpenSyncRestoreConsumed: () -> Unit = {},
    // Null follows the device time zone, including changes while the app is running.
    fixedZoneId: ZoneId? = null
) {
    val navController = rememberNavController()
    val handoffViewModel: LogHandoffViewModel = viewModel()

    var systemZoneId by remember { mutableStateOf(ZoneId.systemDefault()) }
    var timeRevision by remember { mutableIntStateOf(0) }
    if (fixedZoneId == null) {
        SystemTimeChangedEffect {
            systemZoneId = ZoneId.systemDefault()
            timeRevision += 1
        }
    }
    val zoneId = fixedZoneId ?: systemZoneId

    val reminderResolver = remember(
        dependencies.plannedEntryRepository,
        dependencies.photoStore,
        dependencies.hasCamera,
        dependencies.clock
    ) {
        ReminderDestinationResolver(
            plannedEntryRepository = dependencies.plannedEntryRepository,
            hasPhotoStore = dependencies.photoStore != null && dependencies.hasCamera,
            clock = dependencies.clock
        )
    }

    val initialStartDestination: Any = remember {
        if (showOnboarding && openSyncRestoreTrigger == 0) OnboardingRoute(isReplay = false) else LogRoute
    }

    LaunchedEffect(openSyncRestoreTrigger) {
        if (openSyncRestoreTrigger > 0) {
            onOpenSyncRestoreConsumed()
            navController.navigate(SyncRecoveryPhraseRoute(SyncRecoveryPhraseMode.JOIN_OR_RESTORE)) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = initialStartDestination,
        modifier = modifier
    ) {
        composable<OnboardingRoute> { backStackEntry ->
            val route: OnboardingRoute = backStackEntry.toRoute()
            OnboardingDestination(
                route = route,
                dependencies = dependencies,
                onFinishToLog = {
                    navController.navigate(LogRoute) {
                        popUpTo<OnboardingRoute> { inclusive = true }
                    }
                },
                onFinishToFirstMeal = {
                    navController.navigate(LogRoute) {
                        popUpTo<OnboardingRoute> { inclusive = true }
                    }
                    if (dependencies.photoStore != null && dependencies.hasCamera) {
                        navController.navigate(
                            CaptureRoute(
                                itemType = ItemType.FOOD,
                                maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                                returnToEditor = false
                            )
                        )
                    } else {
                        navController.navigate(
                            EditorRoute(entryId = null, initialItemType = ItemType.FOOD)
                        )
                    }
                },
                onFinishToPlanMeal = {
                    navController.navigate(LogRoute) {
                        popUpTo<OnboardingRoute> { inclusive = true }
                    }
                    navController.navigate(PlanMealRoute())
                },
                onCloseReplay = { navController.popBackStack() }
            )
        }

        composable<LogRoute> {
            LogDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                timeRevision = timeRevision,
                handoffViewModel = handoffViewModel,
                onNavigateToCapture = { route -> navController.navigate(route) },
                onNavigateToEditor = { route -> navController.navigate(route) },
                onNavigateToPlanMeal = { route -> navController.navigate(route) },
                onNavigateToPlanNextWeek = { route -> navController.navigate(route) },
                onNavigateToMeals = {
                    navController.navigate(MealsRoute) {
                        popUpTo<LogRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                },
                onNavigateToShoppingList = {
                    navController.navigate(ShoppingListRoute) {
                        popUpTo<LogRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                },
                onNavigateToGoal = { goalId ->
                    navController.navigate(GoalEditorRoute(goalId = goalId))
                },
                onNavigateToSettings = {
                    navController.navigate(SettingsRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<PlanMealRoute> { backStackEntry ->
            PlanMealDestination(
                route = backStackEntry.toRoute(),
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onNavigateToPlanNextWeek = {
                    navController.navigate(PlanNextWeekRoute()) {
                        popUpTo<PlanMealRoute> { inclusive = true }
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<PlanNextWeekRoute> { backStackEntry ->
            PlanNextWeekDestination(
                route = backStackEntry.toRoute(),
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onNavigateToShoppingList = {
                    navController.navigate(ShoppingListRoute) {
                        popUpTo<PlanNextWeekRoute> { inclusive = true }
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<CaptureRoute> { backStackEntry ->
            CaptureDestination(
                route = backStackEntry.toRoute(),
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onReturnPhotosToEditor = { targetItemIndex, fileNames ->
                    navController.previousBackStackEntry?.savedStateHandle?.let { handle ->
                        CapturedPhotosNavResult.set(handle, targetItemIndex, fileNames)
                    }
                    navController.popBackStack()
                },
                onReplaceWithEditor = { editorRoute ->
                    navController.navigate(editorRoute) {
                        popUpTo<CaptureRoute> { inclusive = true }
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<EditorRoute> { backStackEntry ->
            EditorDestination(
                route = backStackEntry.toRoute(),
                savedStateHandle = backStackEntry.savedStateHandle,
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onNavigateToCapture = { route -> navController.navigate(route) },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SettingsRoute> {
            SettingsDestination(
                dependencies = dependencies,
                onOpenSignals = {
                    navController.navigate(SignalsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenGoals = {
                    navController.navigate(GoalsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenLocations = {
                    navController.navigate(LocationsSettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenFoodSuggestions = {
                    navController.navigate(FoodSuggestionsSettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenMealBalance = {
                    navController.navigate(MealBalanceSettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenMealNotifications = {
                    navController.navigate(MealNotificationsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenAiSettings = {
                    navController.navigate(AiSettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenDeviceSync = {
                    navController.navigate(SyncSettingsRoute) {
                        launchSingleTop = true
                    }
                },
                onOpenWelcomeGuide = {
                    navController.navigate(OnboardingRoute(isReplay = true)) {
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SignalsRoute> {
            SignalsDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                timeRevision = timeRevision,
                onOpenGoals = {
                    navController.navigate(GoalsRoute) {
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<GoalsRoute> {
            GoalsDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                timeRevision = timeRevision,
                handoffViewModel = handoffViewModel,
                onCreateGoal = {
                    navController.navigate(GoalEditorRoute())
                },
                onEditGoal = { goalId ->
                    navController.navigate(GoalEditorRoute(goalId = goalId))
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<GoalEditorRoute> { backStackEntry ->
            GoalEditorDestination(
                route = backStackEntry.toRoute(),
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<MealsRoute> {
            MealsDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                handoffViewModel = handoffViewModel,
                onNavigateToCapture = { route -> navController.navigate(route) },
                onNavigateToEditor = { route -> navController.navigate(route) },
                onNavigateToPlanMeal = { route -> navController.navigate(route) },
                onNavigateToLog = {
                    navController.popBackStack<LogRoute>(inclusive = false)
                },
                onNavigateToShoppingList = {
                    navController.navigate(ShoppingListRoute) {
                        popUpTo<LogRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                },
                onNavigateToSettings = {
                    navController.navigate(SettingsRoute) {
                        launchSingleTop = true
                    }
                }
            )
        }

        composable<ShoppingListRoute> {
            ShoppingListDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                timeRevision = timeRevision,
                onNavigateToPlanMeal = { navController.navigate(PlanMealRoute()) },
                onNavigateToPlanNextWeek = { navController.navigate(PlanNextWeekRoute()) },
                onNavigateToMeals = {
                    navController.navigate(MealsRoute) {
                        popUpTo<LogRoute> { inclusive = false }
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack<LogRoute>(inclusive = false) }
            )
        }

        composable<MealNotificationsRoute> {
            MealNotificationsDestination(
                dependencies = dependencies,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<AiSettingsRoute> {
            AiSettingsDestination(
                dependencies = dependencies,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<LocationsSettingsRoute> {
            LocationsSettingsDestination(
                dependencies = dependencies,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<FoodSuggestionsSettingsRoute> {
            FoodSuggestionsSettingsDestination(
                dependencies = dependencies,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<MealBalanceSettingsRoute> {
            MealBalanceSettingsDestination(
                dependencies = dependencies,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SyncSettingsRoute> {
            SyncSettingsDestination(
                dependencies = dependencies,
                zoneId = zoneId,
                onSetUpWebDav = {
                    navController.navigate(SyncSetupRoute(SyncSetupMode.CREATE)) {
                        launchSingleTop = true
                    }
                },
                onJoinExistingVault = {
                    navController.navigate(SyncSetupRoute(SyncSetupMode.JOIN)) {
                        launchSingleTop = true
                    }
                },
                onPairAnotherDevice = {
                    navController.navigate(SyncPairDeviceRoute(SyncPairMode.SHOW_QR)) {
                        launchSingleTop = true
                    }
                },
                onOpenRecoveryPhrase = {
                    navController.navigate(SyncRecoveryPhraseRoute(SyncRecoveryPhraseMode.VIEW_BACKUP)) {
                        launchSingleTop = true
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SyncSetupRoute> {
            SyncSetupDestination(
                dependencies = dependencies,
                onBackupRecoveryPhrase = {
                    navController.navigate(SyncRecoveryPhraseRoute(SyncRecoveryPhraseMode.VIEW_BACKUP)) {
                        launchSingleTop = true
                    }
                },
                onPairAnotherDevice = {
                    navController.navigate(SyncPairDeviceRoute(SyncPairMode.SHOW_QR)) {
                        launchSingleTop = true
                    }
                },
                onJoinWithRecoveryPhrase = {
                    navController.navigate(SyncRecoveryPhraseRoute(SyncRecoveryPhraseMode.JOIN_OR_RESTORE)) {
                        launchSingleTop = true
                    }
                },
                onJoinWithQrCode = {
                    navController.navigate(SyncPairDeviceRoute(SyncPairMode.SCAN_QR)) {
                        launchSingleTop = true
                    }
                },
                onDone = { navController.popBackStack() },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SyncPairDeviceRoute> { backStackEntry ->
            val pairRoute: SyncPairDeviceRoute = backStackEntry.toRoute()
            SyncPairDeviceDestination(
                route = pairRoute,
                dependencies = dependencies,
                onUseRecoveryPhraseInstead = {
                    val phraseMode = if (pairRoute.mode == SyncPairMode.SHOW_QR) {
                        SyncRecoveryPhraseMode.VIEW_BACKUP
                    } else {
                        SyncRecoveryPhraseMode.JOIN_OR_RESTORE
                    }
                    navController.navigate(SyncRecoveryPhraseRoute(phraseMode)) {
                        launchSingleTop = true
                    }
                },
                onJoined = {
                    navController.popBackStack<SyncSettingsRoute>(inclusive = false)
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }

        composable<SyncRecoveryPhraseRoute> { backStackEntry ->
            SyncRecoveryPhraseDestination(
                route = backStackEntry.toRoute(),
                dependencies = dependencies,
                onDone = { navController.popBackStack() },
                onRestored = {
                    val poppedToHub = navController.popBackStack<SyncSettingsRoute>(inclusive = false)
                    if (!poppedToHub) {
                        navController.navigate(LogRoute) {
                            popUpTo<LogRoute> { inclusive = true }
                        }
                    }
                },
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }

    LaunchedEffect(logFoodTrigger) {
        if (logFoodTrigger <= 0) return@LaunchedEffect
        val targetSlot = logFoodSlot
        if (targetSlot != null) {
            dependencies.signalEventCollector.record(
                SignalEventDraft.reminderTapped(MealReminderSlot.fromEntrySlot(targetSlot))
            )
        }
        if (!ReminderDestinationResolver.canOpenFrom(navController.currentBackStackEntry?.destination)) {
            onLogFoodTriggerConsumed()
            return@LaunchedEffect
        }

        val target = reminderResolver.resolve(slot = targetSlot, zoneId = zoneId)
        onLogFoodTriggerConsumed()
        if (!ReminderDestinationResolver.canOpenFrom(navController.currentBackStackEntry?.destination)) {
            return@LaunchedEffect
        }

        when (target) {
            is ReminderDestination.Capture -> navController.navigate(target.route) {
                popUpTo<LogRoute> { inclusive = false }
            }

            is ReminderDestination.Editor -> navController.navigate(target.route) {
                popUpTo<LogRoute> { inclusive = false }
            }
        }
    }
}
