package fyi.morsel.data.parser

import java.util.Locale

internal data class ActiveClauseSlice(
    val outerPrefixEnd: Int,
    val clauseStart: Int,
    val clauseEnd: Int,
    val isContinuationClause: Boolean
)

/**
 * Lossless, span-preserving clause segmenter.
 *
 * Uses range masking (never string mutation) to protect indivisible culinary compounds
 * (`"mac and cheese"`, `"peanut butter and jelly"`, `"half and half"`, etc.) while splitting
 * multi-item descriptions on punctuation and connector words with exact UTF-16 [TextSpan] offsets.
 */
object ClauseSegmenter {
    private val FULL_SEPARATOR_REGEX = Regex(
        "(?:[,;\\n+&]|(?i)\\b(?:topped\\s+with|served\\s+with|and|with|over|on|plus)\\b)"
    )
    private val ACTIVE_SEPARATOR_REGEX = Regex(
        "(?:[,;\\n+]\\s*|\\s+(?:and|with|&)\\s+)",
        RegexOption.IGNORE_CASE
    )

    // Culinary compounds whose "and" is part of a single dish name rather than two separate foods.
    internal val INDIVISIBLE_COMPOUNDS: List<String> = listOf(
        "peanut butter and jelly",
        "macaroni and cheese",
        "strawberries and cream",
        "biscuits and gravy",
        "peaches and cream",
        "cookies and cream",
        "bread and butter",
        "oil and vinegar",
        "salt and pepper",
        "mac and cheese",
        "fish and chips",
        "bangers and mash",
        "half and half",
        "surf and turf",
        "pb and j"
    )

    // Partial compound stems protected in ACTIVE_CLAUSE_ONLY mode so typing "mac and ch" stays intact.
    private val ACTIVE_COMPOUND_PREFIXES: List<String> = listOf(
        "peanut butter and ",
        "macaroni and ",
        "strawberries and ",
        "biscuits and ",
        "peaches and ",
        "cookies and ",
        "bread and ",
        "oil and ",
        "salt and ",
        "mac and ",
        "fish and ",
        "bangers and ",
        "half and ",
        "surf and ",
        "pb and "
    )

    /** Segments [rawText] into trimmed non-empty clause [TextSpan]s preserving exact UTF-16 offsets. */
    fun segmentFull(rawText: String): List<TextSpan> {
        if (rawText.isBlank()) return emptyList()
        val protectedRanges = findProtectedCompoundRanges(rawText)
        val separatorRanges = FULL_SEPARATOR_REGEX.findAll(rawText)
            .map { it.range }
            .filter { sep -> protectedRanges.none { comp -> sep.first >= comp.first && sep.last <= comp.last } }
            .toList()

        val results = ArrayList<TextSpan>(separatorRanges.size + 1)
        var cursor = 0
        for (sep in separatorRanges) {
            trimClauseSpan(rawText, cursor, sep.first - 1)?.let { results += it }
            cursor = sep.last + 1
        }
        trimClauseSpan(rawText, cursor, rawText.length - 1)?.let { results += it }
        return results
    }

    /**
     * Extracts the active trailing clause up to [cursorOffset] (defaults to end of [rawText]) for
     * keystroke autocomplete while protecting both complete and in-progress indivisible compounds.
     */
    internal fun extractActiveClause(rawText: String, cursorOffset: Int? = null): ActiveClauseSlice {
        val windowEnd = (cursorOffset ?: rawText.length).coerceIn(0, rawText.length)
        if (windowEnd == 0) {
            return ActiveClauseSlice(
                outerPrefixEnd = 0,
                clauseStart = 0,
                clauseEnd = 0,
                isContinuationClause = false
            )
        }

        val window = rawText.substring(0, windowEnd)
        val protectedRanges = findProtectedCompoundRanges(window, includeActivePrefixes = true)
        val lastSep = ACTIVE_SEPARATOR_REGEX.findAll(window)
            .map { it.range }
            .filter { sep -> protectedRanges.none { comp -> sep.first >= comp.first && sep.last <= comp.last } }
            .lastOrNull()

        val outerPrefixEnd = if (lastSep != null) lastSep.last + 1 else 0
        var clauseStart = outerPrefixEnd
        while (clauseStart < windowEnd && window[clauseStart].isWhitespace()) {
            clauseStart++
        }
        return ActiveClauseSlice(
            outerPrefixEnd = outerPrefixEnd,
            clauseStart = clauseStart,
            clauseEnd = windowEnd,
            isContinuationClause = outerPrefixEnd > 0
        )
    }

    private val UNICODE_FRACTIONS = setOf('½', '¼', '¾', '⅓', '⅔')

    internal fun trimClauseSpan(text: String, rawStart: Int, rawEndInclusive: Int): TextSpan? {
        var start = rawStart.coerceAtLeast(0)
        var end = rawEndInclusive.coerceAtMost(text.length - 1)
        while (start <= end && !text[start].isLetterOrDigit() && text[start] !in UNICODE_FRACTIONS) {
            start++
        }
        while (end >= start && !text[end].isLetterOrDigit() && text[end] != '%') {
            end--
        }
        return if (start <= end) TextSpan(startIndex = start, endIndex = end + 1) else null
    }

    private fun findProtectedCompoundRanges(text: String, includeActivePrefixes: Boolean = false): List<IntRange> {
        val lower = text.lowercase(Locale.ROOT)
        val ranges = ArrayList<IntRange>()
        for (compound in INDIVISIBLE_COMPOUNDS) {
            var idx = lower.indexOf(compound)
            while (idx >= 0) {
                val end = idx + compound.length
                val beforeOk = idx == 0 || !lower[idx - 1].isLetterOrDigit()
                val afterOk = end == lower.length || !lower[end].isLetterOrDigit()
                if (beforeOk && afterOk) {
                    ranges += idx until end
                }
                idx = lower.indexOf(compound, idx + 1)
            }
        }
        if (includeActivePrefixes) {
            for (prefix in ACTIVE_COMPOUND_PREFIXES) {
                var idx = lower.indexOf(prefix)
                while (idx >= 0) {
                    val beforeOk = idx == 0 || !lower[idx - 1].isLetterOrDigit()
                    if (beforeOk) {
                        ranges += idx until (idx + prefix.length)
                    }
                    idx = lower.indexOf(prefix, idx + 1)
                }
            }
        }
        return ranges
    }
}
