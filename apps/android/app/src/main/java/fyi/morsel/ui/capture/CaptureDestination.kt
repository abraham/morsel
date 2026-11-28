package fyi.morsel.ui.capture

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import fyi.morsel.AppDependencies
import fyi.morsel.data.signals.SignalEntrySource
import fyi.morsel.navigation.CaptureRoute
import fyi.morsel.navigation.EditorRoute
import fyi.morsel.navigation.LogHandoffViewModel
import fyi.morsel.navigation.PendingPlanHandoff
import java.time.ZoneId

@Composable
internal fun CaptureDestination(
    route: CaptureRoute,
    dependencies: AppDependencies,
    zoneId: ZoneId,
    handoffViewModel: LogHandoffViewModel,
    onReturnPhotosToEditor: (targetItemIndex: Int, fileNames: List<String>) -> Unit,
    onReplaceWithEditor: (EditorRoute) -> Unit,
    onNavigateBack: () -> Unit
) {
    val store = dependencies.photoStore
    if (store == null) {
        LaunchedEffect(Unit) { onNavigateBack() }
        return
    }

    val viewModel: CaptureViewModel = viewModel(
        factory = CaptureViewModel.factory(
            photoStore = store,
            maxPhotos = route.maxPhotos,
            plannedEntryId = route.plannedEntryId,
            returnToEditor = route.returnToEditor,
            plannedEntryRepository = dependencies.plannedEntryRepository,
            zoneId = zoneId,
            entrySource = route.entrySource,
            signalEventCollector = dependencies.signalEventCollector
        )
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is CaptureEvent.PlannedEntryLogged -> {
                    handoffViewModel.setPendingPlan(
                        PendingPlanHandoff.LoggedPlannedEntry(plannedEntryId = event.plannedEntryId)
                    )
                    onNavigateBack()
                }
            }
        }
    }

    CaptureScreen(
        uiState = uiState,
        imageLoader = dependencies.imageLoader,
        returnToEditor = route.returnToEditor,
        itemType = route.itemType,
        onLogPlannedNow = viewModel::logPlannedEntryNow,
        onCaptureStarted = viewModel::onCaptureStarted,
        onCapturedJpeg = viewModel::importCapturedJpeg,
        onCaptureFailed = viewModel::onCaptureFailed,
        onImportUris = viewModel::importFromPicker,
        onRemovePhoto = viewModel::removePhoto,
        onSkip = {
            viewModel.discardCapturedPhotos()
            val skippedSource = if (route.entrySource == SignalEntrySource.NOTIFICATION_DEEP_LINK) {
                SignalEntrySource.NOTIFICATION_DEEP_LINK
            } else {
                SignalEntrySource.TEXT_FIRST
            }
            onReplaceWithEditor(
                EditorRoute(
                    entryId = null,
                    initialItemType = route.itemType,
                    initialSlot = route.initialSlot,
                    plannedEntryId = route.plannedEntryId,
                    entrySource = skippedSource
                )
            )
        },
        onNext = { fileNames ->
            if (route.returnToEditor) {
                onReturnPhotosToEditor(route.targetItemIndex, fileNames)
            } else {
                onReplaceWithEditor(
                    EditorRoute(
                        entryId = null,
                        initialItemType = route.itemType,
                        initialSlot = route.initialSlot,
                        plannedEntryId = route.plannedEntryId,
                        initialPhotoFileNames = fileNames,
                        entrySource = route.entrySource
                    )
                )
            }
        },
        onCancel = {
            viewModel.discardCapturedPhotos()
            onNavigateBack()
        }
    )
}
