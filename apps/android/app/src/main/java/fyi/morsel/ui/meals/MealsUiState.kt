package fyi.morsel.ui.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.meals.MealSummary
import fyi.morsel.data.meals.SavedMeal

enum class MealsFilter {
    ALL,
    FAVORITES,
    NAMED
}

data class PendingMealUndo(val token: Long, val deletedMeal: SavedMeal, val wasRemovedFromFavorites: Boolean)

enum class SavedMealSheetError {
    EMPTY_DESCRIPTION,
    NEED_NAME_OR_FAVORITE,
    SAVE_FAILED,
    DELETE_FAILED
}

data class SavedMealSheetDraft(
    val savedMealId: Long?,
    val name: String,
    val description: String,
    val isFavorite: Boolean,
    val defaultSlot: EntrySlot?,
    val defaultPreparation: Preparation?,
    val error: SavedMealSheetError? = null
) {
    val isExistingSavedMeal: Boolean
        get() = savedMealId != null
}

data class MealsUiState(
    val isLoading: Boolean = true,
    val loadError: Boolean = false,
    val selectedFilter: MealsFilter = MealsFilter.ALL,
    val searchQuery: String = "",
    val isSearchActive: Boolean = false,
    val totalMealCount: Int = 0,
    val favoritesCount: Int = 0,
    val namedCount: Int = 0,
    val favoriteSection: List<MealSummary> = emptyList(),
    val mostLoggedSection: List<MealSummary> = emptyList(),
    val flatResults: List<MealSummary> = emptyList(),
    val showBalanceHighlights: Boolean = true,
    val parsedBalancesByKey: Map<String, ParsedItemBalance> = emptyMap(),
    val activeShoppingListUncheckedCount: Int = 0,
    val sheetDraft: SavedMealSheetDraft? = null,
    val isSavingSheet: Boolean = false,
    val pendingUndo: PendingMealUndo? = null
) {
    val isShowingSections: Boolean
        get() = selectedFilter == MealsFilter.ALL && !isSearchActive && searchQuery.isBlank()

    val hasVisibleMeals: Boolean
        get() = if (isShowingSections) {
            favoriteSection.isNotEmpty() || mostLoggedSection.isNotEmpty()
        } else {
            flatResults.isNotEmpty()
        }
}
