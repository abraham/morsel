package fyi.morsel.data.parser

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
 * Process-scoped holder that loads and indexes [FoodCatalogSource] at most once off the main thread,
 * exposing an immutable [UnifiedFoodCatalogIndex] shared across all item-text features.
 */
class FoodCatalogRegistry(
    private val catalogSource: FoodCatalogSource? = null,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    initialIndex: UnifiedFoodCatalogIndex = UnifiedFoodCatalogIndex.EMPTY
) {
    private val mutex = Mutex()
    private var loaded = catalogSource == null

    private val _index = MutableStateFlow(initialIndex)
    val index: StateFlow<UnifiedFoodCatalogIndex> = _index.asStateFlow()

    suspend fun warmUp(): UnifiedFoodCatalogIndex {
        val source = catalogSource ?: return _index.value
        if (loaded) return _index.value
        return mutex.withLock {
            if (loaded) return@withLock _index.value
            val items = withContext(computationDispatcher) {
                source.loadCatalogOrEmpty()
            }
            if (items.isNotEmpty()) {
                _index.value = withContext(computationDispatcher) {
                    UnifiedFoodCatalogIndex(items)
                }
            }
            loaded = true
            _index.value
        }
    }
}
