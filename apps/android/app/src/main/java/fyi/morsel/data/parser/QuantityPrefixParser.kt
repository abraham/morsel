package fyi.morsel.data.parser

import java.util.Locale

internal data class ExtractedQuantityClause(val foodSpan: TextSpan?, val quantityPrefix: QuantityPrefix?)

/**
 * Extracts leading casual quantities, fractions, size/unit words, `"of"`, and multi-word lead-ins
 * (`"2 medium "`, `"1/2 "`, `"a cup of "`, `"a drizzle of "`, `"side of "`) while preserving exact
 * UTF-16 offsets and leaving percentage qualifiers (`"100% whole wheat"`) untouched.
 */
object QuantityPrefixParser {
    private val LEAD_IN_PREFIX_REGEX = Regex(
        """(?i)^(?:(?:a|an|some)\s+)?(side|drizzle|splash|dash|pinch|handful|bowl|cup|glass|mug|plate|slice|slices|piece|pieces|scoop|scoops|serving|servings|can|bottle)\s+of\s+"""
    )

    // Fraction (\d+/\d+) MUST precede decimal/integer (\d+(?:[.,]\d+)?) so "1/2 avocado" matches "1/2".
    // Unicode fractions are matched without \b because they are not regex word characters.
    private val QUANTITY_PREFIX_REGEX = Regex(
        """(?i)^((?:\d+/\d+|\d+(?:[.,]\d+)?|a|an|one|two|three|four|five|six|half|some)\b|[½¼¾⅓⅔])"""
    )

    private val UNIT_WORDS = setOf(
        "small",
        "medium",
        "large",
        "big",
        "little",
        "cup",
        "cups",
        "slice",
        "slices",
        "tbsp",
        "tsp",
        "tablespoon",
        "tablespoons",
        "teaspoon",
        "teaspoons",
        "piece",
        "pieces",
        "bowl",
        "bowls",
        "glass",
        "glasses",
        "bottle",
        "bottles",
        "can",
        "cans",
        "serving",
        "servings",
        "oz",
        "g",
        "gram",
        "grams",
        "handful",
        "scoop",
        "scoops",
        "mug",
        "plate",
        "bunch",
        "drizzle",
        "splash"
    )

    /**
     * Strips up to two chained leading prefixes inside [clauseSpan].
     *
     * When [allowEmptyFood] is `false` (default for full analysis), a clause consisting only of a
     * quantity (e.g., `"2 cups"`) keeps [clauseSpan] intact as `foodSpan` with `quantityPrefix = null`.
     * When `true` (autocomplete active-clause mode), returns `foodSpan = null` and the full prefix
     * when the user has typed `"2 cups "` and not started the food word yet.
     */
    internal fun extract(
        rawText: String,
        clauseSpan: TextSpan,
        allowEmptyFood: Boolean = false
    ): ExtractedQuantityClause {
        var cursor = clauseSpan.startIndex
        val endExclusive = clauseSpan.endIndex
        var capturedAmount: String? = null
        var capturedUnit: String? = null

        repeat(2) {
            if (cursor >= endExclusive) return@repeat
            val sub = rawText.substring(cursor, endExclusive)
            val step = matchSinglePrefix(sub, allowEmptyRemainder = allowEmptyFood) ?: return@repeat
            val nextCursor = cursor + step.length
            if (!allowEmptyFood && nextCursor >= endExclusive) return@repeat
            if (capturedAmount == null && step.amountText != null) capturedAmount = step.amountText
            if (capturedUnit == null && step.unitText != null) capturedUnit = step.unitText
            cursor = nextCursor
            while (cursor < endExclusive && rawText[cursor].isWhitespace()) cursor++
        }

        val hasPrefix = cursor > clauseSpan.startIndex
        val prefix = if (hasPrefix) {
            val prefixSpan = TextSpan(clauseSpan.startIndex, cursor)
            QuantityPrefix(
                span = prefixSpan,
                rawText = prefixSpan.slice(rawText),
                amountText = capturedAmount,
                unitText = capturedUnit
            )
        } else {
            null
        }

        if (cursor >= endExclusive) {
            return if (allowEmptyFood) {
                ExtractedQuantityClause(foodSpan = null, quantityPrefix = prefix)
            } else {
                ExtractedQuantityClause(foodSpan = clauseSpan, quantityPrefix = null)
            }
        }

        val foodSpan = when {
            !hasPrefix -> clauseSpan
            allowEmptyFood -> TextSpan(cursor, endExclusive)
            else -> ClauseSegmenter.trimClauseSpan(rawText, cursor, endExclusive - 1) ?: clauseSpan
        }
        return ExtractedQuantityClause(foodSpan = foodSpan, quantityPrefix = prefix)
    }

    private data class PrefixStep(val length: Int, val amountText: String?, val unitText: String?)

    private fun matchSinglePrefix(text: String, allowEmptyRemainder: Boolean): PrefixStep? {
        val lowerText = text.lowercase(Locale.ROOT)
        if (ClauseSegmenter.INDIVISIBLE_COMPOUNDS.any { compound ->
                lowerText == compound ||
                    (lowerText.startsWith(compound) && !lowerText[compound.length].isLetterOrDigit())
            }
        ) {
            return null
        }

        val leadIn = LEAD_IN_PREFIX_REGEX.find(text)
        if (leadIn != null) {
            val len = leadIn.range.last + 1
            val hasRemainder = len < text.length && text.substring(len).isNotBlank()
            if (hasRemainder || allowEmptyRemainder) {
                return PrefixStep(length = len, amountText = null, unitText = leadIn.groupValues[1])
            }
        }

        val qty = QUANTITY_PREFIX_REGEX.find(text) ?: return null
        val afterQty = qty.range.last + 1
        // Guard against percentages like "100% whole wheat" and require whitespace after the quantity.
        if (afterQty >= text.length || text[afterQty] == '%' || !text[afterQty].isWhitespace()) return null

        var cursor = skipSpaces(text, afterQty)
        var unitText: String? = null

        if (cursor < text.length) {
            val unitEnd = nextWordEnd(text, cursor)
            val candidateUnit = text.substring(cursor, unitEnd)
            if (candidateUnit.lowercase(Locale.ROOT) in UNIT_WORDS &&
                (unitEnd == text.length || text[unitEnd].isWhitespace())
            ) {
                val afterUnit = skipSpaces(text, unitEnd)
                if (afterUnit >= text.length && !allowEmptyRemainder) return null
                unitText = candidateUnit
                cursor = afterUnit
            }
        }

        if (cursor < text.length) {
            val ofEnd = nextWordEnd(text, cursor)
            if (text.substring(cursor, ofEnd).equals("of", ignoreCase = true) &&
                ofEnd < text.length &&
                text[ofEnd].isWhitespace()
            ) {
                val afterOf = skipSpaces(text, ofEnd)
                if (afterOf < text.length || allowEmptyRemainder) {
                    cursor = afterOf
                }
            }
        }

        val hasRemainder = cursor < text.length && text.substring(cursor).isNotBlank()
        if (!hasRemainder && !allowEmptyRemainder) return null
        return PrefixStep(length = cursor, amountText = qty.groupValues[1], unitText = unitText)
    }

    private fun skipSpaces(text: String, start: Int): Int {
        var i = start
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun nextWordEnd(text: String, start: Int): Int {
        var i = start
        while (i < text.length && !text[i].isWhitespace()) i++
        return i
    }
}
