package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.parser.ItemTextPipeline
import fyi.morsel.data.parser.UnifiedFoodCatalogIndex

/**
 * Healthy Eating Plate adapter over the consolidated [ItemTextPipeline].
 *
 * Parses free-text item descriptions into sorted, non-overlapping [ParsedFoodSpan] ranges with
 * exact UTF-16 offsets in the original text so Compose can color-highlight matched words inline.
 */
open class MealBalanceParser(private val pipeline: ItemTextPipeline) {
    constructor(catalogIndex: UnifiedFoodCatalogIndex) : this(ItemTextPipeline(catalogIndex))

    constructor(catalogItems: List<FoodCatalogItem> = emptyList()) : this(UnifiedFoodCatalogIndex(catalogItems))

    open fun parseItem(
        description: String,
        itemType: ItemType = ItemType.FOOD,
        itemId: Long? = null,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): ParsedItemBalance {
        val parsed = pipeline.parseFull(
            rawText = description,
            itemType = itemType,
            itemId = itemId,
            overrides = overrides
        )
        val spans = parsed.resolvedSpans
            .filter { it.plateCategories.isNotEmpty() }
            .map { resolved ->
                ParsedFoodSpan(
                    startIndex = resolved.span.startIndex,
                    endIndex = resolved.span.endIndex,
                    text = resolved.text,
                    normalizedPhrase = resolved.normalizedPhrase,
                    categories = resolved.plateCategories,
                    source = resolved.source
                )
            }
        return ParsedItemBalance(
            itemId = itemId,
            itemType = itemType,
            description = description,
            spans = spans,
            unclassifiedClauses = parsed.unclassifiedClauses.map { it.rawFoodText }
        )
    }
}
