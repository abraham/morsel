package fyi.morsel.ui.plan

import fyi.morsel.data.autocomplete.FoodAutocompleteQueryContext
import fyi.morsel.data.autocomplete.FoodAutocompleteRepository
import fyi.morsel.data.autocomplete.FoodAutocompleteRequest
import fyi.morsel.data.autocomplete.FoodAutocompleteSurface
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceOverrideRepository
import fyi.morsel.data.balance.MealBalancePreferencesStore
import fyi.morsel.data.balance.StoredMealBalanceOverrides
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
 * Coordinates reactive autocomplete and live Meal Balance assist streams for [PlanMealViewModel].
 */
internal class PlanMealAssistCoordinator(
    private val foodAutocompleteRepository: FoodAutocompleteRepository?,
    private val mealBalanceEngine: MealBalanceEngine?,
    private val mealBalancePreferencesStore: MealBalancePreferencesStore,
    private val mealBalanceOverrideRepository: MealBalanceOverrideRepository?,
    private val scope: CoroutineScope,
    private val uiStateFlow: StateFlow<PlanMealUiState>,
    private val focusedItemIndex: StateFlow<Int?>,
    private val suppressedAutocomplete: StateFlow<Pair<Int, String>?>,
    private val updateState: ((PlanMealUiState) -> PlanMealUiState) -> Unit,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    fun startAll() {
        observeAutocomplete()
        observeLiveMealBalance()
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
                if (item == null ||
                    item.description.isBlank() ||
                    (suppressed != null && suppressed == (focusedIndex to item.description))
                ) {
                    null
                } else {
                    FoodAutocompleteRequest(
                        query = item.description,
                        context = FoodAutocompleteQueryContext(
                            itemType = item.itemType,
                            slot = slot,
                            surface = FoodAutocompleteSurface.MEAL_PLAN,
                            limit = FoodAutocompleteQueryContext.DEFAULT_LIMIT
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
