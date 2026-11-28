package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPromptStoreTest {
    private val unresolvedPlaceholderRegex = Regex("\\{\\{[^}]+\\}\\}")

    @Test
    fun bundledPromptAssets_allExistAreNonEmptyAndMatchEnumExactly() {
        val promptsDir = File(TestAiPromptStore.bundledAssetsRoot(), AiPromptAsset.PROMPTS_ASSET_DIR)
        val filesOnDisk = promptsDir.listFiles()?.filter { it.isFile }?.map { it.name }?.toSet().orEmpty()
        val expectedFiles = AiPromptAsset.entries.map { it.fileName }.toSet()

        assertEquals(
            "Bundled prompt files on disk must match AiPromptAsset entries exactly",
            expectedFiles,
            filesOnDisk
        )

        for (asset in AiPromptAsset.entries) {
            val content = File(promptsDir, asset.fileName).readText(Charsets.UTF_8).trim()
            assertTrue("Prompt asset ${asset.fileName} must not be blank", content.isNotBlank())
        }
    }

    @Test
    fun bundledPromptAssets_renderAllBuildersWithoutUnresolvedPlaceholders() = runTest {
        val store = TestAiPromptStore.bundled()
        val now = LocalDateTime.of(2026, 11, 22, 8, 15)
        val today = now.toLocalDate()
        val plans = listOf(
            PlannedEntry(
                id = 1L,
                uuid = "00000000-0000-4000-a000-000000000001",
                plannedDate = today,
                slot = EntrySlot.DINNER,
                createdAt = Instant.parse("2026-11-22T08:00:00Z"),
                updatedAt = Instant.parse("2026-11-22T08:00:00Z"),
                items = listOf(
                    PlannedEntryItem(
                        id = 10L,
                        plannedEntryId = 1L,
                        position = 0,
                        type = ItemType.FOOD,
                        description = "Salmon bowl"
                    )
                )
            )
        )

        val rendered = listOf(
            PhotoAnalysisPrompt.systemInstruction(store, Locale.ENGLISH),
            PhotoAnalysisPrompt.userPrompt(store, 1),
            PhotoAnalysisPrompt.userPrompt(store, 3),
            MealPlanAiPrompt.systemInstruction(store, now),
            MealPlanAiPrompt.userPrompt(store, "granola every morning"),
            ShoppingListAiPrompt.systemInstruction(store),
            ShoppingListAiPrompt.userPrompt(store, plans),
            GoalAiPrompt.systemInstruction(store, today),
            GoalAiPrompt.userPrompt(store, "cook dinner 4 times a week"),
            MealBalanceAiPrompt.systemInstruction(store),
            MealBalanceAiPrompt.userPrompt(store, "Bibimbap", ItemType.FOOD)
        )

        for (prompt in rendered) {
            assertTrue("Rendered prompt must not be blank", prompt.isNotBlank())
            assertFalse(
                "Rendered prompt contains unresolved placeholder: $prompt",
                unresolvedPlaceholderRegex.containsMatchIn(prompt)
            )
        }

        // Spot-check key dynamic substitutions from the static files.
        val shoppingSystem = ShoppingListAiPrompt.systemInstruction(store)
        for (category in ShoppingCategory.entries) {
            assertTrue("Missing shopping category ${category.name}", shoppingSystem.contains(category.name))
        }
        val balanceSystem = MealBalanceAiPrompt.systemInstruction(store)
        for (category in PlateCategory.entries) {
            assertTrue("Missing plate category ${category.name}", balanceSystem.contains(category.name))
        }
        assertTrue(GoalAiPrompt.systemInstruction(store, today).contains("2026-11-22"))
        assertTrue(GoalAiPrompt.userPrompt(store, "no takeout").contains("no takeout"))
    }

    @Test
    fun assetPromptStore_cachesReadsAndTemplateRendersSinglePassVerbatim() = runTest {
        val openCount = AtomicInteger(0)
        val store = AssetAiPromptStore(
            openAsset = { path ->
                openCount.incrementAndGet()
                assertEquals("prompts/goal_user.txt", path)
                ByteArrayInputStream("Parse: {{input}} ({{today}})\n".toByteArray(Charsets.UTF_8))
            },
            ioDispatcher = Dispatchers.Unconfined
        )

        val first = store.load(AiPromptAsset.GOAL_USER)
        val second = store.load(AiPromptAsset.GOAL_USER)
        assertEquals("Parse: {{input}} ({{today}})", first)
        assertEquals(first, second)
        assertEquals(1, openCount.get())

        // User input containing placeholders or regex dollar tokens must be inserted verbatim without re-expansion.
        val rendered = AiPromptTemplate.render(
            first,
            mapOf("input" to "{{today}} and \$1", "today" to "2026-11-22")
        )
        assertEquals("Parse: {{today}} and \$1 (2026-11-22)", rendered)

        assertThrows(IllegalArgumentException::class.java) {
            AiPromptTemplate.render("Hello {{missing}}", emptyMap())
        }
    }
}
