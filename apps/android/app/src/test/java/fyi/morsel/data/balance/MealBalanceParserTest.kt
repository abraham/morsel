package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodCatalogParser
import fyi.morsel.data.shopping.ShoppingCategory
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceParserTest {
    private fun loadBundledCatalog(): List<FoodCatalogItem> {
        val candidates = listOf(
            File("src/main/assets/food_catalog_v1.tsv"),
            File("app/src/main/assets/food_catalog_v1.tsv"),
            File("apps/android/app/src/main/assets/food_catalog_v1.tsv")
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate food_catalog_v1.tsv from ${File(".").absolutePath}")
        return file.inputStream().use { FoodCatalogParser.parse(it) }
    }

    private fun assertSpanInvariants(parsed: ParsedItemBalance) {
        var prevEnd = 0
        for (span in parsed.spans) {
            assertTrue("startIndex ${span.startIndex} < prevEnd $prevEnd", span.startIndex >= prevEnd)
            assertTrue(
                "endIndex ${span.endIndex} > length ${parsed.description.length}",
                span.endIndex <= parsed.description.length
            )
            assertEquals(parsed.description.substring(span.startIndex, span.endIndex), span.text)
            assertTrue(span.categories.isNotEmpty())
            prevEnd = span.endIndex
        }
    }

    @Test
    fun parseItem_multiClauseMealPreservesExactUtf16OffsetsAndNonOverlappingSpans() {
        val parser = MealBalanceParser(loadBundledCatalog())
        val description = "Granola, frozen blueberries, and greek yogurt"
        val parsed = parser.parseItem(description, ItemType.FOOD)

        assertSpanInvariants(parsed)
        assertTrue(parsed.unclassifiedClauses.isEmpty())
        assertEquals(listOf("Granola", "frozen blueberries", "greek yogurt"), parsed.spans.map { it.text })
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), parsed.spans[0].categories)
        assertEquals(listOf(PlateCategory.FRUITS), parsed.spans[1].categories)
        assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY), parsed.spans[2].categories)
    }

    @Test
    fun parseItem_stripsLeadingQuantitiesAndPreservesPercentagesAndDiacritics() {
        val parser = MealBalanceParser(loadBundledCatalog())

        val bananas = parser.parseItem("2 medium bananas", ItemType.FOOD)
        assertSpanInvariants(bananas)
        assertEquals(listOf("bananas"), bananas.spans.map { it.text })
        assertEquals(listOf(PlateCategory.FRUITS), bananas.spans.single().categories)

        val avocado = parser.parseItem("1/2 avocado and a drizzle of olive oil", ItemType.FOOD)
        assertSpanInvariants(avocado)
        assertEquals(listOf("avocado", "olive oil"), avocado.spans.map { it.text })
        assertEquals(listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_OILS), avocado.spans[0].categories)
        assertEquals(listOf(PlateCategory.HEALTHY_OILS), avocado.spans[1].categories)

        val wholeWheat = parser.parseItem("100% whole wheat toast", ItemType.FOOD)
        assertSpanInvariants(wholeWheat)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), wholeWheat.spans.single().categories)

        val diacritics = parser.parseItem("Açaí bowl with Jalapeño", ItemType.FOOD)
        assertSpanInvariants(diacritics)
        assertEquals(listOf("Açaí bowl", "Jalapeño"), diacritics.spans.map { it.text })
        assertEquals(listOf(PlateCategory.FRUITS, PlateCategory.WHOLE_GRAINS), diacritics.spans[0].categories)
        assertEquals(listOf(PlateCategory.VEGETABLES), diacritics.spans[1].categories)
    }

    @Test
    fun parseItem_enforcesHarvardHealthyEatingPlateRules() {
        val parser = MealBalanceParser()

        // White potatoes never count as vegetables.
        for (potatoPhrase in listOf("baked potato", "french fries", "mashed potatoes", "hash browns")) {
            val parsed = parser.parseItem(potatoPhrase, ItemType.FOOD)
            assertSpanInvariants(parsed)
            assertEquals(
                "Expected POTATOES for '$potatoPhrase'",
                listOf(PlateCategory.POTATOES),
                parsed.spans.single().categories
            )
            assertFalse(PlateCategory.VEGETABLES in parsed.spans.single().categories)
        }

        // Sweet potato counts as Vegetables, while sweet potato fries are Potatoes.
        val roastedSweetPotato = parser.parseItem("roasted sweet potato", ItemType.FOOD)
        assertSpanInvariants(roastedSweetPotato)
        assertEquals(listOf(PlateCategory.VEGETABLES), roastedSweetPotato.spans.single().categories)

        val sweetPotatoFries = parser.parseItem("sweet potato fries", ItemType.FOOD)
        assertSpanInvariants(sweetPotatoFries)
        assertEquals(listOf(PlateCategory.POTATOES), sweetPotatoFries.spans.single().categories)

        // Whole grains vs refined grains.
        for (wholeGrain in listOf("brown rice", "whole wheat toast", "quinoa", "oatmeal")) {
            val parsed = parser.parseItem(wholeGrain, ItemType.FOOD)
            assertEquals(
                "Expected WHOLE_GRAINS for '$wholeGrain'",
                listOf(PlateCategory.WHOLE_GRAINS),
                parsed.spans.single().categories
            )
        }
        for (refinedGrain in listOf("white rice", "white bread", "croissant", "toast")) {
            val parsed = parser.parseItem(refinedGrain, ItemType.FOOD)
            assertEquals(
                "Expected REFINED_GRAINS for '$refinedGrain'",
                listOf(PlateCategory.REFINED_GRAINS),
                parsed.spans.single().categories
            )
        }

        // Healthy protein vs red/processed meat.
        for (healthyProtein in listOf("grilled salmon", "black beans", "tofu", "veggie burger")) {
            val parsed = parser.parseItem(healthyProtein, ItemType.FOOD)
            assertTrue(
                "Expected HEALTHY_PROTEIN for '$healthyProtein'",
                PlateCategory.HEALTHY_PROTEIN in parsed.spans.single().categories
            )
        }
        val almonds = parser.parseItem("almonds", ItemType.FOOD)
        assertEquals(
            listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS),
            almonds.spans.single().categories
        )

        for (limitMeat in listOf("bacon", "sausage", "steak", "turkey bacon")) {
            val parsed = parser.parseItem(limitMeat, ItemType.FOOD)
            assertEquals(
                "Expected RED_OR_PROCESSED_MEAT for '$limitMeat'",
                listOf(PlateCategory.RED_OR_PROCESSED_MEAT),
                parsed.spans.single().categories
            )
        }

        // Beverages: water/coffee/tea vs juice vs sugary drinks vs alcohol.
        for (healthyDrink in listOf("water", "sparkling water", "black coffee", "unsweetened green tea")) {
            val parsed = parser.parseItem(healthyDrink, ItemType.DRINK)
            assertEquals(
                "Expected HEALTHY_DRINK for '$healthyDrink'",
                listOf(PlateCategory.HEALTHY_DRINK),
                parsed.spans.single().categories
            )
        }
        assertEquals(
            listOf(PlateCategory.FRUIT_JUICE),
            parser.parseItem("orange juice", ItemType.DRINK).spans.single().categories
        )
        for (sugary in listOf("cola", "sweet tea", "iced mocha")) {
            val parsed = parser.parseItem(sugary, ItemType.DRINK)
            assertEquals(
                "Expected SUGARY_DRINK for '$sugary'",
                listOf(PlateCategory.SUGARY_DRINK),
                parsed.spans.single().categories
            )
        }
        assertEquals(
            listOf(PlateCategory.ALCOHOL),
            parser.parseItem("red wine", ItemType.DRINK).spans.single().categories
        )
    }

    @Test
    fun parseItem_unrecognizedClausesRemainUnhighlightedAndReportedAsUnclassified() {
        val parser = MealBalanceParser(loadBundledCatalog())
        val parsed = parser.parseItem("Grilled salmon with mystery secret drizzle", ItemType.FOOD)

        assertSpanInvariants(parsed)
        assertEquals(listOf("Grilled salmon"), parsed.spans.map { it.text })
        assertEquals(listOf("mystery secret drizzle"), parsed.unclassifiedClauses)
    }

    @Test
    fun parseItem_enforcesOverridePrecedenceAcrossAllFiveSources() {
        val customCatalog = listOf(
            FoodCatalogItem(
                id = "toast",
                name = "Toast",
                type = ItemType.FOOD,
                shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
                plateCategories = listOf(PlateCategory.REFINED_GRAINS)
            )
        )
        val parser = MealBalanceParser(customCatalog)

        // 1. Catalog match beats deterministic rule.
        val catalogParsed = parser.parseItem("Toast", ItemType.FOOD, itemId = 1L)
        assertEquals(ParseSource.CATALOG_MATCH, catalogParsed.spans.single().source)
        assertEquals(listOf(PlateCategory.REFINED_GRAINS), catalogParsed.spans.single().categories)

        // 2. Personal phrase rule beats catalog match.
        val personalParsed = parser.parseItem(
            description = "Toast",
            itemType = ItemType.FOOD,
            itemId = 1L,
            overrides = MealBalanceOverrides(
                phraseOverrides = mapOf("toast" to listOf(PlateCategory.WHOLE_GRAINS))
            )
        )
        assertEquals(ParseSource.PERSONAL_PHRASE_RULE, personalParsed.spans.single().source)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), personalParsed.spans.single().categories)

        // 3. Explicit ignore via empty personal phrase rule suppresses highlighting and unclassified warning.
        val ignoredParsed = parser.parseItem(
            description = "Toast",
            itemType = ItemType.FOOD,
            itemId = 1L,
            overrides = MealBalanceOverrides(
                phraseOverrides = mapOf("toast" to emptyList())
            )
        )
        assertTrue(ignoredParsed.spans.isEmpty())
        assertTrue(ignoredParsed.unclassifiedClauses.isEmpty())

        // 4. Per-item USER_OVERRIDE beats personal phrase rule and catalog.
        val userOverrideParsed = parser.parseItem(
            description = "Toast",
            itemType = ItemType.FOOD,
            itemId = 1L,
            overrides = MealBalanceOverrides(
                itemOverrides = mapOf(
                    1L to ItemPlateOverride(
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
        assertEquals(ParseSource.USER_OVERRIDE, userOverrideParsed.spans.single().source)
        assertEquals(listOf(PlateCategory.SWEETS_OR_TREATS), userOverrideParsed.spans.single().categories)

        // 5. Cached ON_DEVICE_AI fills unclassified clauses without overriding catalog/rules.
        val aiDescription = "Toast and grandma's special stew"
        val stewStart = aiDescription.indexOf("grandma's special stew")
        val aiParsed = parser.parseItem(
            description = aiDescription,
            itemType = ItemType.FOOD,
            itemId = 2L,
            overrides = MealBalanceOverrides(
                itemOverrides = mapOf(
                    2L to ItemPlateOverride(
                        spans = listOf(
                            ParsedFoodSpan(
                                startIndex = 0,
                                endIndex = 5,
                                text = "Toast",
                                normalizedPhrase = "toast",
                                categories = listOf(PlateCategory.VEGETABLES),
                                source = ParseSource.ON_DEVICE_AI
                            ),
                            ParsedFoodSpan(
                                startIndex = stewStart,
                                endIndex = aiDescription.length,
                                text = "grandma's special stew",
                                normalizedPhrase = "grandma's special stew",
                                categories = listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_PROTEIN),
                                source = ParseSource.ON_DEVICE_AI
                            )
                        ),
                        source = ParseSource.ON_DEVICE_AI
                    )
                )
            )
        )
        assertSpanInvariants(aiParsed)
        assertEquals(2, aiParsed.spans.size)
        // Toast still resolved by catalog (higher priority than ON_DEVICE_AI).
        assertEquals(ParseSource.CATALOG_MATCH, aiParsed.spans[0].source)
        assertEquals(listOf(PlateCategory.REFINED_GRAINS), aiParsed.spans[0].categories)
        // Unclassified dish resolved by ON_DEVICE_AI.
        assertEquals(ParseSource.ON_DEVICE_AI, aiParsed.spans[1].source)
        assertEquals(listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_PROTEIN), aiParsed.spans[1].categories)
        assertTrue(aiParsed.unclassifiedClauses.isEmpty())
    }

    @Test
    fun parseItem_ngramFallbackHighlightsComponentsInsideLongClauses() {
        val parser = MealBalanceParser(loadBundledCatalog())
        val description = "Pan seared wild salmon over steamed organic broccoli"
        val parsed = parser.parseItem(description, ItemType.FOOD)

        assertSpanInvariants(parsed)
        assertEquals(listOf("wild salmon", "broccoli"), parsed.spans.map { it.text })
        assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN), parsed.spans[0].categories)
        assertEquals(listOf(PlateCategory.VEGETABLES), parsed.spans[1].categories)

        // Multiple unseparated foods in one clause still highlight individually in their own categories.
        val unseparated = parser.parseItem("salmon brown rice broccoli", ItemType.FOOD)
        assertSpanInvariants(unseparated)
        assertEquals(listOf("salmon", "brown rice", "broccoli"), unseparated.spans.map { it.text })
        assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN), unseparated.spans[0].categories)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), unseparated.spans[1].categories)
        assertEquals(listOf(PlateCategory.VEGETABLES), unseparated.spans[2].categories)
    }

    @Test
    fun parseItem_catalogNeutralSeasoningsAndNonFoodStayUnhighlighted() {
        val parser = MealBalanceParser(loadBundledCatalog())
        val parsed = parser.parseItem("Salt", ItemType.FOOD)
        assertTrue(parsed.spans.isEmpty())
        assertTrue(parsed.unclassifiedClauses.isEmpty())
    }
}
