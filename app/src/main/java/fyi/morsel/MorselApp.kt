package fyi.morsel

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import fyi.morsel.data.Meal
import fyi.morsel.data.MealRepository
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
data class EditorRoute(val mealId: Long? = null)

@Composable
fun MorselApp(
    mealRepository: MealRepository,
    modifier: Modifier = Modifier,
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
                    zoneId = zoneId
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
                onAddMeal = { navController.navigate(EditorRoute(mealId = null)) },
                onMealClick = { mealId -> navController.navigate(EditorRoute(mealId = mealId)) },
                onDeleteMeal = viewModel::deleteMeal,
                onUndoDelete = viewModel::undoDelete,
                onDismissUndo = viewModel::dismissUndo
            )
        }

        composable<EditorRoute> { backStackEntry ->
            val route = backStackEntry.toRoute<EditorRoute>()
            val viewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.factory(
                    mealId = route.mealId,
                    mealRepository = mealRepository,
                    clock = clock
                )
            )
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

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
                onDescriptionChange = viewModel::onDescriptionChange,
                onEatenAtChange = viewModel::onEatenAtChange,
                onSave = viewModel::save,
                onDelete = viewModel::delete,
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
