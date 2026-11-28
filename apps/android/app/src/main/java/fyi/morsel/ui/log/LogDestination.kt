package fyi.morsel.ui.log

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalLocale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.EntryRepository
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.sync.SinglePhotoDownloadResult
import fyi.morsel.navigation.CaptureRoute
import fyi.morsel.navigation.EditorRoute
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingPlanHandoff
import fyi.morsel.navigation.PlanMealRoute
import fyi.morsel.navigation.PlanNextWeekRoute
import fyi.morsel.ui.common.PendingPhotoUiStatus
import java.time.ZoneId
import kotlinx.coroutines.launch

@Composable
internal fun LogDestination(
    dependencies: AppDependencies,
    zoneId: ZoneId,
    timeRevision: Int,
    handoffViewModel: LogHandoffViewModel,
    onNavigateToCapture: (CaptureRoute) -> Unit,
    onNavigateToEditor: (EditorRoute) -> Unit,
    onNavigateToPlanMeal: (PlanMealRoute) -> Unit,
    onNavigateToPlanNextWeek: (PlanNextWeekRoute) -> Unit,
    onNavigateToMeals: () -> Unit,
    onNavigateToShoppingList: () -> Unit,
    onNavigateToGoal: (Long) -> Unit,
    onNavigateToSettings: () -> Unit
) {
    val locale = LocalLocale.current.platformLocale
    val coroutineScope = rememberCoroutineScope()
    val pendingPhotoStates = remember { mutableStateMapOf<String, PendingPhotoUiStatus>() }
    val viewModel: LogViewModel = viewModel(
        factory = LogViewModel.factory(
            entryRepository = dependencies.entryRepository,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            shoppingListRepository = dependencies.shoppingListRepository,
            goalRepository = dependencies.goalRepository,
            mealReminderStore = dependencies.mealReminderStore,
            mealBalanceEngine = dependencies.mealBalanceEngine,
            mealBalancePreferencesStore = dependencies.mealBalancePreferencesStore,
            mealBalanceOverrideRepository = dependencies.mealBalanceOverrideRepository,
            mealBalanceAiParser = dependencies.mealBalanceAiParser,
            clock = dependencies.clock,
            zoneId = zoneId,
            locale = locale,
            signalEventCollector = dependencies.signalEventCollector,
            onFinalizeDelete = { deletedEntry ->
                dependencies.photoStore?.deletePhotos(deletedEntry.allPhotoFileNames)
            }
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val pendingDeletedEntry by handoffViewModel.pendingDeletedEntry.collectAsStateWithLifecycle()
    val pendingPlanHandoff by handoffViewModel.pendingPlanHandoff.collectAsStateWithLifecycle()
    val pendingDeletedGoal by handoffViewModel.pendingDeletedGoal.collectAsStateWithLifecycle()

    SideEffect(viewModel, zoneId, locale, timeRevision) {
        viewModel.onTimeChanged(zoneId = zoneId, locale = locale)
    }

    SideEffect(pendingDeletedEntry) {
        if (pendingDeletedEntry == null) return@SideEffect
        val deleted = handoffViewModel.consumeDelete() ?: return@SideEffect
        viewModel.onEntryDeletedExternally(deleted)
    }

    SideEffect(pendingPlanHandoff) {
        if (pendingPlanHandoff == null) return@SideEffect
        when (val handoff = handoffViewModel.consumePlan()) {
            is PendingPlanHandoff.BatchCreated -> viewModel.onPlanBatchCreated(handoff.batchId, handoff.count)

            is PendingPlanHandoff.LoggedPlannedEntry ->
                viewModel.onPlannedEntryLoggedExternally(handoff.plannedEntryId)

            is PendingPlanHandoff.DeletedPlannedEntry ->
                viewModel.onPlannedEntryDeletedExternally(handoff.entry)

            is PendingPlanHandoff.WeekPlanReplaced ->
                viewModel.onWeekPlanReplaced(
                    batchId = handoff.batchId,
                    savedCount = handoff.savedCount,
                    previousPlans = handoff.previousPlans
                )

            null -> Unit
        }
    }

    SideEffect(pendingDeletedGoal) {
        if (pendingDeletedGoal == null) return@SideEffect
        val deleted = handoffViewModel.consumeDeletedGoal() ?: return@SideEffect
        viewModel.onGoalDeletedExternally(deleted)
    }

    LogScreen(
        uiState = uiState,
        zoneId = zoneId,
        imageLoader = dependencies.imageLoader,
        callbacks = LogCallbacks(
            onAddFood = {
                if (dependencies.photoStore != null && dependencies.hasCamera) {
                    onNavigateToCapture(
                        CaptureRoute(
                            itemType = ItemType.FOOD,
                            maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                            returnToEditor = false
                        )
                    )
                } else {
                    onNavigateToEditor(EditorRoute(entryId = null, initialItemType = ItemType.FOOD))
                }
            },
            onAddDrink = {
                onNavigateToEditor(EditorRoute(entryId = null, initialItemType = ItemType.DRINK))
            },
            onFilterChange = viewModel::onFilterChange,
            onZoomLevelChange = { level, focalDate, focalFraction ->
                viewModel.onZoomLevelChange(level = level, focalDate = focalDate, focalFraction = focalFraction)
            },
            onAnchorDateChange = viewModel::onAnchorDateChange,
            onOpenDateInDayView = viewModel::onOpenDateInDayView,
            onJumpToToday = viewModel::onJumpToToday,
            onOpenSettings = onNavigateToSettings,
            onEntryClick = { entryId -> onNavigateToEditor(EditorRoute(entryId = entryId)) },
            onAddItemToEntry = { entryId ->
                onNavigateToEditor(EditorRoute(entryId = entryId, startWithNewItem = true))
            },
            onDeleteEntry = viewModel::deleteEntry,
            pendingPhotoStates = pendingPhotoStates.toMap(),
            onDownloadPendingPhoto = dependencies.syncEngine?.let { engine ->
                { photoUuid ->
                    pendingPhotoStates[photoUuid] = PendingPhotoUiStatus.DOWNLOADING
                    coroutineScope.launch {
                        when (engine.downloadPhotoNow(photoUuid)) {
                            is SinglePhotoDownloadResult.Downloaded,
                            is SinglePhotoDownloadResult.AlreadyPresent,
                            SinglePhotoDownloadResult.NotFoundLocally -> pendingPhotoStates.remove(photoUuid)

                            SinglePhotoDownloadResult.Unavailable ->
                                pendingPhotoStates[photoUuid] = PendingPhotoUiStatus.UNAVAILABLE

                            is SinglePhotoDownloadResult.TransientError,
                            is SinglePhotoDownloadResult.IntegrityError -> pendingPhotoStates.remove(photoUuid)
                        }
                    }
                }
            },
            onUndoDelete = viewModel::undoDelete,
            onDismissUndo = viewModel::dismissUndo,
            onPlanMeal = if (dependencies.plannedEntryRepository != null) {
                { onNavigateToPlanMeal(PlanMealRoute()) }
            } else {
                null
            },
            onPlanNextWeek = if (dependencies.plannedEntryRepository != null) {
                { onNavigateToPlanNextWeek(PlanNextWeekRoute()) }
            } else {
                null
            },
            onPlanWeek = if (dependencies.plannedEntryRepository != null) {
                { weekStart -> onNavigateToPlanNextWeek(PlanNextWeekRoute(targetWeekStartIso = weekStart.toString())) }
            } else {
                null
            },
            onOpenMeals = if (dependencies.savedMealRepository != null) onNavigateToMeals else null,
            onOpenShoppingList = if (dependencies.plannedEntryRepository != null &&
                dependencies.shoppingListRepository != null
            ) {
                onNavigateToShoppingList
            } else {
                null
            },
            onOpenGoal = if (dependencies.goalRepository != null) onNavigateToGoal else null,
            onPlanMealForDate = if (dependencies.plannedEntryRepository != null) {
                { date -> onNavigateToPlanMeal(PlanMealRoute(initialDateIso = date.toString())) }
            } else {
                null
            },
            onLogPlannedEntry = viewModel::logPlannedEntry,
            onLogPlannedWithPhoto = { plan: PlannedEntry ->
                val primaryType = plan.items.firstOrNull()?.type ?: ItemType.FOOD
                if (dependencies.photoStore != null && dependencies.hasCamera) {
                    onNavigateToCapture(
                        CaptureRoute(
                            itemType = primaryType,
                            initialSlot = plan.slot,
                            plannedEntryId = plan.id,
                            maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM,
                            returnToEditor = false
                        )
                    )
                } else {
                    onNavigateToEditor(
                        EditorRoute(
                            entryId = null,
                            initialItemType = primaryType,
                            initialSlot = plan.slot,
                            plannedEntryId = plan.id
                        )
                    )
                }
            },
            onEditPlannedEntry = { plannedId ->
                onNavigateToPlanMeal(PlanMealRoute(plannedEntryId = plannedId))
            },
            onSkipPlannedEntry = viewModel::skipPlannedEntry,
            onDeletePlannedEntry = viewModel::deletePlannedEntry,
            onUndoPlanAction = viewModel::undoPlanAction,
            onDismissPlanUndo = viewModel::dismissPlanUndo,
            onUndoGoalDelete = viewModel::undoGoalDelete,
            onDismissGoalUndo = viewModel::dismissGoalUndo,
            onApplyBalanceSpanOverride = viewModel::applyBalanceSpanOverride,
            onResetBalanceItemOverride = viewModel::resetBalanceItemOverride,
            onAnalyzeSlotBalanceWithGemma = viewModel::analyzeSlotBalanceWithGemma,
            onCancelGemmaBalanceAnalysis = viewModel::cancelGemmaBalanceAnalysis,
            onClearGemmaBalanceError = viewModel::clearGemmaBalanceError
        )
    )
}
