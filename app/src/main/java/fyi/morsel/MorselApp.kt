package fyi.morsel

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.os.bundleOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import fyi.morsel.data.Meal
import fyi.morsel.data.MealPhoto
import fyi.morsel.data.MealRepository
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.ui.capture.CaptureScreen
import fyi.morsel.ui.capture.CaptureViewModel
import fyi.morsel.ui.common.SystemTimeChangedEffect
import fyi.morsel.ui.editor.EditorEvent
import fyi.morsel.ui.editor.EditorScreen
import fyi.morsel.ui.editor.EditorViewModel
import fyi.morsel.ui.log.LogScreen
import fyi.morsel.ui.log.LogViewModel
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.Serializable

@Serializable
data object LogRoute

@Serializable
data class CaptureRoute(val maxPhotos: Int = MealRepository.MAX_PHOTOS_PER_MEAL, val returnToEditor: Boolean = false)

@Serializable
data class EditorRoute(val mealId: Long? = null, val initialPhotoFileNames: List<String> = emptyList())

private const val CAPTURED_PHOTOS_RESULT_KEY = "captured_photos_result"

/** Saves the editor → log undo handoff so a configuration change can't drop it before it is consumed. */
private val DeletedMealSaver = Saver<Meal?, Bundle>(
    save = { meal ->
        meal?.let {
            bundleOf(
                "id" to it.id,
                "description" to it.description,
                "eatenAt" to it.eatenAt.toEpochMilli(),
                "createdAt" to it.createdAt.toEpochMilli(),
                "updatedAt" to it.updatedAt.toEpochMilli(),
                "photoIds" to it.photos.map(MealPhoto::id).toLongArray(),
                "photoFileNames" to ArrayList(it.photos.map(MealPhoto::fileName)),
                "photoPositions" to it.photos.map(MealPhoto::position).toIntArray(),
                "photoCreatedAts" to it.photos.map { photo -> photo.createdAt.toEpochMilli() }.toLongArray()
            )
        }
    },
    restore = { bundle ->
        val mealId = bundle.getLong("id")
        val photoIds = bundle.getLongArray("photoIds") ?: LongArray(0)
        val fileNames = bundle.getStringArrayList("photoFileNames").orEmpty()
        val positions = bundle.getIntArray("photoPositions") ?: IntArray(0)
        val photoCreatedAts = bundle.getLongArray("photoCreatedAts") ?: LongArray(0)
        Meal(
            id = mealId,
            description = bundle.getString("description").orEmpty(),
            eatenAt = Instant.ofEpochMilli(bundle.getLong("eatenAt")),
            createdAt = Instant.ofEpochMilli(bundle.getLong("createdAt")),
            updatedAt = Instant.ofEpochMilli(bundle.getLong("updatedAt")),
            photos = photoIds.indices.map { index ->
                MealPhoto(
                    id = photoIds[index],
                    mealId = mealId,
                    fileName = fileNames[index],
                    position = positions[index],
                    createdAt = Instant.ofEpochMilli(photoCreatedAts[index])
                )
            }
        )
    }
)

@Composable
fun MorselApp(
    mealRepository: MealRepository,
    modifier: Modifier = Modifier,
    photoStore: PhotoStore? = null,
    imageLoader: ImageLoader? = null,
    clock: Clock = Clock.systemUTC(),
    // Null follows the device time zone, including changes while the app is running.
    fixedZoneId: ZoneId? = null
) {
    val navController = rememberNavController()
    var pendingDeletedMeal by rememberSaveable(stateSaver = DeletedMealSaver) { mutableStateOf<Meal?>(null) }

    var systemZoneId by remember { mutableStateOf(ZoneId.systemDefault()) }
    var timeRevision by remember { mutableIntStateOf(0) }
    if (fixedZoneId == null) {
        SystemTimeChangedEffect {
            systemZoneId = ZoneId.systemDefault()
            timeRevision += 1
        }
    }
    val zoneId = fixedZoneId ?: systemZoneId

    NavHost(
        navController = navController,
        startDestination = LogRoute,
        modifier = modifier
    ) {
        composable<LogRoute> {
            val viewModel: LogViewModel = viewModel(
                factory = LogViewModel.factory(
                    mealRepository = mealRepository,
                    clock = clock,
                    zoneId = zoneId,
                    onFinalizeDelete = { deletedMeal ->
                        photoStore?.deletePhotos(deletedMeal.photos.map { it.fileName })
                    }
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            LaunchedEffect(viewModel, zoneId, timeRevision) {
                viewModel.onTimeChanged(zoneId)
            }

            LaunchedEffect(pendingDeletedMeal) {
                val deleted = pendingDeletedMeal ?: return@LaunchedEffect
                pendingDeletedMeal = null
                viewModel.onMealDeletedExternally(deleted)
            }

            LogScreen(
                uiState = uiState,
                zoneId = zoneId,
                imageLoader = imageLoader,
                onAddMeal = {
                    if (photoStore != null) {
                        navController.navigate(
                            CaptureRoute(
                                maxPhotos = MealRepository.MAX_PHOTOS_PER_MEAL,
                                returnToEditor = false
                            )
                        )
                    } else {
                        navController.navigate(EditorRoute(mealId = null))
                    }
                },
                onMealClick = { mealId -> navController.navigate(EditorRoute(mealId = mealId)) },
                onDeleteMeal = viewModel::deleteMeal,
                onUndoDelete = viewModel::undoDelete,
                onDismissUndo = viewModel::dismissUndo
            )
        }

        composable<CaptureRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<CaptureRoute>()
            val store = photoStore
            if (store == null) {
                LaunchedEffect(Unit) { navController.popBackStack() }
                return@composable
            }

            val viewModel: CaptureViewModel = viewModel(
                factory = CaptureViewModel.factory(
                    photoStore = store,
                    maxPhotos = route.maxPhotos
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            CaptureScreen(
                uiState = uiState,
                imageLoader = imageLoader,
                returnToEditor = route.returnToEditor,
                onCaptureStarted = viewModel::onCaptureStarted,
                onCapturedJpeg = viewModel::importCapturedJpeg,
                onCaptureFailed = viewModel::onCaptureFailed,
                onImportUris = { uris ->
                    viewModel.importFromPicker(uris)
                },
                onRemovePhoto = viewModel::removePhoto,
                onSkip = {
                    viewModel.discardCapturedPhotos()
                    navController.navigate(EditorRoute(mealId = null)) {
                        popUpTo<CaptureRoute> { inclusive = true }
                    }
                },
                onNext = { fileNames ->
                    if (route.returnToEditor) {
                        navController.previousBackStackEntry
                            ?.savedStateHandle
                            ?.set(CAPTURED_PHOTOS_RESULT_KEY, ArrayList(fileNames))
                        navController.popBackStack()
                    } else {
                        navController.navigate(
                            EditorRoute(mealId = null, initialPhotoFileNames = fileNames)
                        ) {
                            popUpTo<CaptureRoute> { inclusive = true }
                        }
                    }
                },
                onCancel = {
                    viewModel.discardCapturedPhotos()
                    navController.popBackStack()
                }
            )
        }

        composable<EditorRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<EditorRoute>()
            val viewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.factory(
                    mealId = route.mealId,
                    mealRepository = mealRepository,
                    photoStore = photoStore,
                    initialPhotoFileNames = route.initialPhotoFileNames,
                    clock = clock
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            val returnedPhotosFlow = remember(backStackEntry) {
                backStackEntry.savedStateHandle.getStateFlow<ArrayList<String>?>(
                    CAPTURED_PHOTOS_RESULT_KEY,
                    null
                )
            }
            val returnedPhotos by returnedPhotosFlow.collectAsStateWithLifecycle()
            LaunchedEffect(returnedPhotos) {
                val added = returnedPhotos ?: return@LaunchedEffect
                backStackEntry.savedStateHandle[CAPTURED_PHOTOS_RESULT_KEY] = null
                viewModel.onPhotosAdded(added)
            }

            LaunchedEffect(viewModel) {
                viewModel.events.collect { event ->
                    when (event) {
                        EditorEvent.Saved,
                        EditorEvent.NotFound -> navController.popBackStack()

                        is EditorEvent.Deleted -> {
                            pendingDeletedMeal = event.meal
                            navController.popBackStack()
                        }
                    }
                }
            }

            EditorScreen(
                uiState = uiState,
                clock = clock,
                zoneId = zoneId,
                imageLoader = imageLoader,
                canAddFromCamera = photoStore != null,
                onDescriptionChange = viewModel::onDescriptionChange,
                onEatenAtChange = viewModel::onEatenAtChange,
                onAddFromCamera = { remainingSlots ->
                    navController.navigate(
                        CaptureRoute(maxPhotos = remainingSlots, returnToEditor = true)
                    )
                },
                onAddFromGallery = { uris ->
                    viewModel.importPhotosFromPicker(uris)
                },
                onRemovePhoto = viewModel::onRemovePhoto,
                onSave = viewModel::save,
                onDelete = viewModel::delete,
                onDiscardAndNavigateBack = {
                    viewModel.discardUnsavedPhotos()
                    navController.popBackStack()
                }
            )
        }
    }
}
