package fyi.morsel.data.ai

import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.PlateCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MealBalanceAiParserTest {
    @Test
    fun responseParser_alignsValidSpansAndRejectsUnknownCategories() {
        val description = "Grilled salmon with brown rice and steamed broccoli"
        val raw = """
            ```json
            [
              {"phrase": "Grilled salmon", "categories": ["HEALTHY_PROTEIN", "NOT_A_REAL_CATEGORY"]},
              {"phrase": "brown rice", "categories": ["WHOLE_GRAINS"]},
              {"phrase": "broccoli", "categories": ["VEGETABLES"]}
            ]
            ```
        """.trimIndent()

        val result = MealBalanceAiResponseParser.parse(raw, description)
        assertTrue(result is MealBalanceAiResult.Success)
        val spans = (result as MealBalanceAiResult.Success).spans
        assertEquals(listOf("Grilled salmon", "brown rice", "broccoli"), spans.map { it.text })
        assertEquals(listOf(PlateCategory.HEALTHY_PROTEIN), spans[0].categories)
        assertEquals(listOf(PlateCategory.WHOLE_GRAINS), spans[1].categories)
        assertEquals(listOf(PlateCategory.VEGETABLES), spans[2].categories)
        assertTrue(spans.all { it.source == ParseSource.ON_DEVICE_AI })
        for (span in spans) {
            assertEquals(description.substring(span.startIndex, span.endIndex), span.text)
        }
    }

    @Test
    fun responseParser_attachesDecomposedCompositeDishCategoriesToFullSpan() {
        val description = "Grandma's minestrone"
        val raw = """
            [
              {"phrase": "vegetables", "categories": ["VEGETABLES"]},
              {"phrase": "beans", "categories": ["HEALTHY_PROTEIN"]},
              {"phrase": "pasta", "categories": ["REFINED_GRAINS"]}
            ]
        """.trimIndent()

        val result = MealBalanceAiResponseParser.parse(raw, description)
        assertTrue(result is MealBalanceAiResult.Success)
        val span = (result as MealBalanceAiResult.Success).spans.single()
        assertEquals("Grandma's minestrone", span.text)
        assertEquals(
            listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_PROTEIN, PlateCategory.REFINED_GRAINS),
            span.categories
        )
    }

    @Test
    fun responseParser_returnsFailedOnMalformedOrInvalidOutput() {
        assertEquals(MealBalanceAiResult.Failed, MealBalanceAiResponseParser.parse("not json", "Soup"))
        assertEquals(
            MealBalanceAiResult.Failed,
            MealBalanceAiResponseParser.parse("""[{"phrase":"Soup","categories":["BOGUS"]}]""", "Soup")
        )
        assertEquals(MealBalanceAiResult.Failed, MealBalanceAiResponseParser.parse("[]", "Soup"))
    }
}
