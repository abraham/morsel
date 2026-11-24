package fyi.morsel.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuantityPrefixParserTest {
    @Test
    fun extract_stripsFractionsUnicodeFractionsUnitsLeadInsAndChainedPrefixes() {
        val fraction = "1/2 avocado"
        val fracResult = QuantityPrefixParser.extract(fraction, TextSpan(0, fraction.length))
        assertEquals("avocado", fracResult.foodSpan!!.slice(fraction))
        assertEquals("1/2 ", fracResult.quantityPrefix!!.rawText)
        assertEquals("1/2", fracResult.quantityPrefix.amountText)

        val unicodeFraction = "½ cup of rolled oats"
        val uniResult = QuantityPrefixParser.extract(unicodeFraction, TextSpan(0, unicodeFraction.length))
        assertEquals("rolled oats", uniResult.foodSpan!!.slice(unicodeFraction))
        assertEquals("½", uniResult.quantityPrefix!!.amountText)
        assertEquals("cup", uniResult.quantityPrefix.unitText)

        val medium = "2 medium bananas"
        val medResult = QuantityPrefixParser.extract(medium, TextSpan(0, medium.length))
        assertEquals("bananas", medResult.foodSpan!!.slice(medium))
        assertEquals("2", medResult.quantityPrefix!!.amountText)
        assertEquals("medium", medResult.quantityPrefix.unitText)

        val leadIn = "a drizzle of olive oil"
        val leadResult = QuantityPrefixParser.extract(leadIn, TextSpan(0, leadIn.length))
        assertEquals("olive oil", leadResult.foodSpan!!.slice(leadIn))

        val chained = "a side of 2 cups of spinach"
        val chainResult = QuantityPrefixParser.extract(chained, TextSpan(0, chained.length))
        assertEquals("spinach", chainResult.foodSpan!!.slice(chained))
    }

    @Test
    fun extract_preservesPercentagesAndHandlesQuantityOnlyInputSafely() {
        val pct = "100% whole wheat toast"
        val pctResult = QuantityPrefixParser.extract(pct, TextSpan(0, pct.length))
        assertEquals("100% whole wheat toast", pctResult.foodSpan!!.slice(pct))
        assertNull(pctResult.quantityPrefix)

        // Indivisible compounds starting with quantity words stay intact.
        val halfAndHalf = "Half and half"
        val halfResult = QuantityPrefixParser.extract(halfAndHalf, TextSpan(0, halfAndHalf.length))
        assertEquals("Half and half", halfResult.foodSpan!!.slice(halfAndHalf))
        assertNull(halfResult.quantityPrefix)

        // Full mode never empties a quantity-only clause.
        val qtyOnly = "2 cups "
        val fullRes = QuantityPrefixParser.extract(qtyOnly, TextSpan(0, qtyOnly.length), allowEmptyFood = false)
        assertEquals(qtyOnly, fullRes.foodSpan!!.slice(qtyOnly))
        assertNull(fullRes.quantityPrefix)

        // Autocomplete mode exposes empty remainder with preserved prefix.
        val activeRes = QuantityPrefixParser.extract(qtyOnly, TextSpan(0, qtyOnly.length), allowEmptyFood = true)
        assertNull(activeRes.foodSpan)
        assertEquals("2 cups ", activeRes.quantityPrefix!!.rawText)
    }
}
