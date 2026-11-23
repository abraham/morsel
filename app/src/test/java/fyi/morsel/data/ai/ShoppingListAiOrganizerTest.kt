package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.shopping.OrganizedShoppingItem
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class ShoppingListAiOrganizerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val today = LocalDate.of(2026, 11, 22)
    private val baseInstant = Instant.parse("2026-11-22T08:00:00Z")

    @Test
    fun userPrompt_compactsRepeatedMultiDayMealsIntoCountedLines() = runTest {
        val plans = listOf(
            plannedEntry(1L, today, EntrySlot.BREAKFAST, "Granola and yogurt", "Black coffee"),
            plannedEntry(2L, today.plusDays(1), EntrySlot.BREAKFAST, "Granola and yogurt", "Black coffee"),
            plannedEntry(3L, today, EntrySlot.DINNER, "Chicken Caesar salad")
        )

        val prompt = ShoppingListAiPrompt.userPrompt(TestAiPromptStore.bundled(), plans)
        assertTrue(prompt.contains("2x BREAKFAST: Granola and yogurt; Black coffee"))
        assertTrue(prompt.contains("1x DINNER: Chicken Caesar salad"))
    }

    @Test
    fun responseParser_parsesCodeFencedJsonNormalizesCategoriesClampsAndMergesDuplicates() {
        val result = ShoppingListAiResponseParser.parse(
            rawOutput = """
                ```json
                {
                  "items": [
                    {"name": "romaine lettuce", "category": "PRODUCE", "meal_count": 2},
                    {"name": "Romaine lettuce", "category": "OTHER", "meal_count": 5},
                    {"name": "Chicken breast", "category": "MEAT_AND_SEAFOOD", "meal_count": 0},
                    {"name": "Parchment paper", "category": "HOUSEHOLD_UNKNOWN", "meal_count": 1},
                    {"name": "   ", "category": "OTHER", "meal_count": 1}
                  ]
                }
                ```
            """.trimIndent(),
            maxMealCount = 4
        ) as ShoppingListAiResult.Success

        assertEquals(
            listOf(
                OrganizedShoppingItem("Romaine lettuce", "romaine lettuce", ShoppingCategory.PRODUCE, 4),
                OrganizedShoppingItem("Chicken breast", "chicken breast", ShoppingCategory.MEAT_AND_SEAFOOD, 1),
                OrganizedShoppingItem("Parchment paper", "parchment paper", ShoppingCategory.OTHER, 1)
            ),
            result.items
        )
    }

    @Test
    fun responseParser_returnsFailedOnMalformedOrEmptyOutput() {
        assertEquals(ShoppingListAiResult.Failed, ShoppingListAiResponseParser.parse("not json", maxMealCount = 3))
        assertEquals(
            ShoppingListAiResult.Failed,
            ShoppingListAiResponseParser.parse("""{"items":[]}""", maxMealCount = 3)
        )
        assertEquals(
            ShoppingListAiResult.Failed,
            ShoppingListAiResponseParser.parse("""{"items":[{"name":""}]}""", maxMealCount = 3)
        )
    }

    @Test
    fun gemmaShoppingListOrganizer_usesSharedEngineAndHandlesUnavailableAndSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("gemma_shopping_test")
        val modelsDir = File(root, "models").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val payload = "gemma-shopping-weights".encodeToByteArray()
        val artifact = GemmaModelArtifact(
            id = "test-gemma-shopping",
            displayName = "Gemma 4 E2B",
            version = "test",
            license = "Apache-2.0",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/abc/test.litertlm",
            fileName = "test.litertlm",
            expectedSizeBytes = payload.size.toLong(),
            sha256Hex = sha256Hex(payload),
            backendKind = NpuVendor.GOOGLE_TENSOR
        )
        val capability = NpuCapability.Supported(
            vendor = NpuVendor.GOOGLE_TENSOR,
            socModel = "Tensor G5",
            displayName = "Tensor G5",
            artifactId = artifact.id
        )
        val aiPrefs = InMemoryAiPreferencesStore(AiPreferences(installedArtifactId = artifact.id))
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(cacheDir),
            preferencesStore = aiPrefs,
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long = 0L

                override fun query(downloadId: Long): SystemDownloadProgress =
                    SystemDownloadProgress(downloadId, SystemDownloadStatus.NOT_FOUND, 0L, 0L)

                override fun remove(downloadId: Long) = Unit
            },
            isMeteredNetwork = { false },
            ioDispatcher = dispatcher
        )
        val session = GemmaEngineSession(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = capability
            },
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = object : PhotoInferenceBackend {
                override fun openEngine(
                    artifact: GemmaModelArtifact,
                    modelFile: File,
                    cacheDir: File
                ): PhotoInferenceEngine = object : PhotoInferenceEngine {
                    override suspend fun generate(
                        systemInstruction: String,
                        userPrompt: String,
                        imageJpegs: List<ByteArray>,
                        maxOutputTokens: Int,
                        temperature: Double
                    ): String = """{"items":[{"name":"Romaine lettuce","category":"PRODUCE","meal_count":1}]}"""

                    override fun close() = Unit
                }
            },
            artifactResolver = { artifact },
            idleUnloadTimeoutMs = 0L,
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val organizer = GemmaShoppingListOrganizer(session, TestAiPromptStore.bundled(dispatcher))
        val plans = listOf(plannedEntry(1L, today, EntrySlot.DINNER, "Chicken Caesar salad"))

        // Before model file exists on disk -> unavailable.
        assertFalse(organizer.isAvailable())
        assertEquals(ShoppingListAiResult.Unavailable, organizer.organize(plans))

        // Write verified model weights -> available and returns parsed items.
        File(modelsDir, artifact.fileName).writeBytes(payload)
        assertTrue(organizer.isAvailable())
        val result = organizer.organize(plans) as ShoppingListAiResult.Success
        assertEquals(
            listOf(OrganizedShoppingItem("Romaine lettuce", "romaine lettuce", ShoppingCategory.PRODUCE, 1)),
            result.items
        )
        session.unloadAndAwait()
    }

    private fun plannedEntry(id: Long, date: LocalDate, slot: EntrySlot, vararg descriptions: String): PlannedEntry =
        PlannedEntry(
            id = id,
            uuid = "00000000-0000-4000-a000-%012d".format(id),
            plannedDate = date,
            slot = slot,
            createdAt = baseInstant,
            updatedAt = baseInstant,
            items = descriptions.mapIndexed { idx, desc ->
                PlannedEntryItem(
                    id = id * 100L + idx,
                    plannedEntryId = id,
                    position = idx,
                    type = ItemType.FOOD,
                    description = desc
                )
            }
        )

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
