package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceOverrides

/**
 * Single consolidated, pure-Kotlin item-text parsing pipeline serving Autocomplete, Meal Balance,
 * Shopping List, SMART Goals, and Meal Planning from one span-preserving representation.
 */
class ItemTextPipeline(private val catalogIndexProvider: () -> UnifiedFoodCatalogIndex) {
    constructor(catalogIndex: UnifiedFoodCatalogIndex = UnifiedFoodCatalogIndex.EMPTY) : this(
        catalogIndexProvider = { catalogIndex }
    )

    constructor(registry: FoodCatalogRegistry) : this(
        catalogIndexProvider = { registry.index.value }
    )

    fun parse(request: ItemParseRequest): ParsedItemText {
        val raw = request.rawText
        if (raw.isEmpty()) {
            return ParsedItemText(
                rawText = raw,
                itemType = request.itemType,
                clauses = emptyList(),
                resolvedSpans = emptyList(),
                unclassifiedClauses = emptyList(),
                activeClausePrefix = "",
                activeClauseQuery = "",
                activeClauseIsContinuation = false,
                activeClauseHasQuantityPrefix = false
            )
        }

        if (request.mode == ParseMode.ACTIVE_CLAUSE_ONLY) {
            return parseActiveClauseMode(raw, request.itemType, request.cursorOffset)
        }

        val rawClauseSpans = ClauseSegmenter.segmentFull(raw)
        val clauses = rawClauseSpans.mapIndexed { index, clauseSpan ->
            val extracted = QuantityPrefixParser.extract(raw, clauseSpan, allowEmptyFood = false)
            val foodSpan = extracted.foodSpan ?: clauseSpan
            val rawFoodText = foodSpan.slice(raw)
            val normalizedFood = TextNormalizer.normalize(rawFoodText)
            ParsedClause(
                clauseSpan = clauseSpan,
                foodSpan = foodSpan,
                quantityPrefix = extracted.quantityPrefix,
                rawFoodText = rawFoodText,
                normalizedFood = normalizedFood,
                dedupKey = TextNormalizer.dedupKey(normalizedFood),
                isContinuationClause = index > 0
            )
        }

        val activeSlice = computeActiveSliceFields(raw, request.cursorOffset)
        val resolver = FoodEntityResolver(catalogIndexProvider())
        val resolution = resolver.resolve(
            rawText = raw,
            itemType = request.itemType,
            itemId = request.itemId,
            clauses = clauses,
            overrides = request.overrides
        )

        return ParsedItemText(
            rawText = raw,
            itemType = request.itemType,
            clauses = clauses,
            resolvedSpans = resolution.resolvedSpans,
            unclassifiedClauses = resolution.unclassifiedClauses,
            activeClausePrefix = activeSlice.prefix,
            activeClauseQuery = activeSlice.query,
            activeClauseIsContinuation = activeSlice.isContinuation,
            activeClauseHasQuantityPrefix = activeSlice.hasQuantityPrefix
        )
    }

    fun parseActiveClause(
        rawText: String,
        itemType: ItemType = ItemType.FOOD,
        cursorOffset: Int? = null
    ): ParsedItemText = parse(
        ItemParseRequest(
            rawText = rawText,
            itemType = itemType,
            mode = ParseMode.ACTIVE_CLAUSE_ONLY,
            cursorOffset = cursorOffset
        )
    )

    fun parseFull(
        rawText: String,
        itemType: ItemType = ItemType.FOOD,
        itemId: Long? = null,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): ParsedItemText = parse(
        ItemParseRequest(
            rawText = rawText,
            itemType = itemType,
            mode = ParseMode.FULL_ANALYSIS,
            itemId = itemId,
            overrides = overrides
        )
    )

    /**
     * Infers [ItemType.DRINK] when every parsed clause in [rawText] resolves to a drink via the
     * unified catalog index or deterministic rules; otherwise defaults to [ItemType.FOOD].
     */
    fun inferItemType(rawText: String): ItemType {
        val parsed = parseFull(rawText, itemType = ItemType.FOOD)
        val nonEmptyClauses = parsed.clauses.filter { it.normalizedFood.isNotEmpty() }
        if (nonEmptyClauses.isEmpty()) return ItemType.FOOD
        val catalog = catalogIndexProvider()
        val allDrink = nonEmptyClauses.all { clause ->
            val clauseSpans = parsed.resolvedSpans.filter { span ->
                span.span.startIndex >= clause.foodSpan.startIndex &&
                    span.span.endIndex <= clause.foodSpan.endIndex
            }
            if (clauseSpans.isNotEmpty()) {
                clauseSpans.all { it.inferredType == ItemType.DRINK }
            } else {
                val catalogMatch = catalog.lookupItem(
                    normalized = clause.normalizedFood,
                    dedupKey = clause.dedupKey,
                    preferredType = null
                )
                val inferred = catalogMatch?.type
                    ?: FoodRuleClassifier.classifyPhrase(clause.normalizedFood, ItemType.FOOD)?.inferredType
                inferred == ItemType.DRINK
            }
        }
        return if (allDrink) ItemType.DRINK else ItemType.FOOD
    }

    private fun parseActiveClauseMode(raw: String, itemType: ItemType, cursorOffset: Int?): ParsedItemText {
        val active = computeActiveSliceFields(raw, cursorOffset)
        return ParsedItemText(
            rawText = raw,
            itemType = itemType,
            clauses = emptyList(),
            resolvedSpans = emptyList(),
            unclassifiedClauses = emptyList(),
            activeClausePrefix = active.prefix,
            activeClauseQuery = active.query,
            activeClauseIsContinuation = active.isContinuation,
            activeClauseHasQuantityPrefix = active.hasQuantityPrefix
        )
    }

    private data class ActiveSliceFields(
        val prefix: String,
        val query: String,
        val isContinuation: Boolean,
        val hasQuantityPrefix: Boolean
    )

    private fun computeActiveSliceFields(raw: String, cursorOffset: Int?): ActiveSliceFields {
        val slice = ClauseSegmenter.extractActiveClause(raw, cursorOffset)
        if (slice.clauseStart >= slice.clauseEnd) {
            return ActiveSliceFields(
                prefix = raw.substring(0, slice.clauseEnd),
                query = "",
                isContinuation = slice.isContinuationClause,
                hasQuantityPrefix = false
            )
        }
        val activeSpan = TextSpan(slice.clauseStart, slice.clauseEnd)
        val extracted = QuantityPrefixParser.extract(raw, activeSpan, allowEmptyFood = true)
        val queryStart = extracted.foodSpan?.startIndex ?: slice.clauseEnd
        return ActiveSliceFields(
            prefix = raw.substring(0, queryStart),
            query = raw.substring(queryStart, slice.clauseEnd),
            isContinuation = slice.isContinuationClause,
            hasQuantityPrefix = extracted.quantityPrefix != null
        )
    }
}
