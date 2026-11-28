package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogParser
import fyi.morsel.data.balance.ItemPlateOverride
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemTextPipelineTest {
    private fun loadBundledIndex(): UnifiedFoodCatalogIndex {
        val candidates = listOf(
            File("src/main/assets/food_catalog_v1.tsv"),
            File("app/src/main/assets/food_catalog_v1.tsv"),
            File("apps/android/app/src/main/assets/food_catalog_v1.tsv")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate food_catalog_v1.tsv from ${File(".").absolutePath}")
        return UnifiedFoodCatalogIndex(file.inputStream().use { FoodCatalogParser.parse(it) })
    }

    private fun assertPipelineInvariants(parsed: ParsedItemText) {
        for (clause in parsed.clauses) {
            assertEquals(clause.rawFoodText, clause.foodSpan.slice(parsed.rawText))
            assertTrue(clause.clauseSpan.startIndex <= clause.foodSpan.startIndex)
            assertTrue(clause.foodSpan.endIndex <= clause.clauseSpan.endIndex)
            assertTrue(clause.clauseSpan.endIndex <= parsed.rawText.length)
        }
        var prevEnd = 0
        for (span in parsed.resolvedSpans) {
            assertTrue("Overlapping/unsorted span ${span.span} after $prevEnd", span.span.startIndex >= prevEnd)
            assertTrue(span.span.endIndex <= parsed.rawText.length)
            assertEquals(span.text, span.span.slice(parsed.rawText))
            assertTrue(span.plateCategories.isNotEmpty())
            prevEnd = span.span.endIndex
        }
    }

    @Test
    fun parseFull_resolvesUnifiedMetadataAcrossMultiClauseAndUnseparatedMeals() {
        val pipeline = ItemTextPipeline(loadBundledIndex())

        val breakfast = pipeline.parseFull("Granola, frozen blueberries, and greek yogurt")
        assertPipelineInvariants(breakfast)
        assertTrue(breakfast.unclassifiedClauses.isEmpty())
        assertEquals(listOf("Granola", "frozen blueberries", "greek yogurt"), breakfast.resolvedSpans.map { it.text })
        assertEquals(ShoppingCategory.BAKERY_AND_GRAINS, breakfast.resolvedSpans[0].shoppingCategory)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), breakfast.resolvedSpans[0].plateCategories)
        assertEquals(ShoppingCategory.FROZEN, breakfast.resolvedSpans[1].shoppingCategory)
        assertEquals(listOf(PlateCategory.FRUITS), breakfast.resolvedSpans[1].plateCategories)
        assertEquals(ShoppingCategory.DAIRY_AND_EGGS, breakfast.resolvedSpans[2].shoppingCategory)
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY),
            breakfast.resolvedSpans[2].plateCategories
        )

        // Unseparated foods inside one clause decompose via 4->1 n-gram fallback.
        val unseparated = pipeline.parseFull("salmon brown rice broccoli")
        assertPipelineInvariants(unseparated)
        assertEquals(listOf("salmon", "brown rice", "broccoli"), unseparated.resolvedSpans.map { it.text })
        assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN), unseparated.resolvedSpans[0].plateCategories)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), unseparated.resolvedSpans[1].plateCategories)
        assertEquals(listOf(PlateCategory.VEGETABLES), unseparated.resolvedSpans[2].plateCategories)
    }

    @Test
    fun parseActiveClause_fixesFractionAndCompoundSplittingAndSkipsEntityResolution() {
        val pipeline = ItemTextPipeline(loadBundledIndex())

        val fraction = pipeline.parseActiveClause("1/2 avo")
        assertEquals("1/2 ", fraction.activeClausePrefix)
        assertEquals("avo", fraction.activeClauseQuery)
        assertTrue(fraction.activeClauseHasQuantityPrefix)
        assertFalse(fraction.activeClauseIsContinuation)
        assertTrue(fraction.resolvedSpans.isEmpty())

        val compound = pipeline.parseActiveClause("mac and ch")
        assertEquals("", compound.activeClausePrefix)
        assertEquals("mac and ch", compound.activeClauseQuery)
        assertFalse(compound.activeClauseIsContinuation)

        val continuation = pipeline.parseActiveClause("Granola, 2 medium ban")
        assertEquals("Granola, 2 medium ", continuation.activeClausePrefix)
        assertEquals("ban", continuation.activeClauseQuery)
        assertTrue(continuation.activeClauseIsContinuation)
        assertTrue(continuation.activeClauseHasQuantityPrefix)
    }

    @Test
    fun parseFull_enforcesFiveTierOverridePrecedenceAndHarvardParity() {
        val pipeline = ItemTextPipeline(loadBundledIndex())

        // Frozen rule works even without catalog.
        val deterministicOnly = ItemTextPipeline(UnifiedFoodCatalogIndex.EMPTY)
        val frozenBlueberries = deterministicOnly.parseFull("Frozen blueberries")
        assertEquals(ShoppingCategory.FROZEN, frozenBlueberries.resolvedSpans.single().shoppingCategory)
        assertEquals(listOf(PlateCategory.FRUITS), frozenBlueberries.resolvedSpans.single().plateCategories)
        assertEquals(ItemType.FOOD, frozenBlueberries.resolvedSpans.single().inferredType)

        // Drink inference works across coffee/water/soda.
        val coffee = pipeline.parseFull("Sparkling water", ItemType.FOOD)
        assertEquals(ItemType.DRINK, coffee.resolvedSpans.single().inferredType)
        assertEquals(ShoppingCategory.BEVERAGES, coffee.resolvedSpans.single().shoppingCategory)
        assertEquals(listOf(PlateCategory.HEALTHY_DRINK), coffee.resolvedSpans.single().plateCategories)

        // Personal phrase override beats catalog match, and USER_OVERRIDE beats personal phrase rule.
        val personal = pipeline.parseFull(
            rawText = "Toast",
            overrides = MealBalanceOverrides(
                phraseOverrides = mapOf("toast" to listOf(PlateCategory.WHOLE_GRAINS))
            )
        )
        assertEquals(ParseSource.PERSONAL_PHRASE_RULE, personal.resolvedSpans.single().source)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), personal.resolvedSpans.single().plateCategories)

        val userOverride = pipeline.parseFull(
            rawText = "Toast",
            itemId = 42L,
            overrides = MealBalanceOverrides(
                itemOverrides = mapOf(
                    42L to ItemPlateOverride(
                        spans = listOf(
                            ParsedFoodSpan(
                                startIndex = 0,
                                endIndex = 5,
                                text = "Toast",
                                normalizedPhrase = "toast",
                                categories = listOf(PlateCategory.SWEETS_OR_TREATS),
                                source = ParseSource.USER_OVERRIDE
                            )
                        ),
                        source = ParseSource.USER_OVERRIDE
                    )
                ),
                phraseOverrides = mapOf("toast" to listOf(PlateCategory.WHOLE_GRAINS))
            )
        )
        assertEquals(ParseSource.USER_OVERRIDE, userOverride.resolvedSpans.single().source)
        assertEquals(listOf(PlateCategory.SWEETS_OR_TREATS), userOverride.resolvedSpans.single().plateCategories)

        // Catalog-neutral seasonings remain unhighlighted and are NOT marked unclassified.
        val salt = pipeline.parseFull("Salt")
        assertTrue(salt.resolvedSpans.isEmpty())
        assertTrue(salt.unclassifiedClauses.isEmpty())

        // Emoji and arbitrary unicode never throw.
        val emoji = pipeline.parseFull("🥑 1/2 avocado & 🍓 strawberries!!!")
        assertPipelineInvariants(emoji)
        assertEquals(listOf("avocado", "strawberries"), emoji.resolvedSpans.map { it.text })
    }
}
