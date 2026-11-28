package fyi.morsel.ui.balance

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.ParsedItemBalance
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.balance.SlotBalanceSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MealBalanceOutputTransformationTest {

    private fun parsedItem(description: String, vararg spans: ParsedFoodSpan): ParsedItemBalance = ParsedItemBalance(
        itemId = null,
        itemType = ItemType.FOOD,
        description = description,
        spans = spans.toList(),
        unclassifiedClauses = emptyList()
    )

    @Test
    fun findParsedItem_matchesExactAndInFlightDebouncedEdits() {
        val salmonSpan = ParsedFoodSpan(
            startIndex = 0,
            endIndex = 6,
            text = "Salmon",
            normalizedPhrase = "salmon",
            categories = listOf(PlateCategory.HEALTHY_PROTEIN),
            source = ParseSource.CATALOG_MATCH
        )
        val summary = MealBalanceCalculator.evaluateSlot(
            slot = EntrySlot.DINNER,
            parsedItems = listOf(
                parsedItem("Salmon, broc", salmonSpan),
                parsedItem("Brown rice")
            )
        )

        // Exact match at position
        assertEquals("Salmon, broc", summary.findParsedItem(0, "Salmon, broc")?.description)
        // User continued typing before debounce fired
        assertEquals("Salmon, broc", summary.findParsedItem(0, "Salmon, broccoli")?.description)
        // User backspaced before debounce fired
        assertEquals("Salmon, broc", summary.findParsedItem(0, "Salmon")?.description)
        // Blank item returns null
        assertNull(summary.findParsedItem(0, "   "))
        // Fallback when list shifted mid-debounce
        assertEquals("Brown rice", summary.findParsedItem(0, "Brown rice")?.description)
    }

    @Test
    fun findParsedItem_returnsNullWhenSummaryIsNull() {
        val summary: SlotBalanceSummary? = null
        assertNull(summary.findParsedItem(0, "Oatmeal"))
    }
}
