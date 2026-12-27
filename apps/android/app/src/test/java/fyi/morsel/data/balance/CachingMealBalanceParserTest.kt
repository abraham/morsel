package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import org.junit.Assert.assertEquals
import org.junit.Test

class CachingMealBalanceParserTest {
    private class CountingParser : MealBalanceParser() {
        var parses = 0

        override fun parseItem(
            description: String,
            itemType: ItemType,
            itemId: Long?,
            overrides: MealBalanceOverrides
        ): ParsedItemBalance {
            parses += 1
            return super.parseItem(description, itemType, itemId, overrides)
        }
    }

    private val counting = CountingParser()
    private val plain = MealBalanceParser()
    private val caching = CachingMealBalanceParser(counting)

    private fun assertMatchesPlain(
        description: String,
        itemType: ItemType = ItemType.FOOD,
        itemId: Long? = 1L,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ) = assertEquals(
        plain.parseItem(description, itemType, itemId, overrides),
        caching.parseItem(description, itemType, itemId, overrides)
    )

    @Test
    fun sameDescription_isParsedOnceAndKeepsEachItemId() {
        assertMatchesPlain("Salmon and broccoli", itemId = 1L)
        assertMatchesPlain("Salmon and broccoli", itemId = 2L)
        assertMatchesPlain("Salmon and broccoli", itemId = null)
        assertEquals(1, counting.parses)

        assertMatchesPlain("Orange juice", ItemType.FOOD)
        assertMatchesPlain("Orange juice", ItemType.DRINK)
        assertEquals(3, counting.parses)
    }

    @Test
    fun itemOverride_reparsesOnlyThatItem() {
        val span = ParsedFoodSpan(
            startIndex = 0,
            endIndex = 5,
            text = "Toast",
            normalizedPhrase = "toast",
            categories = listOf(PlateCategory.SWEETS_OR_TREATS),
            source = ParseSource.USER_OVERRIDE
        )
        val overrides = MealBalanceOverrides(
            itemOverrides = mapOf(1L to ItemPlateOverride(listOf(span), ParseSource.USER_OVERRIDE))
        )
        assertMatchesPlain("Toast", itemId = 1L)
        assertMatchesPlain("Toast", itemId = 1L, overrides = overrides)
        assertMatchesPlain("Toast", itemId = 2L, overrides = overrides)
        assertEquals(2, counting.parses)

        assertMatchesPlain("Toast", itemId = 1L)
        assertEquals(2, counting.parses)
    }

    @Test
    fun phraseOverrides_reparseOnlyWhenTheirContentChanges() {
        fun phrases(category: PlateCategory) =
            MealBalanceOverrides(phraseOverrides = mapOf("toast" to listOf(category)))

        assertMatchesPlain("Toast")
        assertMatchesPlain("Toast", overrides = phrases(PlateCategory.WHOLE_GRAINS))
        assertEquals(2, counting.parses)

        // Every database emission creates a new map, even when nothing in it changed.
        assertMatchesPlain("Toast", overrides = phrases(PlateCategory.WHOLE_GRAINS))
        assertEquals(2, counting.parses)

        assertMatchesPlain("Toast", overrides = phrases(PlateCategory.VEGETABLES))
        assertEquals(3, counting.parses)
    }

    @Test
    fun cache_staysCorrectAfterReachingItsLimit() {
        val small = CachingMealBalanceParser(counting, maxItems = 2)
        val descriptions = listOf("Toast", "Salmon", "Broccoli", "Toast")
        assertEquals(
            descriptions.map { plain.parseItem(it) },
            descriptions.map { small.parseItem(it) }
        )
        assertEquals(4, counting.parses)
    }
}
