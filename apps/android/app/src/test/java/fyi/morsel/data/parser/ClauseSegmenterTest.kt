package fyi.morsel.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClauseSegmenterTest {
    @Test
    fun segmentFull_preservesExactOffsetsAndProtectsIndivisibleCompoundsOnly() {
        val text = "Mac and cheese, apple and peanut butter, and oil and vinegar"
        val spans = ClauseSegmenter.segmentFull(text)

        assertEquals(
            listOf("Mac and cheese", "apple", "peanut butter", "oil and vinegar"),
            spans.map { it.slice(text) }
        )
        for (span in spans) {
            assertEquals(text.substring(span.startIndex, span.endIndex), span.slice(text))
        }
    }

    @Test
    fun segmentFull_splitsDecomposablePairsAndConnectorPhrases() {
        val text = "Grilled salmon over brown rice topped with roasted broccoli"
        val spans = ClauseSegmenter.segmentFull(text)
        assertEquals(listOf("Grilled salmon", "brown rice", "roasted broccoli"), spans.map { it.slice(text) })

        val beansAndRice = "Rice and beans + side salad"
        assertEquals(
            listOf("Rice", "beans", "side salad"),
            ClauseSegmenter.segmentFull(beansAndRice).map { it.slice(beansAndRice) }
        )
    }

    @Test
    fun extractActiveClause_supportsMidStringCursorAndProtectsInProgressCompounds() {
        // Mid-string cursor inside "Granola, frozen bl, and yogurt" (cursor right after "bl").
        val midText = "Granola, frozen bl, and yogurt"
        val cursor = midText.indexOf("bl") + 2
        val midSlice = ClauseSegmenter.extractActiveClause(midText, cursorOffset = cursor)
        assertEquals("frozen bl", midText.substring(midSlice.clauseStart, midSlice.clauseEnd))
        assertTrue(midSlice.isContinuationClause)

        // In-progress indivisible compound does not split on "and".
        val macInput = "mac and ch"
        val macSlice = ClauseSegmenter.extractActiveClause(macInput)
        assertEquals("mac and ch", macInput.substring(macSlice.clauseStart, macSlice.clauseEnd))
        assertFalse(macSlice.isContinuationClause)
    }

    @Test
    fun segmentFull_handlesBlankAndPunctuationOnlyWithoutThrowing() {
        assertTrue(ClauseSegmenter.segmentFull("").isEmpty())
        assertTrue(ClauseSegmenter.segmentFull("   ").isEmpty())
        assertTrue(ClauseSegmenter.segmentFull(",,, ;;; ---").isEmpty())
    }
}
