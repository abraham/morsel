package fyi.morsel.data.autocomplete

import fyi.morsel.data.parser.ItemTextPipeline
import java.util.Locale

/**
 * Result of splitting a raw text input into the preserved prefix (prior clauses + optional casual
 * quantity/unit prefix) and the active search fragment to match against food names.
 */
data class ParsedAutocompleteInput(
    val preservedPrefix: String,
    val query: String,
    val isContinuationClause: Boolean,
    val hasQuantityPrefix: Boolean
) {
    /**
     * Reconstructs the full field value when [suggestionText] is chosen, preserving prior clauses,
     * leading quantities, and natural sentence casing.
     */
    fun buildInsertText(suggestionText: String): String {
        if (preservedPrefix.isEmpty()) return suggestionText
        val adjusted = if (shouldLowercaseInitial(suggestionText)) {
            suggestionText.replaceFirstChar { it.lowercase(Locale.ROOT) }
        } else {
            suggestionText
        }
        return preservedPrefix + adjusted
    }

    private fun shouldLowercaseInitial(text: String): Boolean {
        if (text.isEmpty() || !text[0].isUpperCase()) return false
        // Keep acronyms (e.g. "IPA", "BLT") and multi-uppercase words untouched.
        if (text.length >= 2 && text[1].isUpperCase()) return false
        val firstWord = text.substringBefore(' ').substringBefore('-')
        if (firstWord in PROPER_NOUN_FIRST_WORDS) return false
        return isContinuationClause || hasQuantityPrefix
    }

    companion object {
        private val PROPER_NOUN_FIRST_WORDS = setOf(
            "American",
            "Asian",
            "Belgian",
            "Boston",
            "Caesar",
            "California",
            "Canadian",
            "Chinese",
            "Cuban",
            "Dutch",
            "English",
            "French",
            "German",
            "Greek",
            "Hawaiian",
            "Indian",
            "Irish",
            "Italian",
            "Jamaican",
            "Japanese",
            "Korean",
            "Mediterranean",
            "Mexican",
            "Moroccan",
            "New",
            "Peruvian",
            "Philly",
            "Scottish",
            "Singapore",
            "Spanish",
            "Swedish",
            "Swiss",
            "Szechuan",
            "Taiwanese",
            "Thai",
            "Turkish",
            "Vietnamese"
        )
    }
}

/**
 * Adapter over [ItemTextPipeline] (`ParseMode.ACTIVE_CLAUSE_ONLY`) extracting the active trailing
 * clause and optional casual quantity/unit prefix for keystroke autocomplete.
 */
object ActiveClauseParser {
    private val activePipeline = ItemTextPipeline()

    fun parse(rawInput: String, cursorOffset: Int? = null): ParsedAutocompleteInput {
        if (rawInput.isBlank()) {
            return ParsedAutocompleteInput(
                preservedPrefix = "",
                query = "",
                isContinuationClause = false,
                hasQuantityPrefix = false
            )
        }
        val parsed = activePipeline.parseActiveClause(rawText = rawInput, cursorOffset = cursorOffset)
        return ParsedAutocompleteInput(
            preservedPrefix = parsed.activeClausePrefix,
            query = parsed.activeClauseQuery,
            isContinuationClause = parsed.activeClauseIsContinuation,
            hasQuantityPrefix = parsed.activeClauseHasQuantityPrefix
        )
    }
}
