package fyi.morsel.data.autocomplete

import android.content.Context
import java.io.InputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Loads Morsel's bundled read-only `food_catalog_v1.tsv` asset once off the main thread and caches
 * the immutable result for the process lifetime.
 */
class BundledAssetFoodCatalogSource(
    private val openAsset: () -> InputStream,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default
) : FoodCatalogSource {
    constructor(
        context: Context,
        assetName: String = DEFAULT_ASSET_NAME,
        dispatcher: CoroutineDispatcher = Dispatchers.Default
    ) : this(
        openAsset = { context.applicationContext.assets.open(assetName) },
        dispatcher = dispatcher
    )

    private val mutex = Mutex()

    @Volatile
    private var cached: List<FoodCatalogItem>? = null

    override suspend fun loadCatalog(): List<FoodCatalogItem> {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return@withLock it }
            val loaded = withContext(dispatcher) {
                openAsset().use { stream -> FoodCatalogParser.parse(stream) }
            }
            cached = loaded
            loaded
        }
    }

    companion object {
        const val DEFAULT_ASSET_NAME = "food_catalog_v1.tsv"
    }
}
