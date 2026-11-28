package fyi.morsel.data.autocomplete

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.parser.UnifiedFoodCatalogIndex
import fyi.morsel.data.shopping.ShoppingCategory
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FoodAutocompleteEngineTest {
    private val now = Instant.parse("2026-11-22T12:00:00Z")

    private val sampleCatalog = listOf(
        FoodCatalogItem(
            id = "jalapeno",
            name = "Jalapeño",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "cafe_au_lait",
            name = "Café au lait",
            type = ItemType.DRINK,
            shoppingCategory = ShoppingCategory.BEVERAGES,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = false,
            popularityTier = 2
        ),
        FoodCatalogItem(
            id = "greek_yogurt",
            name = "Greek yogurt",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
            typicalSlots = setOf(EntrySlot.BREAKFAST, EntrySlot.MORNING_SNACK),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "greek_yogurt_parfait",
            name = "Greek yogurt parfait",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = false,
            popularityTier = 2
        ),
        FoodCatalogItem(
            id = "orange_juice",
            name = "Orange juice",
            type = ItemType.DRINK,
            aliases = listOf("oj"),
            shoppingCategory = ShoppingCategory.BEVERAGES,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "frozen_blueberries",
            name = "Frozen blueberries",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.FROZEN,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "blueberries",
            name = "Blueberries",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "banana",
            name = "Banana",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            typicalSlots = setOf(EntrySlot.BREAKFAST, EntrySlot.MORNING_SNACK),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "banana_bread",
            name = "Banana bread",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = false,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "avocado",
            name = "Avocado",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "coffee",
            name = "Coffee",
            type = ItemType.DRINK,
            shoppingCategory = ShoppingCategory.BEVERAGES,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "water",
            name = "Water",
            type = ItemType.DRINK,
            shoppingCategory = ShoppingCategory.BEVERAGES,
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "warm_water",
            name = "Warm water",
            type = ItemType.DRINK,
            shoppingCategory = ShoppingCategory.BEVERAGES,
            isIngredient = true,
            popularityTier = 2
        ),
        FoodCatalogItem(
            id = "watermelon_juice",
            name = "Watermelon juice",
            type = ItemType.DRINK,
            shoppingCategory = ShoppingCategory.BEVERAGES,
            isIngredient = false,
            popularityTier = 2
        ),
        FoodCatalogItem(
            id = "waffles",
            name = "Waffles",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = false,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "spinach",
            name = "Spinach",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PRODUCE,
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "spinach_omelette",
            name = "Spinach omelette",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.DAIRY_AND_EGGS,
            typicalSlots = setOf(EntrySlot.BREAKFAST),
            isIngredient = false,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "hummus",
            name = "Hummus",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.PANTRY,
            isIngredient = true,
            popularityTier = 3
        ),
        FoodCatalogItem(
            id = "couscous",
            name = "Couscous",
            type = ItemType.FOOD,
            shoppingCategory = ShoppingCategory.BAKERY_AND_GRAINS,
            isIngredient = true,
            popularityTier = 2
        )
    )

    private val index = UnifiedFoodCatalogIndex(sampleCatalog)

    @Test
    fun normalizationDiacriticsAndPluralStemming_handleEdgeCasesCleanly() {
        assertEquals(listOf("banana"), TextNormalizer.stems("bananas"))
        assertEquals(listOf("berry", "berrie"), TextNormalizer.stems("berries"))
        assertEquals(listOf("tomato"), TextNormalizer.stems("tomatoes"))
        assertEquals(listOf("hummus"), TextNormalizer.stems("hummus"))
        assertEquals(listOf("swiss"), TextNormalizer.stems("swiss"))
        assertEquals(listOf("couscous"), TextNormalizer.stems("couscous"))
        assertEquals(TextNormalizer.dedupKey("Blueberries"), TextNormalizer.dedupKey("Blueberry"))

        val jalapenoHits = FoodAutocompleteEngine.suggest(
            rawInput = "jalap",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Jalapeño", jalapenoHits.first().displayText)

        val cafeHits = FoodAutocompleteEngine.suggest(
            rawInput = "cafe",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.DRINK),
            now = now
        )
        assertEquals("Café au lait", cafeHits.first().displayText)

        val pluralHits = FoodAutocompleteEngine.suggest(
            rawInput = "bananas",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Banana", pluralHits.first().displayText)
    }

    @Test
    fun multiTokenAnyOrderAndAliasMatching_returnExpectedSuggestions() {
        val forward = FoodAutocompleteEngine.suggest(
            rawInput = "gr yog",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Greek yogurt", forward.first().displayText)

        val reversed = FoodAutocompleteEngine.suggest(
            rawInput = "yog gr",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Greek yogurt", reversed.first().displayText)

        val aliasHits = FoodAutocompleteEngine.suggest(
            rawInput = "oj",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.DRINK),
            now = now
        )
        assertEquals("Orange juice", aliasHits.first().displayText)
        assertEquals("oj", aliasHits.first().matchedAlias)
    }

    @Test
    fun activeClauseAndLeadingQuantity_preservePrefixesAndNaturalCasing() {
        val compound = FoodAutocompleteEngine.suggest(
            rawInput = "Granola, frozen bl",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Frozen blueberries", compound.first().displayText)
        assertEquals("Granola, frozen blueberries", compound.first().insertText)

        val quantityFood = FoodAutocompleteEngine.suggest(
            rawInput = "2 medium ban",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Banana", quantityFood.first().displayText)
        assertEquals("2 medium banana", quantityFood.first().insertText)

        val quantityDrink = FoodAutocompleteEngine.suggest(
            rawInput = "a cup of cof",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.DRINK),
            now = now
        )
        assertEquals("Coffee", quantityDrink.first().displayText)
        assertEquals("a cup of coffee", quantityDrink.first().insertText)

        // Proper noun ("Greek") keeps capital initial even after a quantity prefix.
        val properNoun = FoodAutocompleteEngine.suggest(
            rawInput = "1 bowl of gr yog",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("1 bowl of Greek yogurt", properNoun.first().insertText)

        // Fraction prefix ("1/2 avo") strips "1/2 " cleanly and inserts "1/2 avocado".
        val fraction = FoodAutocompleteEngine.suggest(
            rawInput = "1/2 avo",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Avocado", fraction.first().displayText)
        assertEquals("1/2 avocado", fraction.first().insertText)

        // Indivisible compound ("mac and ch") does not split on "and".
        val parsedMac = ActiveClauseParser.parse("mac and ch")
        assertEquals("", parsedMac.preservedPrefix)
        assertEquals("mac and ch", parsedMac.query)
    }

    @Test
    fun rankingDeduplicationShorterTieBreakingAndCrossTypeFiltering_followSpec() {
        val personal = listOf(
            PersonalFoodItem(
                description = "blueberry",
                type = ItemType.FOOD,
                useCount = 4,
                lastUsedAt = now.minusSeconds(3_600),
                preferredSlot = EntrySlot.BREAKFAST
            ),
            PersonalFoodItem(
                description = "Banana smoothie bowl",
                type = ItemType.FOOD,
                useCount = 2,
                lastUsedAt = now.minusSeconds(3_600),
                preferredSlot = EntrySlot.BREAKFAST
            )
        )

        // Personal "blueberry" beats and deduplicates catalog "Blueberries" via plural-folded key.
        val blueberryHits = FoodAutocompleteEngine.suggest(
            rawInput = "blueb",
            personalHistory = personal,
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD, slot = EntrySlot.BREAKFAST),
            now = now
        )
        assertEquals("blueberry", blueberryHits.first().displayText)
        assertEquals(FoodAutocompleteSource.PERSONAL, blueberryHits.first().source)
        assertFalse(blueberryHits.any { it.displayText == "Blueberries" })

        // Within catalog exact-prefix tier, shorter plain "Banana" ranks ahead of "Banana bread".
        val bananaHits = FoodAutocompleteEngine.suggest(
            rawInput = "ban",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Banana", bananaHits[0].displayText)
        assertEquals("Banana bread", bananaHits[1].displayText)

        // With >= 3 DRINK matches for "wa", cross-type FOOD item "Waffles" is omitted.
        val drinkWaHits = FoodAutocompleteEngine.suggest(
            rawInput = "wa",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.DRINK),
            now = now
        )
        assertTrue(drinkWaHits.size >= 3)
        assertTrue(drinkWaHits.all { it.type == ItemType.DRINK })
        assertFalse(drinkWaHits.any { it.displayText == "Waffles" })

        // On Shopping List, ingredient "Spinach" gets boosted ahead of composed "Spinach omelette".
        val shoppingHits = FoodAutocompleteEngine.suggest(
            rawInput = "spin",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(surface = FoodAutocompleteSurface.SHOPPING_LIST),
            now = now
        )
        assertEquals("Spinach", shoppingHits.first().displayText)
    }

    @Test
    fun emptyQuerySurfaceBehaviorTypoFallbackAndCategoryLookup_workCleanly() {
        val personal = listOf(
            PersonalFoodItem("Oatmeal", ItemType.FOOD, 5, now.minusSeconds(7_200), EntrySlot.BREAKFAST),
            PersonalFoodItem("Black coffee", ItemType.DRINK, 8, now.minusSeconds(3_600), EntrySlot.BREAKFAST)
        )

        // Empty query returns personal recents on ITEM_EDITOR and MEAL_PLAN, empty on SHOPPING_LIST & GOAL_KEYWORD.
        val editorRecents = FoodAutocompleteEngine.suggest(
            rawInput = "",
            personalHistory = personal,
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(
                itemType = ItemType.FOOD,
                surface = FoodAutocompleteSurface.ITEM_EDITOR
            ),
            now = now
        )
        assertEquals(listOf("Oatmeal"), editorRecents.map { it.displayText })

        assertTrue(
            FoodAutocompleteEngine.suggest(
                rawInput = "",
                personalHistory = personal,
                catalogIndex = index,
                context = FoodAutocompleteQueryContext(surface = FoodAutocompleteSurface.SHOPPING_LIST),
                now = now
            ).isEmpty()
        )
        assertTrue(
            FoodAutocompleteEngine.suggest(
                rawInput = "",
                personalHistory = personal,
                catalogIndex = index,
                context = FoodAutocompleteQueryContext(surface = FoodAutocompleteSurface.GOAL_KEYWORD),
                now = now
            ).isEmpty()
        )

        // Bounded edit-distance <= 1 typo fallback recovers "avacado" -> "Avocado".
        val typoHits = FoodAutocompleteEngine.suggest(
            rawInput = "avacado",
            personalHistory = emptyList(),
            catalogIndex = index,
            context = FoodAutocompleteQueryContext(itemType = ItemType.FOOD),
            now = now
        )
        assertEquals("Avocado", typoHits.first().displayText)

        // Exact plural-folded ShoppingCategory lookup works for both canonical names and aliases.
        assertEquals(ShoppingCategory.PRODUCE, index.lookupShoppingCategory("avocados"))
        assertEquals(ShoppingCategory.BEVERAGES, index.lookupShoppingCategory("OJ"))
        assertNotNull(index.lookupShoppingCategory("Greek yogurt"))
    }
}
