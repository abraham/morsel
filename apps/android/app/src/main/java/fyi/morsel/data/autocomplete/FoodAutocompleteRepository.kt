package fyi.morsel.data.autocomplete

import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.parser.UnifiedFoodCatalogIndex
import fyi.morsel.data.shopping.ShoppingCategory
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Active autocomplete request combining a raw text input with its surface context.
 */
data class FoodAutocompleteRequest(val query: String, val context: FoodAutocompleteQueryContext)

/**
 * Coordinates encrypted personal food history, Morsel's shared [FoodCatalogRegistry], and
 * autocomplete display preferences. All ranking runs off the main thread on [computationDispatcher].
 */
class FoodAutocompleteRepository(
    private val personalHistorySource: PersonalFoodHistorySource,
    private val catalogRegistry: FoodCatalogRegistry,
    private val preferencesStore: AutocompletePreferencesStore = InMemoryAutocompletePreferencesStore(),
    private val clock: Clock = Clock.systemUTC(),
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
    private val savedMealsProvider: () -> Flow<List<SavedMeal>> = { flowOf(emptyList()) }
) {
    constructor(
        personalHistorySource: PersonalFoodHistorySource,
        catalogSource: FoodCatalogSource,
        preferencesStore: AutocompletePreferencesStore = InMemoryAutocompletePreferencesStore(),
        clock: Clock = Clock.systemUTC(),
        computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
        debounceMillis: Long = DEFAULT_DEBOUNCE_MILLIS,
        savedMealsProvider: () -> Flow<List<SavedMeal>> = { flowOf(emptyList()) }
    ) : this(
        personalHistorySource = personalHistorySource,
        catalogRegistry = FoodCatalogRegistry(
            catalogSource = catalogSource,
            computationDispatcher = computationDispatcher
        ),
        preferencesStore = preferencesStore,
        clock = clock,
        computationDispatcher = computationDispatcher,
        debounceMillis = debounceMillis,
        savedMealsProvider = savedMealsProvider
    )

    /**
     * Preloads the shared bundled catalog index and non-sensitive preferences off the main thread
     * so the first keystroke has zero cold-load latency.
     */
    suspend fun warmUp() {
        preferencesStore.getPreferences()
        catalogRegistry.warmUp()
    }

    /** Returns a pure lookup function over the shared catalog index for synchronous categorization. */
    suspend fun getCatalogCategoryLookup(): (String) -> ShoppingCategory? {
        val index = catalogRegistry.warmUp()
        return index::lookupShoppingCategory
    }

    /** Returns the bundled catalog's grocery aisle for an exact match, or `null` if unknown. */
    suspend fun lookupShoppingCategory(name: String): ShoppingCategory? {
        if (name.isBlank()) return null
        val index = catalogRegistry.warmUp()
        return withContext(computationDispatcher) {
            index.lookupShoppingCategory(name)
        }
    }

    /** Computes a single autocomplete suggestion list off the main thread. */
    suspend fun suggest(rawInput: String, context: FoodAutocompleteQueryContext): List<FoodAutocompleteSuggestion> {
        val prefs = preferencesStore.getPreferences()
        val effectiveContext = context.copy(includeCatalog = context.includeCatalog && prefs.bundledCatalogEnabled)
        val index = if (effectiveContext.includeCatalog) {
            catalogRegistry.warmUp()
        } else {
            UnifiedFoodCatalogIndex.EMPTY
        }
        val personal = try {
            personalHistorySource.observePersonalHistory().first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val savedMeals = try {
            savedMealsProvider().first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        return withContext(computationDispatcher) {
            FoodAutocompleteEngine.suggest(
                rawInput = rawInput,
                personalHistory = personal,
                catalogIndex = index,
                context = effectiveContext,
                now = clock.instant(),
                savedMeals = savedMeals
            )
        }
    }

    /**
     * Observes live autocomplete suggestions for [queryFlow] and [contextFlow], debouncing
     * non-empty queries by [debounceMillis], cancelling superseded queries via `flatMapLatest`,
     * and automatically refreshing when encrypted personal history, saved meals, or preferences change.
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun observeSuggestions(
        queryFlow: Flow<String>,
        contextFlow: Flow<FoodAutocompleteQueryContext>
    ): Flow<List<FoodAutocompleteSuggestion>> {
        val debouncedQueries = queryFlow
            .distinctUntilChanged()
            .debounce { query -> if (query.isBlank()) 0L else debounceMillis }

        val safeHistory = combine(
            personalHistorySource.observePersonalHistory().catch { e ->
                if (e is CancellationException) throw e
                emit(emptyList())
            },
            safeSavedMealsFlow()
        ) { personal, saved -> personal to saved }

        val catalogIndexFlow = flow {
            preferencesStore.getPreferences()
            emit(catalogRegistry.warmUp())
        }

        return combine(
            debouncedQueries,
            contextFlow.distinctUntilChanged(),
            safeHistory,
            preferencesStore.preferences,
            catalogIndexFlow
        ) { query, context, (personal, saved), prefs, index ->
            RankingInput(query, context, personal, saved, prefs, index)
        }.flatMapLatest { input ->
            flow {
                val effectiveContext = input.context.copy(
                    includeCatalog = input.context.includeCatalog && input.prefs.bundledCatalogEnabled
                )
                emit(
                    FoodAutocompleteEngine.suggest(
                        rawInput = input.query,
                        personalHistory = input.personal,
                        catalogIndex = input.index,
                        context = effectiveContext,
                        now = clock.instant(),
                        savedMeals = input.savedMeals
                    )
                )
            }
        }.flowOn(computationDispatcher)
    }

    /**
     * Observes live autocomplete suggestions for a continuous [requestFlow] where `null` means
     * autocomplete is inactive (unfocused/suppressed). Emits empty immediately on `null` or blank
     * query, and debounces non-empty typing by [debounceMillis] so rapid keystrokes skip stale work.
     */
    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    fun observeSuggestionsFor(requestFlow: Flow<FoodAutocompleteRequest?>): Flow<List<FoodAutocompleteSuggestion>> {
        val debouncedRequests = requestFlow
            .distinctUntilChanged()
            .debounce { request ->
                if (request == null || request.query.isBlank()) 0L else debounceMillis
            }

        val safeHistory = combine(
            personalHistorySource.observePersonalHistory().catch { e ->
                if (e is CancellationException) throw e
                emit(emptyList())
            },
            safeSavedMealsFlow()
        ) { personal, saved -> personal to saved }

        val catalogIndexFlow = flow {
            preferencesStore.getPreferences()
            emit(catalogRegistry.warmUp())
        }

        return combine(
            debouncedRequests,
            safeHistory,
            preferencesStore.preferences,
            catalogIndexFlow
        ) { request, (personal, saved), prefs, index ->
            OptionalRankingInput(request, personal, saved, prefs, index)
        }.flatMapLatest { input ->
            flow {
                val request = input.request
                if (request == null) {
                    emit(emptyList())
                    return@flow
                }
                val effectiveContext = request.context.copy(
                    includeCatalog = request.context.includeCatalog && input.prefs.bundledCatalogEnabled
                )
                emit(
                    FoodAutocompleteEngine.suggest(
                        rawInput = request.query,
                        personalHistory = input.personal,
                        catalogIndex = input.index,
                        context = effectiveContext,
                        now = clock.instant(),
                        savedMeals = input.savedMeals
                    )
                )
            }
        }.flowOn(computationDispatcher)
    }

    private fun safeSavedMealsFlow(): Flow<List<SavedMeal>> = savedMealsProvider().catch { e ->
        if (e is CancellationException) throw e
        emit(emptyList())
    }

    private data class RankingInput(
        val query: String,
        val context: FoodAutocompleteQueryContext,
        val personal: List<PersonalFoodItem>,
        val savedMeals: List<SavedMeal>,
        val prefs: AutocompletePreferences,
        val index: UnifiedFoodCatalogIndex
    )

    private data class OptionalRankingInput(
        val request: FoodAutocompleteRequest?,
        val personal: List<PersonalFoodItem>,
        val savedMeals: List<SavedMeal>,
        val prefs: AutocompletePreferences,
        val index: UnifiedFoodCatalogIndex
    )

    companion object {
        const val DEFAULT_DEBOUNCE_MILLIS = 75L
    }
}
