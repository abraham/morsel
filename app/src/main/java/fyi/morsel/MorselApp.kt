package fyi.morsel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.ImageLoader
import fyi.morsel.data.Meal
import fyi.morsel.data.MealRepository
import fyi.morsel.data.photo.PhotoStore
import fyi.morsel.ui.capture.CaptureScreen
import fyi.morsel.ui.capture.CaptureViewModel
import fyi.morsel.ui.editor.EditorEvent
import fyi.morsel.ui.editor.EditorScreen
import fyi.morsel.ui.editor.EditorViewModel
import fyi.morsel.ui.log.LogScreen
import fyi.morsel.ui.log.LogViewModel
import java.time.Clock
import java.time.ZoneId
import kotlinx.serialization.Serializable

@Serializable
data object LogRoute

@Serializable
data class CaptureRoute(val maxPhotos: Int = MealRepository.MAX_PHOTOS_PER_MEAL, val returnToEditor: Boolean = false)

@Serializable
data class EditorRoute(val mealId: Long? = null, val initialPhotoFileNames: List<String> = emptyList())

private const val CAPTURED_PHOTOS_RESULT_KEY = "captured_photos_result"

@Composable
fun MorselApp(
    mealRepository: MealRepository,
    modifier: Modifier = Modifier,
    photoStore: PhotoStore? = null,
    imageLoader: ImageLoader? = null,
    clock: Clock = Clock.systemUTC(),
    zoneId: ZoneId = ZoneId.systemDefault()
) {
    val navController = rememberNavController()
    var pendingDeletedMeal by remember { mutableStateOf<Meal?>(null) }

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

            val context = LocalContext.current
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
                onCapturedJpeg = viewModel::importCapturedJpeg,
                onImportUris = { uris ->
                    viewModel.importFromPicker(context.contentResolver, uris)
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
            val context = LocalContext.current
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
                    viewModel.importPhotosFromPicker(context.contentResolver, uris)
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
