package fyi.morsel.data.autocomplete

import java.text.Normalizer
import java.util.Locale

/**
 * Pure-Kotlin text normalization, diacritic folding, tokenization, plural stemming, plural-folded
 * deduplication keys, and bounded edit-distance matching for food autocomplete.
 */
object FoodTextNormalizer {
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val WHITESPACE = Regex("\\s+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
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
     * Plural-folded token key used to deduplicate Personal and Catalog entries so users never see
     * both `"Blueberries"` and `"Blueberry"` side-by-side.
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
        // Single substitution.
        if (a.regionMatches(i + 1, b, i + 1, a.length - i - 1)) return true
        // Adjacent transposition.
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

    private fun keyStem(word: String): String = when {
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
