package fyi.morsel.data.ai

import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal object TestAiPromptStore {
    fun bundledAssetsRoot(): File {
        val candidates = listOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
            File("apps/android/app/src/main/assets")
        )
        return candidates.firstOrNull { File(it, AiPromptAsset.PROMPTS_ASSET_DIR).isDirectory }
            ?: error("Could not locate ${AiPromptAsset.PROMPTS_ASSET_DIR} assets from ${File(".").absolutePath}")
    }

    fun bundled(ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined): AssetAiPromptStore =
        AssetAiPromptStore.fromAssetsRoot(bundledAssetsRoot(), ioDispatcher = ioDispatcher)
}
