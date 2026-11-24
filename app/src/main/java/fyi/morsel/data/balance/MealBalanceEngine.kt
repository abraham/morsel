package fyi.morsel.data.balance

import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.parser.FoodCatalogRegistry
import fyi.morsel.data.parser.ItemTextPipeline
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-scoped provider for a catalog-backed [MealBalanceParser], sharing [FoodCatalogRegistry]
 * with Autocomplete so `food_catalog_v1.tsv` is loaded and indexed only once per process.
 */
class MealBalanceEngine(
    private val catalogRegistry: FoodCatalogRegistry,
    initialParser: MealBalanceParser = MealBalanceParser(catalogRegistry.index.value)
) {
    constructor(
        catalogSource: FoodCatalogSource? = null,
        computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
        initialParser: MealBalanceParser = MealBalanceParser()
    ) : this(
        catalogRegistry = FoodCatalogRegistry(
            catalogSource = catalogSource,
            computationDispatcher = computationDispatcher
        ),
        initialParser = initialParser
    )

    val pipeline: ItemTextPipeline = ItemTextPipeline(catalogRegistry)

    private val _parser = MutableStateFlow(initialParser)
    val parser: StateFlow<MealBalanceParser> = _parser.asStateFlow()

    suspend fun warmUp() {
        val loadedIndex = catalogRegistry.warmUp()
        if (!loadedIndex.isEmpty) {
            _parser.value = MealBalanceParser(loadedIndex)
        }
    }
}
