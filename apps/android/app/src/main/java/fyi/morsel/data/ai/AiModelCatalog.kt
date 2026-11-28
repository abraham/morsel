package fyi.morsel.data.ai

enum class VisionBackendKind {
    NPU,
    GPU
}

data class GemmaModelArtifact(
    val id: String,
    val displayName: String,
    val version: String,
    val license: String,
    val downloadUrl: String,
    val fileName: String,
    val expectedSizeBytes: Long,
    val sha256Hex: String,
    val minTotalRamBytes: Long = SupportedNpuProfile.DEFAULT_MIN_TOTAL_RAM_BYTES,
    val backendKind: NpuVendor,
    val visionBackendKind: VisionBackendKind = VisionBackendKind.GPU,
    val maxNumTokens: Int = 1024,
    val maxNumImages: Int = 3
) {
    init {
        require(id.isNotBlank()) { "Artifact id must not be blank" }
        require(downloadUrl.startsWith("https://")) { "Model download URL must use HTTPS" }
        require(fileName.isNotBlank() && '/' !in fileName && '\\' !in fileName && ".." !in fileName) {
            "Invalid model file name: $fileName"
        }
        require(expectedSizeBytes > 0L) { "Expected size must be positive" }
        require(SHA256_HEX_REGEX.matches(sha256Hex)) { "SHA-256 digest must be 64 lowercase hex characters" }
        require(maxNumTokens > 0 && maxNumImages > 0) { "Token and image limits must be positive" }
    }

    private companion object {
        val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")
    }
}

object AiModelCatalog {
    const val REPOSITORY = "litert-community/gemma-4-E2B-it-litert-lm"
    const val PINNED_COMMIT_SHA = "2e12bfd869b2962984f97a1f2a26807316d534cc"
    const val MODEL_DISPLAY_NAME = "Gemma 4 E2B (Multimodal)"
    const val MODEL_VERSION = "gemma-4-E2B-it"
    const val MODEL_LICENSE = "Apache-2.0"

    private const val RESOLVE_BASE_URL = "https://huggingface.co/$REPOSITORY/resolve/$PINNED_COMMIT_SHA"

    private const val TENSOR_G5_FILE = "gemma-4-E2B-it_Google_Tensor_G5.litertlm"
    private const val TENSOR_G5_SIZE = 3_206_299_658L
    private const val TENSOR_G5_SHA256 = "72d056066f34362adcecf6b76995de67ad899f6f33dfe9079593c1acd2984191"

    private const val TENSOR_G6_FILE = "gemma-4-E2B-it_Google_Tensor_G6.litertlm"
    private const val TENSOR_G6_SIZE = 3_453_960_202L
    private const val TENSOR_G6_SHA256 = "d6cbe8d625f4965a8c32565f65ae774d19598d0d967a4c2101a7e04988daaf58"

    // On-device NPU JIT-compiled artifact used for supported Qualcomm Hexagon and MediaTek NeuroPilot SoCs.
    private const val NPU_UNCOMPILED_FILE = "gemma-4-E2B-it_NPU_Uncompiled.litertlm"
    private const val NPU_UNCOMPILED_SIZE = 2_614_578_293L
    private const val NPU_UNCOMPILED_SHA256 = "b4f86de05f54bda24e8633ef20375b81b3fcc5dace7c6ac9f4269644267ca4aa"

    val ALL_ARTIFACTS: List<GemmaModelArtifact> = listOf(
        artifact(
            id = "gemma-4-e2b-it-google-tensor-g5",
            fileName = TENSOR_G5_FILE,
            sizeBytes = TENSOR_G5_SIZE,
            sha256Hex = TENSOR_G5_SHA256,
            vendor = NpuVendor.GOOGLE_TENSOR
        ),
        artifact(
            id = "gemma-4-e2b-it-google-tensor-g6",
            fileName = TENSOR_G6_FILE,
            sizeBytes = TENSOR_G6_SIZE,
            sha256Hex = TENSOR_G6_SHA256,
            vendor = NpuVendor.GOOGLE_TENSOR
        ),
        artifact(
            id = "gemma-4-e2b-it-qualcomm-sm8650",
            fileName = NPU_UNCOMPILED_FILE,
            sizeBytes = NPU_UNCOMPILED_SIZE,
            sha256Hex = NPU_UNCOMPILED_SHA256,
            vendor = NpuVendor.QUALCOMM_HEXAGON
        ),
        artifact(
            id = "gemma-4-e2b-it-qualcomm-sm8750",
            fileName = NPU_UNCOMPILED_FILE,
            sizeBytes = NPU_UNCOMPILED_SIZE,
            sha256Hex = NPU_UNCOMPILED_SHA256,
            vendor = NpuVendor.QUALCOMM_HEXAGON
        ),
        artifact(
            id = "gemma-4-e2b-it-qualcomm-sm8850",
            fileName = NPU_UNCOMPILED_FILE,
            sizeBytes = NPU_UNCOMPILED_SIZE,
            sha256Hex = NPU_UNCOMPILED_SHA256,
            vendor = NpuVendor.QUALCOMM_HEXAGON
        ),
        artifact(
            id = "gemma-4-e2b-it-mediatek-mt6991",
            fileName = NPU_UNCOMPILED_FILE,
            sizeBytes = NPU_UNCOMPILED_SIZE,
            sha256Hex = NPU_UNCOMPILED_SHA256,
            vendor = NpuVendor.MEDIATEK_NEUROPILOT
        ),
        artifact(
            id = "gemma-4-e2b-it-mediatek-mt6993",
            fileName = NPU_UNCOMPILED_FILE,
            sizeBytes = NPU_UNCOMPILED_SIZE,
            sha256Hex = NPU_UNCOMPILED_SHA256,
            vendor = NpuVendor.MEDIATEK_NEUROPILOT
        )
    )

    private val artifactsById: Map<String, GemmaModelArtifact> = ALL_ARTIFACTS.associateBy { it.id }

    fun findById(artifactId: String): GemmaModelArtifact? = artifactsById[artifactId]

    fun findForCapability(capability: NpuCapability.Supported): GemmaModelArtifact? = findById(capability.artifactId)

    private fun artifact(
        id: String,
        fileName: String,
        sizeBytes: Long,
        sha256Hex: String,
        vendor: NpuVendor
    ): GemmaModelArtifact = GemmaModelArtifact(
        id = id,
        displayName = MODEL_DISPLAY_NAME,
        version = MODEL_VERSION,
        license = MODEL_LICENSE,
        downloadUrl = "$RESOLVE_BASE_URL/$fileName",
        fileName = fileName,
        expectedSizeBytes = sizeBytes,
        sha256Hex = sha256Hex,
        backendKind = vendor
    )
}
