package fyi.morsel.data.ai

import android.content.Context
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Bundled static prompt template files stored under `app/src/main/assets/prompts/`.
 */
enum class AiPromptAsset(val fileName: String) {
    PHOTO_ANALYSIS_SYSTEM("photo_analysis_system.txt"),
    PHOTO_ANALYSIS_USER_SINGLE("photo_analysis_user_single.txt"),
    PHOTO_ANALYSIS_USER_MULTI("photo_analysis_user_multi.txt"),
    MEAL_PLAN_SYSTEM("meal_plan_system.txt"),
    MEAL_PLAN_USER("meal_plan_user.txt"),
    SHOPPING_LIST_SYSTEM("shopping_list_system.txt"),
    SHOPPING_LIST_USER("shopping_list_user.txt"),
    GOAL_SYSTEM("goal_system.txt"),
    GOAL_USER("goal_user.txt"),
    MEAL_BALANCE_SYSTEM("meal_balance_system.txt"),
    MEAL_BALANCE_USER("meal_balance_user.txt");

    val assetPath: String
        get() = "$PROMPTS_ASSET_DIR/$fileName"

    companion object {
        const val PROMPTS_ASSET_DIR = "prompts"
    }
}

interface AiPromptStore {
    suspend fun load(asset: AiPromptAsset): String
}

/**
 * Loads immutable prompt templates from bundled read-only assets off the main thread and caches
 * each template in memory for the process lifetime.
 */
class AssetAiPromptStore(
    private val openAsset: (String) -> InputStream,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : AiPromptStore {
    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(
        openAsset = { assetPath -> context.applicationContext.assets.open(assetPath) },
        ioDispatcher = ioDispatcher
    )

    private val cache = ConcurrentHashMap<AiPromptAsset, String>()

    override suspend fun load(asset: AiPromptAsset): String {
        cache[asset]?.let { return it }
        val loaded = withContext(ioDispatcher) {
            openAsset(asset.assetPath).bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
        }
        return cache.putIfAbsent(asset, loaded) ?: loaded
    }

    companion object {
        fun fromAssetsRoot(assetsRoot: File, ioDispatcher: CoroutineDispatcher = Dispatchers.IO): AssetAiPromptStore =
            AssetAiPromptStore(
                openAsset = { relativePath -> File(assetsRoot, relativePath).inputStream() },
                ioDispatcher = ioDispatcher
            )
    }
}

class InMemoryAiPromptStore(private val templates: Map<AiPromptAsset, String>) : AiPromptStore {
    override suspend fun load(asset: AiPromptAsset): String =
        requireNotNull(templates[asset]) { "Missing in-memory prompt template for ${asset.assetPath}" }
}

/**
 * Single-pass `{{placeholder}}` renderer for static prompt templates. Values are inserted verbatim
 * without re-expanding placeholders inside user input.
 */
object AiPromptTemplate {
    private val PLACEHOLDER_REGEX = Regex("\\{\\{([a-zA-Z0-9_]+)\\}\\}")

    fun render(template: String, values: Map<String, String> = emptyMap()): String =
        PLACEHOLDER_REGEX.replace(template) { match ->
            val key = match.groupValues[1]
            requireNotNull(values[key]) { "Missing value for prompt placeholder {{$key}}" }
        }
}
