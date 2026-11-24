package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory

enum class ParseMode {
    /** Stages 1–3 only (cursor-aware active clause extraction for keystroke autocomplete). */
    ACTIVE_CLAUSE_ONLY,

    /** Stages 1–4 (full clause segmentation, quantity stripping, and entity resolution). */
    FULL_ANALYSIS
}

/**
 * Inclusive-start, exclusive-end UTF-16 slice in the original `rawText`.
 */
data class TextSpan(val startIndex: Int, val endIndex: Int) {
    init {
        require(startIndex >= 0 && endIndex > startIndex) {
            "TextSpan must satisfy 0 <= startIndex < endIndex (got $startIndex..<$endIndex)"
        }
    }

    val length: Int
        get() = endIndex - startIndex

    fun slice(source: String): String = source.substring(startIndex, endIndex)
}

data class QuantityPrefix(
    val span: TextSpan,
    val rawText: String,
    val amountText: String? = null,
    val unitText: String? = null
)

/**
 * One segmented clause of an item description with exact UTF-16 offsets for both the raw clause
 * and the food-noun portion after stripping leading quantities, units, bullets, or filler lead-ins.
 */
data class ParsedClause(
    val clauseSpan: TextSpan,
    val foodSpan: TextSpan,
    val quantityPrefix: QuantityPrefix?,
    val rawFoodText: String,
    val normalizedFood: String,
    val dedupKey: String,
    val isContinuationClause: Boolean
)

/**
 * One resolved food/drink mention inside `rawText`, carrying unified metadata for every consumer.
 */
data class ResolvedFoodSpan(
    val span: TextSpan,
    val text: String,
    val normalizedPhrase: String,
    val dedupKey: String,
    val catalogItemId: String?,
    val inferredType: ItemType,
    val shoppingCategory: ShoppingCategory,
    val plateCategories: List<PlateCategory>,
    val source: ParseSource
)

data class DeterministicFoodClassification(
    val inferredType: ItemType,
    val shoppingCategory: ShoppingCategory,
    val plateCategories: List<PlateCategory>
)

data class ItemParseRequest(
    val rawText: String,
    val itemType: ItemType = ItemType.FOOD,
    val mode: ParseMode = ParseMode.FULL_ANALYSIS,
    val cursorOffset: Int? = null,
    val itemId: Long? = null,
    val overrides: MealBalanceOverrides = MealBalanceOverrides()
)

data class ParsedItemText(
    val rawText: String,
    val itemType: ItemType,
    val clauses: List<ParsedClause>,
    val resolvedSpans: List<ResolvedFoodSpan>,
    val unclassifiedClauses: List<ParsedClause>,
    val activeClausePrefix: String,
    val activeClauseQuery: String,
    val activeClauseIsContinuation: Boolean,
    val activeClauseHasQuantityPrefix: Boolean
)
