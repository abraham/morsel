package fyi.morsel.data.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiJsonResponseParserTest {
    @Test
    fun stripCodeFenceAndExtractJson_handleFencesProseAndWrappedArrays() {
        val fencedObject = """
            Here is your result:
            ```json
            {"slot": "BREAKFAST", "count": 2}
            ```
        """.trimIndent()
        val obj = AiJsonResponseParser.extractJsonObject(fencedObject)
        assertNotNull(obj)
        assertEquals("\"BREAKFAST\"", obj!!["slot"].toString())

        val wrappedArray = """{"items": [{"phrase": "salmon"}, {"phrase": "quinoa"}]}"""
        val arr = AiJsonResponseParser.extractJsonArray(wrappedArray)
        assertNotNull(arr)
        assertEquals(2, arr!!.size)

        assertNull(AiJsonResponseParser.extractJsonObject("no json here"))
        assertNull(AiJsonResponseParser.extractJsonArray("no array here"))
    }

    @Test
    fun spanAligner_alignsExactNonOverlappingOffsetsAndSupportsCompositeFallback() {
        val description = "Grilled salmon with quinoa and spinach"
        val aligned = SpanAligner.alignPhrases(
            description = description,
            candidates = listOf(
                "grilled salmon" to "PROTEIN",
                "quinoa" to "GRAIN",
                "spinach" to "VEG"
            )
        )
        assertEquals(listOf("Grilled salmon", "quinoa", "spinach"), aligned.map { it.text })
        for (item in aligned) {
            assertEquals(description.substring(item.span.startIndex, item.span.endIndex), item.text)
        }

        // Composite dish where AI decomposes ingredients not literally present in the string.
        val composite = SpanAligner.alignPhrases(
            description = "  Bibimbap  ",
            candidates = listOf("vegetables" to listOf("VEG"), "egg" to listOf("PROTEIN")),
            combineFallbackPayloads = { lists -> lists.flatten().distinct() }
        )
        assertEquals(1, composite.size)
        assertEquals("Bibimbap", composite.single().text)
        assertEquals(listOf("VEG", "PROTEIN"), composite.single().payload)
        assertTrue(SpanAligner.alignPhrases("", listOf("a" to 1)).isEmpty())
    }
}
