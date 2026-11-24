package fyi.morsel.data.parser

import java.text.Normalizer
import java.util.Locale

/**
 * Pure-Kotlin canonical text normalization, diacritic folding, tokenization, UTF-16 token spans,
 * plural stemming, plural-folded deduplication keys, bounded edit distance, and phrase matching.
 */
object TextNormalizer {
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val WHITESPACE = Regex("\\s+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
    private val WORD_SPAN_REGEX = Regex("[\\p{L}\\p{Nd}]+(?:['’\\-][\\p{L}\\p{Nd}]+)*")
    private const val VOWELS = "aeiou"
    private val ES_ENDINGS = listOf("ches", "shes", "sses", "xes", "zes")
    private val FALSE_PLURAL_ENDINGS = listOf("ss", "us", "is")

    /** Trims, collapses whitespace, strips combining diacritics, and lowercases with [Locale.ROOT]. */
    fun normalize(text: String): String {
        val folded = COMBINING_MARKS.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "")
        return WHITESPACE.replace(folded.trim(), " ").lowercase(Locale.ROOT)
    }

    /** Splits diacritic-folded text into lowercase letter/digit tokens. */
    fun tokens(text: String): List<String> = NON_ALNUM.split(normalize(text)).filter { it.isNotEmpty() }

    /**
     * Returns exact UTF-16 word [TextSpan]s inside [text] (optionally bounded to [range]),
     * preserving internal apostrophes and hyphens (e.g., `"whole-wheat"`, `"grandma's"`).
     */
    fun tokenSpans(text: String, range: IntRange = text.indices): List<TextSpan> {
        if (text.isEmpty() || range.isEmpty()) return emptyList()
        val safeStart = range.first.coerceAtLeast(0)
        val safeEndInclusive = range.last.coerceAtMost(text.length - 1)
        if (safeStart > safeEndInclusive) return emptyList()
        val slice = text.substring(safeStart, safeEndInclusive + 1)
        return WORD_SPAN_REGEX.findAll(slice).map { match ->
            TextSpan(
                startIndex = safeStart + match.range.first,
                endIndex = safeStart + match.range.last + 1
            )
        }.toList()
    }

    /**
     * Expands plural forms into prefix stems so singular and plural queries match either number:
     * `"bananas"` -> `["banana"]`, `"berries"` -> `["berry", "berrie"]`, `"tomatoes"` -> `["tomato"]`.
     * False plurals (`"hummus"`, `"swiss"`, `"couscous"`) remain untouched.
     */
    fun stems(token: String): List<String> = when {
        token.length <= 3 -> listOf(token)
        token.endsWith("ies") -> token.dropLast(3).let { base -> listOf("${base}y", "${base}ie") }
        token.endsWith("oes") || ES_ENDINGS.any { token.endsWith(it) } -> listOf(token.dropLast(2))
        token.endsWith("s") && FALSE_PLURAL_ENDINGS.none { token.endsWith(it) } -> listOf(token.dropLast(1))
        else -> listOf(token)
    }

    /**
     * Plural-folded token key used across Autocomplete, Shopping List, Personal Overrides, and
     * Catalog lookups so `"Blueberries"` and `"Blueberry"` or `"Açaí"` and `"Acai"` unify cleanly.
     */
    fun dedupKey(text: String): String = tokens(text).joinToString(" ") { keyStem(it) }

    /** Returns `true` when every query token starts some word in [candidateTokens] in either number. */
    fun matchesTokens(queryTokens: List<String>, candidateTokens: List<String>): Boolean {
        if (queryTokens.isEmpty() || candidateTokens.isEmpty()) return false
        return queryTokens.all { qToken ->
            val qStems = stems(qToken)
            candidateTokens.any { cToken ->
                qStems.any { stem -> cToken.startsWith(stem) } || cToken.startsWith(qToken)
            }
        }
    }

    /**
     * Plural- and diacritic-aware contiguous word-boundary phrase match.
     * E.g., `"salad"` matches `"Fresh salads"` and `"cafe"` matches `"Café au lait"`, while
     * `"tea"` does NOT match `"steak"`.
     */
    fun containsPhraseMatch(text: String, query: String): Boolean {
        val queryKeys = tokens(query).map(::keyStem)
        if (queryKeys.isEmpty()) return false
        val textKeys = tokens(text).map(::keyStem)
        if (textKeys.size < queryKeys.size) return false

        val lastStart = textKeys.size - queryKeys.size
        for (start in 0..lastStart) {
            var matched = true
            for (offset in queryKeys.indices) {
                if (textKeys[start + offset] != queryKeys[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    /**
     * Returns `true` when [a] and [b] are within Damerau-Levenshtein distance `<= 1`
     * (single substitution, insertion, deletion, or adjacent transposition).
     */
    fun isWithinEditDistanceOne(a: String, b: String): Boolean {
        if (a == b) return true
        val lenDiff = a.length - b.length
        if (lenDiff > 1 || lenDiff < -1) return false

        return when (lenDiff) {
            0 -> isWithinZeroLengthDiffDistanceOne(a, b)
            1 -> isOneDeletionAway(longer = a, shorter = b)
            else -> isOneDeletionAway(longer = b, shorter = a)
        }
    }

    private fun isWithinZeroLengthDiffDistanceOne(a: String, b: String): Boolean {
        var i = 0
        while (i < a.length && a[i] == b[i]) i++
        if (i == a.length) return true
        if (a.regionMatches(i + 1, b, i + 1, a.length - i - 1)) return true
        return i + 1 < a.length &&
            a[i] == b[i + 1] &&
            a[i + 1] == b[i] &&
            a.regionMatches(i + 2, b, i + 2, a.length - i - 2)
    }

    private fun isOneDeletionAway(longer: String, shorter: String): Boolean {
        var i = 0
        var j = 0
        var skipped = false
        while (i < longer.length && j < shorter.length) {
            if (longer[i] == shorter[j]) {
                i++
                j++
            } else {
                if (skipped) return false
                skipped = true
                i++
            }
        }
        return true
    }

    internal fun keyStem(word: String): String = when {
        word.length <= 2 -> word
        word.endsWith("ies") -> word.dropLast(2)
        word.endsWith("ie") -> word.dropLast(1)
        word.endsWith("y") && word[word.length - 2] !in VOWELS -> word.dropLast(1) + "i"
        word.endsWith("oes") -> word.dropLast(2)
        ES_ENDINGS.any { word.endsWith(it) } -> word.dropLast(2)
        word.endsWith("s") && FALSE_PLURAL_ENDINGS.none { word.endsWith(it) } -> word.dropLast(1)
        else -> word
    }
}
