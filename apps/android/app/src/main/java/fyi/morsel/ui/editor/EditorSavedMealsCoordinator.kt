package fyi.morsel.ui.editor

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.Preparation
import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.StoredMealBalanceOverrides
import fyi.morsel.data.meals.SavedMealQuickPickRanker
import fyi.morsel.data.meals.SavedMealRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Coordinates reactive assist streams for [EditorViewModel]: saved-meal quick picks, initial meal
 * prefill, inline autocomplete suggestions, and live Meal Balance highlights.
 */
@Suppress("LongParameterList")
internal class EditorSavedMealsCoordinator(
    private val savedMealRepository: SavedMealRepository?,
    private val foodAutocompleteRepository: FoodAutocompleteRepository?,
    private val mealBalanceEngine: MealBalanceEngine?,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository?,
    private val scope: CoroutineScope,
    private val uiStateFlow: StateFlow<EditorUiState>,
    private val focusedItemIndex: StateFlow<Int?>,
    private val suppressedAutocomplete: StateFlow<Pair<Int, String>?>,
    private val updateState: ((EditorUiState) -> EditorUiState) -> Unit,
    private val onApplyPrefill: (description: String, slot: EntrySlot?, preparation: Preparation?) -> Unit,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    fun startAll() {
        observeQuickPicks()
        observeAutocomplete()
        observeLiveMealBalance()
    }

    fun applyInitialPrefill(
        savedMealId: Long?,
        prefillDescription: String?,
        prefillSlot: EntrySlot?,
        prefillPreparation: Preparation?
    ) {
        if (savedMealId != null && savedMealRepository != null) {
            scope.launch {
                val meal = try {
                    savedMealRepository.getSavedMeal(savedMealId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } ?: return@launch
                onApplyPrefill(meal.description, meal.defaultSlot, meal.defaultPreparation)
            }
        } else if (!prefillDescription.isNullOrBlank()) {
            onApplyPrefill(prefillDescription.trim(), prefillSlot, prefillPreparation)
        }
    }

    private fun observeQuickPicks() {
        val repo = savedMealRepository ?: return
        scope.launch {
            combine(
                repo.observeMealSummaries().catch { e ->
                    if (e is CancellationException) throw e
                    emit(emptyList())
                },
                uiStateFlow.map { it.slot }.distinctUntilChanged()
            ) { summaries, slot ->
                SavedMealQuickPickRanker.rankForEditor(summaries, slot)
            }
                .flowOn(computationDispatcher)
                .collect { quickPicks ->
                    updateState { state ->
                        if (state.quickPickSavedMeals == quickPicks) {
                            state
                        } else {
                            state.copy(quickPickSavedMeals = quickPicks)
                        }
                    }
                }
        }
    }

    @OptIn(FlowPreview::class)
    private fun observeLiveMealBalance() {
        val engine = mealBalanceEngine ?: return
        scope.launch {
            try {
                mealBalancePreferencesStore.getPreferences()
                engine.warmUp()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best-effort warm-up; live balance remains optional.
            }
        }
        scope.launch {
            combine(
                uiStateFlow.map { state ->
                    Triple(
                        state.slot,
                        state.items.map { it.itemType to it.description },
                        state.isLoading
                    )
                }.distinctUntilChanged().debounce(LIVE_BALANCE_DEBOUNCE_MS),
                mealBalancePreferencesStore.preferences,
                engine.parser,
                mealBalanceOverrideRepository?.observeOverrides() ?: flowOf(StoredMealBalanceOverrides())
            ) { (slot, items, isLoading), prefs, parser, storedOverrides ->
                if (!prefs.highlightsEnabled || isLoading || items.all { it.second.isBlank() }) {
                    null
                } else {
                    val overrides = storedOverrides.phraseOnly()
                    val parsed = items
                        .filter { it.second.isNotBlank() }
                        .map { (type, description) ->
                            parser.parseItem(description = description, itemType = type, overrides = overrides)
                        }
                    MealBalanceCalculator.evaluateSlot(slot = slot, parsedItems = parsed)
                }
            }
                .flowOn(computationDispatcher)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(null)
                }
                .collect { summary ->
                    updateState { state ->
                        if (state.liveBalanceSummary == summary) state else state.copy(liveBalanceSummary = summary)
                    }
                }
        }
    }

    private fun observeAutocomplete() {
        val repo = foodAutocompleteRepository ?: return
        scope.launch {
            val requestFlow = combine(
                uiStateFlow.map { state -> Triple(state.items, state.slot, state.isSaving || state.isLoading) }
                    .distinctUntilChanged(),
                focusedItemIndex,
                suppressedAutocomplete
            ) { (items, slot, disabled), focusedIndex, suppressed ->
                val item = if (disabled || focusedIndex == null) null else items.getOrNull(focusedIndex)
                if (item == null || (suppressed != null && suppressed == (focusedIndex to item.description))) {
                    null
                } else {
                    FoodAutocompleteRequest(
                        query = item.description,
                        context = FoodAutocompleteQueryContext(
                            itemType = item.itemType,
                            slot = slot,
                            surface = FoodAutocompleteSurface.ITEM_EDITOR,
                            limit = if (item.description.isBlank()) {
                                FoodAutocompleteQueryContext.DEFAULT_EMPTY_RECENTS_LIMIT
                            } else {
                                FoodAutocompleteQueryContext.DEFAULT_LIMIT
                            }
                        )
                    )
                }
            }

            repo.observeSuggestionsFor(requestFlow)
                .catch { e ->
                    if (e is CancellationException) throw e
                    emit(emptyList())
                }
                .collect { suggestions ->
                    val activeIndex = if (suggestions.isEmpty()) null else focusedItemIndex.value
                    updateState { state ->
                        if (state.autocompleteItemIndex == activeIndex &&
                            state.autocompleteSuggestions == suggestions
                        ) {
                            state
                        } else {
                            state.copy(
                                autocompleteItemIndex = activeIndex,
                                autocompleteSuggestions = suggestions
                            )
                        }
                    }
                }
        }
    }

    private companion object {
        const val LIVE_BALANCE_DEBOUNCE_MS = 100L
    }
}
