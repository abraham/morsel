package fyi.morsel.ui.meals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.balance.InMemoryMealBalancePreferencesStore
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.meals.FavoriteToggleResult
import fyi.morsel.data.meals.MealFrequencyAggregator
import fyi.morsel.data.meals.MealSummary
import fyi.morsel.data.meals.SavedMealRepository
import fyi.morsel.data.meals.SavedMealSaveResult
import fyi.morsel.data.shopping.ShoppingListRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MealsViewModel(
    private val savedMealRepository: SavedMealRepository,
    private val shoppingListRepository: ShoppingListRepository? = null,
    private val mealBalanceEngine: MealBalanceEngine? = null,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {
    private val filterFlow = MutableStateFlow(MealsFilter.ALL)
    private val searchQueryFlow = MutableStateFlow("")
    private val isSearchActiveFlow = MutableStateFlow(false)
    private val sheetDraftFlow = MutableStateFlow<SavedMealSheetDraft?>(null)
    private val isSavingSheetFlow = MutableStateFlow(false)
    private val pendingUndoFlow = MutableStateFlow<PendingMealUndo?>(null)

    private val _uiState = MutableStateFlow(MealsUiState())
    val uiState: StateFlow<MealsUiState> = _uiState.asStateFlow()

    private var nextUndoToken = 1L

    init {
        viewModelScope.launch {
            mealBalancePreferencesStore.getPreferences()
            mealBalanceEngine?.warmUp()
        }

        val shoppingCountFlow = shoppingListRepository?.observeUncheckedCount() ?: flowOf(0)
        val parserFlow = mealBalanceEngine?.parser ?: flowOf(null)

        val coreFlow = combine(
            savedMealRepository.observeMealSummaries(),
            filterFlow,
            searchQueryFlow,
            isSearchActiveFlow,
            mealBalancePreferencesStore.preferences
        ) { summaries, filter, query, searchActive, balancePrefs ->
            CoreProjectionInput(summaries, filter, query, searchActive, balancePrefs.highlightsEnabled)
        }.combine(
            combine(shoppingCountFlow, parserFlow) { count, parser ->
                count to parser
            }
        ) { core, (shoppingCount, parser) ->
            projectMealsState(core, shoppingCount, parser)
        }.flowOn(computationDispatcher)

        viewModelScope.launch {
            combine(
                coreFlow,
                sheetDraftFlow,
                isSavingSheetFlow,
                pendingUndoFlow
            ) { projected, draft, saving, undo ->
                projected.copy(
                    sheetDraft = draft,
                    isSavingSheet = saving,
                    pendingUndo = undo
                )
            }.collect { state ->
                _uiState.value = state
            }
        }
    }

    fun onFilterChange(filter: MealsFilter) {
        filterFlow.value = filter
    }

    fun onOpenSearch() {
        isSearchActiveFlow.value = true
    }

    fun onCloseSearch() {
        isSearchActiveFlow.value = false
        searchQueryFlow.value = ""
    }

    fun onSearchQueryChange(query: String) {
        searchQueryFlow.value = query
    }

    fun onClearSearch() {
        searchQueryFlow.value = ""
    }

    fun onToggleFavorite(summary: MealSummary) {
        viewModelScope.launch {
            try {
                when (
                    val result = savedMealRepository.toggleFavorite(
                        description = summary.description,
                        savedMealId = summary.savedMeal?.id,
                        preferredSlot = summary.effectiveSlot
                    )
                ) {
                    is FavoriteToggleResult.Updated -> Unit

                    is FavoriteToggleResult.Removed -> {
                        pendingUndoFlow.value = PendingMealUndo(
                            token = nextUndoToken++,
                            deletedMeal = result.previousMeal,
                            wasRemovedFromFavorites = true
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep UI responsive; repository rejects only blank descriptions.
            }
        }
    }

    fun onOpenSheet(summary: MealSummary) {
        sheetDraftFlow.value = SavedMealSheetDraft(
            savedMealId = summary.savedMeal?.id,
            name = summary.customName.orEmpty(),
            description = summary.description,
            isFavorite = summary.isFavorite,
            defaultSlot = summary.effectiveSlot,
            defaultPreparation = summary.defaultPreparation
        )
    }

    fun onDismissSheet() {
        if (!isSavingSheetFlow.value) {
            sheetDraftFlow.value = null
        }
    }

    fun onSheetNameChange(name: String) {
        sheetDraftFlow.update { draft ->
            draft?.copy(name = name.take(SavedMealRepository.MAX_NAME_LENGTH), error = null)
        }
    }

    fun onSheetDescriptionChange(description: String) {
        sheetDraftFlow.update { draft ->
            draft?.copy(description = description, error = null)
        }
    }

    fun onSheetFavoriteChange(isFavorite: Boolean) {
        sheetDraftFlow.update { draft ->
            draft?.copy(isFavorite = isFavorite, error = null)
        }
    }

    fun onSheetSlotChange(slot: EntrySlot?) {
        sheetDraftFlow.update { draft ->
            draft?.copy(defaultSlot = slot)
        }
    }

    fun onSheetPreparationChange(preparation: Preparation?) {
        sheetDraftFlow.update { draft ->
            draft?.copy(defaultPreparation = preparation)
        }
    }

    fun onSaveSheet() {
        val draft = sheetDraftFlow.value ?: return
        val trimmedDesc = draft.description.trim()
        if (trimmedDesc.isEmpty()) {
            sheetDraftFlow.value = draft.copy(error = SavedMealSheetError.EMPTY_DESCRIPTION)
            return
        }
        val hasName = draft.name.trim().isNotEmpty()
        if (!draft.isExistingSavedMeal && !draft.isFavorite && !hasName) {
            sheetDraftFlow.value = draft.copy(error = SavedMealSheetError.NEED_NAME_OR_FAVORITE)
            return
        }

        isSavingSheetFlow.value = true
        viewModelScope.launch {
            try {
                when (
                    val result = savedMealRepository.saveMeal(
                        mealId = draft.savedMealId,
                        name = draft.name,
                        description = trimmedDesc,
                        isFavorite = draft.isFavorite,
                        defaultSlot = draft.defaultSlot,
                        defaultPreparation = draft.defaultPreparation
                    )
                ) {
                    is SavedMealSaveResult.Saved -> {
                        sheetDraftFlow.value = null
                    }

                    is SavedMealSaveResult.Removed -> {
                        sheetDraftFlow.value = null
                        result.previousMeal?.let { deleted ->
                            pendingUndoFlow.value = PendingMealUndo(
                                token = nextUndoToken++,
                                deletedMeal = deleted,
                                wasRemovedFromFavorites = false
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                sheetDraftFlow.value = draft.copy(error = SavedMealSheetError.EMPTY_DESCRIPTION)
            } finally {
                isSavingSheetFlow.value = false
            }
        }
    }

    fun onRemoveSavedMeal() {
        val mealId = sheetDraftFlow.value?.savedMealId ?: return
        isSavingSheetFlow.value = true
        viewModelScope.launch {
            try {
                val removed = savedMealRepository.deleteSavedMealReturning(mealId)
                sheetDraftFlow.value = null
                if (removed != null) {
                    pendingUndoFlow.value = PendingMealUndo(
                        token = nextUndoToken++,
                        deletedMeal = removed,
                        wasRemovedFromFavorites = false
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                isSavingSheetFlow.value = false
            }
        }
    }

    fun onUndoDelete() {
        val undo = pendingUndoFlow.value ?: return
        pendingUndoFlow.value = null
        viewModelScope.launch {
            try {
                savedMealRepository.restoreSavedMeal(undo.deletedMeal)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort undo.
            }
        }
    }

    fun onDismissUndo(token: Long) {
        pendingUndoFlow.update { current -> if (current?.token == token) null else current }
    }

    private fun projectMealsState(
        input: CoreProjectionInput,
        shoppingCount: Int,
        balanceParser: fyi.morsel.data.balance.MealBalanceParser?
    ): MealsUiState {
        val all = input.summaries
        val favoritesCount = all.count { it.isFavorite }
        val namedCount = all.count { it.isNamed }

        val filteredByTab = when (input.filter) {
            MealsFilter.ALL -> all
            MealsFilter.FAVORITES -> all.filter { it.isFavorite }
            MealsFilter.NAMED -> all.filter { it.isNamed }
        }
        val queryFiltered = MealFrequencyAggregator.filterByQuery(filteredByTab, input.query)

        val useSections = input.filter == MealsFilter.ALL && !input.searchActive && input.query.isBlank()
        val favoriteSection = if (useSections) queryFiltered.filter { it.isFavorite } else emptyList()
        val mostLoggedSection = if (useSections) queryFiltered.filterNot { it.isFavorite } else emptyList()
        val flatResults = if (useSections) emptyList() else queryFiltered

        val parsedBalances = if (input.balanceEnabled && balanceParser != null) {
            val map = HashMap<String, ParsedItemBalance>(queryFiltered.size)
            for (summary in queryFiltered) {
                map[summary.normalizedKey] = balanceParser.parseItem(
                    description = summary.description,
                    itemType = ItemType.FOOD
                )
            }
            map
        } else {
            emptyMap()
        }

        return MealsUiState(
            isLoading = false,
            selectedFilter = input.filter,
            searchQuery = input.query,
            isSearchActive = input.searchActive,
            totalMealCount = all.size,
            favoritesCount = favoritesCount,
            namedCount = namedCount,
            favoriteSection = favoriteSection,
            mostLoggedSection = mostLoggedSection,
            flatResults = flatResults,
            showBalanceHighlights = input.balanceEnabled,
            parsedBalancesByKey = parsedBalances,
            activeShoppingListUncheckedCount = shoppingCount
        )
    }

    private data class CoreProjectionInput(
        val summaries: List<MealSummary>,
        val filter: MealsFilter,
        val query: String,
        val searchActive: Boolean,
        val balanceEnabled: Boolean
    )

    companion object {
        fun factory(
            savedMealRepository: SavedMealRepository,
            shoppingListRepository: ShoppingListRepository? = null,
            mealBalanceEngine: MealBalanceEngine? = null,
            mealBalancePreferencesStore: MealBalancePreferencesStore = InMemoryMealBalancePreferencesStore(),
            computationDispatcher: CoroutineDispatcher = Dispatchers.Default
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                MealsViewModel(
                    savedMealRepository = savedMealRepository,
                    shoppingListRepository = shoppingListRepository,
                    mealBalanceEngine = mealBalanceEngine,
                    mealBalancePreferencesStore = mealBalancePreferencesStore,
                    computationDispatcher = computationDispatcher
                )
            }
        }
    }
}
