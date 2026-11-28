package fyi.morsel.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextNormalizerTest {
    @Test
    fun normalizeAndTokens_foldDiacriticsWhitespaceAndCase() {
        assertEquals("acai bowl", TextNormalizer.normalize("  Açaí   Bowl  "))
        assertEquals("jalapeno", TextNormalizer.normalize("Jalapeño"))
        assertEquals(listOf("cafe", "au", "lait"), TextNormalizer.tokens("Café au lait!"))
    }

    @Test
    fun tokenSpans_preserveExactUtf16OffsetsIncludingHyphensAndApostrophes() {
        val text = "Grandma's whole-wheat toast & açaí"
        val spans = TextNormalizer.tokenSpans(text)
        assertEquals(listOf("Grandma's", "whole-wheat", "toast", "açaí"), spans.map { it.slice(text) })
        for (span in spans) {
            assertEquals(text.substring(span.startIndex, span.endIndex), span.slice(text))
        }
    }

    @Test
    fun stemsAndDedupKey_foldPluralsWhileProtectingFalsePlurals() {
        assertEquals(listOf("banana"), TextNormalizer.stems("bananas"))
        assertEquals(listOf("berry", "berrie"), TextNormalizer.stems("berries"))
        assertEquals(listOf("tomato"), TextNormalizer.stems("tomatoes"))
        assertEquals(listOf("hummus"), TextNormalizer.stems("hummus"))
        assertEquals(listOf("swiss"), TextNormalizer.stems("swiss"))
        assertEquals(listOf("couscous"), TextNormalizer.stems("couscous"))

        assertEquals(TextNormalizer.dedupKey("Frozen blueberries"), TextNormalizer.dedupKey("frozen blueberry"))
        assertEquals(TextNormalizer.dedupKey("Açaí"), TextNormalizer.dedupKey("Acai"))
    }

    @Test
    fun containsPhraseMatch_handlesPluralsDiacriticsAndWordBoundaries() {
        assertTrue(TextNormalizer.containsPhraseMatch("Fresh garden salads", "salad"))
        assertTrue(TextNormalizer.containsPhraseMatch("Café au lait", "cafe"))
        assertTrue(TextNormalizer.containsPhraseMatch("2 medium bananas with oats", "medium banana"))
        assertFalse(TextNormalizer.containsPhraseMatch("Ribeye steak", "tea"))
        assertFalse(TextNormalizer.containsPhraseMatch("Green tea", "green tea latte"))
    }

    @Test
    fun isWithinEditDistanceOne_checksSingleSubstitutionInsertionDeletionAndTransposition() {
        assertTrue(TextNormalizer.isWithinEditDistanceOne("salmon", "samon"))
        assertTrue(TextNormalizer.isWithinEditDistanceOne("salmon", "slamno").not())
        assertTrue(TextNormalizer.isWithinEditDistanceOne("salmon", "samln").not())
        assertTrue(TextNormalizer.isWithinEditDistanceOne("quinoa", "qiunoa"))
        assertTrue(TextNormalizer.isWithinEditDistanceOne("toast", "toasts"))
    }
}
