package fyi.morsel.data.balance

import fyi.morsel.data.autocomplete.FoodCatalogSource
import fyi.morsel.data.autocomplete.loadCatalogOrEmpty
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Process-scoped provider for a catalog-backed [MealBalanceParser].
 *
 * Exposes an immediate deterministic parser right away (zero main-thread I/O) and upgrades it once
 * [FoodCatalogSource] finishes loading off the main thread.
 */
class MealBalanceEngine(
    private val catalogSource: FoodCatalogSource? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    initialParser: MealBalanceParser = MealBalanceParser()
) {
    private val mutex = Mutex()
    private var catalogLoaded = catalogSource == null

    private val _parser = MutableStateFlow(initialParser)
    val parser: StateFlow<MealBalanceParser> = _parser.asStateFlow()

    suspend fun warmUp() {
        val source = catalogSource ?: return
        if (catalogLoaded) return
        mutex.withLock {
            if (catalogLoaded) return
            val items = withContext(computationDispatcher) {
                source.loadCatalogOrEmpty()
            }
            if (items.isNotEmpty()) {
                _parser.value = withContext(computationDispatcher) {
                    MealBalanceParser(items)
                }
            }
            catalogLoaded = true
        }
    }
}
