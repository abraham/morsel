package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.ItemPlateOverride
import fyi.morsel.data.balance.MealBalanceOverrides
import fyi.morsel.data.balance.ParseSource
import fyi.morsel.data.balance.ParsedFoodSpan
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory

internal data class EntityResolutionResult(
    val resolvedSpans: List<ResolvedFoodSpan>,
    val unclassifiedClauses: List<ParsedClause>
)

/**
 * Stage 4 entity resolver enforcing strict 5-tier precedence:
 * `USER_OVERRIDE` > `PERSONAL_PHRASE_RULE` > `CATALOG_MATCH` > `DETERMINISTIC_RULE` > `ON_DEVICE_AI`,
 * with longest-first `4 -> 3 -> 2 -> 1` n-gram fallback inside unmatched clauses.
 */
internal class FoodEntityResolver(private val catalogIndex: UnifiedFoodCatalogIndex) {
    private sealed interface MatchOutcome {
        data class Resolved(
            val catalogItemId: String?,
            val inferredType: ItemType,
            val shoppingCategory: ShoppingCategory,
            val plateCategories: List<PlateCategory>,
            val source: ParseSource
        ) : MatchOutcome

        data object ExplicitlyIgnored : MatchOutcome
        data object NoMatch : MatchOutcome
    }

    private class PhraseOverrideLookup(
        val byNormalized: Map<String, List<PlateCategory>>,
        val byDedup: Map<String, List<PlateCategory>>
    )

    fun resolve(
        rawText: String,
        itemType: ItemType,
        itemId: Long?,
        clauses: List<ParsedClause>,
        overrides: MealBalanceOverrides
    ): EntityResolutionResult {
        val itemOverride = itemId?.let { overrides.itemOverrides[it] }
        if (itemOverride != null && itemOverride.source == ParseSource.USER_OVERRIDE) {
            val sanitized = sanitizeOverrideSpans(rawText, itemType, itemOverride, ParseSource.USER_OVERRIDE)
            return EntityResolutionResult(resolvedSpans = sanitized, unclassifiedClauses = emptyList())
        }

        val phraseOverrides = buildPhraseOverrideLookup(overrides.phraseOverrides)
        val resolved = ArrayList<ResolvedFoodSpan>()
        val unclassified = ArrayList<ParsedClause>()

        for (clause in clauses) {
            if (clause.normalizedFood.isEmpty()) continue

            when (
                val whole = matchPhrase(
                    normalized = clause.normalizedFood,
                    dedupKey = clause.dedupKey,
                    itemType = itemType,
                    phraseOverrides = phraseOverrides,
                    allowCatalogNeutralIgnore = true
                )
            ) {
                is MatchOutcome.Resolved -> {
                    resolved += ResolvedFoodSpan(
                        span = clause.foodSpan,
                        text = clause.rawFoodText,
                        normalizedPhrase = clause.normalizedFood,
                        dedupKey = clause.dedupKey,
                        catalogItemId = whole.catalogItemId,
                        inferredType = whole.inferredType,
                        shoppingCategory = whole.shoppingCategory,
                        plateCategories = whole.plateCategories,
                        source = whole.source
                    )
                }

                MatchOutcome.ExplicitlyIgnored -> Unit

                MatchOutcome.NoMatch -> {
                    val subSpans = matchNgramsInClause(rawText, clause, itemType, phraseOverrides)
                    if (subSpans.isNotEmpty()) {
                        resolved.addAll(subSpans)
                    } else if (itemOverride != null && itemOverride.source == ParseSource.ON_DEVICE_AI) {
                        val aiSpans = sanitizeOverrideSpans(rawText, itemType, itemOverride, ParseSource.ON_DEVICE_AI)
                            .filter {
                                it.span.startIndex >= clause.foodSpan.startIndex &&
                                    it.span.endIndex <= clause.foodSpan.endIndex
                            }
                        if (aiSpans.isNotEmpty()) {
                            resolved.addAll(aiSpans)
                        } else {
                            unclassified += clause
                        }
                    } else {
                        unclassified += clause
                    }
                }
            }
        }

        return EntityResolutionResult(
            resolvedSpans = enforceNonOverlapping(rawText, resolved),
            unclassifiedClauses = unclassified
        )
    }

    private fun matchPhrase(
        normalized: String,
        dedupKey: String,
        itemType: ItemType,
        phraseOverrides: PhraseOverrideLookup,
        allowCatalogNeutralIgnore: Boolean
    ): MatchOutcome {
        val personal = phraseOverrides.byNormalized[normalized] ?: phraseOverrides.byDedup[dedupKey]
        if (personal != null) {
            if (personal.isEmpty()) return MatchOutcome.ExplicitlyIgnored
            val catalogItem = catalogIndex.lookupItem(normalized, dedupKey, itemType)
            val inferredType = catalogItem?.type ?: itemType
            val aisle = catalogItem?.shoppingCategory
                ?: FoodRuleClassifier.fallbackShoppingCategory(personal.first(), inferredType)
            return MatchOutcome.Resolved(
                catalogItemId = catalogItem?.id,
                inferredType = inferredType,
                shoppingCategory = aisle,
                plateCategories = personal,
                source = ParseSource.PERSONAL_PHRASE_RULE
            )
        }

        val catalogItem = catalogIndex.lookupItem(normalized, dedupKey, itemType)
        if (catalogItem != null) {
            return if (catalogItem.plateCategories.isNotEmpty()) {
                MatchOutcome.Resolved(
                    catalogItemId = catalogItem.id,
                    inferredType = catalogItem.type,
                    shoppingCategory = catalogItem.shoppingCategory,
                    plateCategories = catalogItem.plateCategories,
                    source = ParseSource.CATALOG_MATCH
                )
            } else if (allowCatalogNeutralIgnore) {
                MatchOutcome.ExplicitlyIgnored
            } else {
                MatchOutcome.NoMatch
            }
        }

        val rule = FoodRuleClassifier.classifyPhrase(normalized, itemType)
        if (rule != null && rule.plateCategories.isNotEmpty()) {
            return MatchOutcome.Resolved(
                catalogItemId = null,
                inferredType = rule.inferredType,
                shoppingCategory = rule.shoppingCategory,
                plateCategories = rule.plateCategories,
                source = ParseSource.DETERMINISTIC_RULE
            )
        }

        return MatchOutcome.NoMatch
    }

    private fun matchNgramsInClause(
        rawText: String,
        clause: ParsedClause,
        itemType: ItemType,
        phraseOverrides: PhraseOverrideLookup
    ): List<ResolvedFoodSpan> {
        val tokenSpans = TextNormalizer.tokenSpans(
            rawText,
            clause.foodSpan.startIndex until clause.foodSpan.endIndex
        )
        if (tokenSpans.isEmpty()) return emptyList()

        val matched = ArrayList<ResolvedFoodSpan>()
        var index = 0
        while (index < tokenSpans.size) {
            var found: ResolvedFoodSpan? = null
            var consumed = 1
            val maxN = minOf(MAX_NGRAM_TOKENS, tokenSpans.size - index)
            for (n in maxN downTo 1) {
                val span = TextSpan(
                    startIndex = tokenSpans[index].startIndex,
                    endIndex = tokenSpans[index + n - 1].endIndex
                )
                val sliceText = span.slice(rawText)
                val normalized = TextNormalizer.normalize(sliceText)
                if (normalized.isEmpty()) continue
                if (n == 1 && normalized in NGRAM_STOP_WORDS) continue
                val dedupKey = TextNormalizer.dedupKey(normalized)

                when (
                    val outcome = matchPhrase(
                        normalized = normalized,
                        dedupKey = dedupKey,
                        itemType = itemType,
                        phraseOverrides = phraseOverrides,
                        allowCatalogNeutralIgnore = false
                    )
                ) {
                    is MatchOutcome.Resolved -> {
                        found = ResolvedFoodSpan(
                            span = span,
                            text = sliceText,
                            normalizedPhrase = normalized,
                            dedupKey = dedupKey,
                            catalogItemId = outcome.catalogItemId,
                            inferredType = outcome.inferredType,
                            shoppingCategory = outcome.shoppingCategory,
                            plateCategories = outcome.plateCategories,
                            source = outcome.source
                        )
                        consumed = n
                        break
                    }

                    MatchOutcome.ExplicitlyIgnored -> {
                        consumed = n
                        break
                    }

                    MatchOutcome.NoMatch -> Unit
                }
            }
            if (found != null) matched += found
            index += consumed
        }
        return matched
    }

    private fun sanitizeOverrideSpans(
        rawText: String,
        itemType: ItemType,
        override: ItemPlateOverride,
        source: ParseSource
    ): List<ResolvedFoodSpan> {
        val mapped = override.spans.mapNotNull { span: ParsedFoodSpan ->
            if (span.startIndex < 0 || span.endIndex > rawText.length || span.startIndex >= span.endIndex) {
                return@mapNotNull null
            }
            val textSpan = TextSpan(span.startIndex, span.endIndex)
            val actualText = textSpan.slice(rawText)
            val normalized = TextNormalizer.normalize(actualText)
            val categories = span.categories.distinct()
            if (normalized.isEmpty() || categories.isEmpty()) return@mapNotNull null
            val dedupKey = TextNormalizer.dedupKey(normalized)
            val catalogItem = catalogIndex.lookupItem(normalized, dedupKey, itemType)
            val inferredType = catalogItem?.type ?: itemType
            val aisle = catalogItem?.shoppingCategory
                ?: FoodRuleClassifier.fallbackShoppingCategory(categories.first(), inferredType)
            ResolvedFoodSpan(
                span = textSpan,
                text = actualText,
                normalizedPhrase = normalized,
                dedupKey = dedupKey,
                catalogItemId = catalogItem?.id,
                inferredType = inferredType,
                shoppingCategory = aisle,
                plateCategories = categories,
                source = source
            )
        }
        return enforceNonOverlapping(rawText, mapped)
    }

    private fun enforceNonOverlapping(rawText: String, spans: List<ResolvedFoodSpan>): List<ResolvedFoodSpan> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedWith(
            compareBy<ResolvedFoodSpan> { it.span.startIndex }.thenByDescending { it.span.endIndex }
        )
        val accepted = ArrayList<ResolvedFoodSpan>(sorted.size)
        var lastEnd = 0
        for (item in sorted) {
            if (item.span.startIndex >= lastEnd && item.span.endIndex <= rawText.length) {
                accepted += item
                lastEnd = item.span.endIndex
            }
        }
        return accepted
    }

    private fun buildPhraseOverrideLookup(raw: Map<String, List<PlateCategory>>): PhraseOverrideLookup {
        if (raw.isEmpty()) return PhraseOverrideLookup(emptyMap(), emptyMap())
        val byNorm = HashMap<String, List<PlateCategory>>(raw.size)
        val byDedup = HashMap<String, List<PlateCategory>>(raw.size)
        for ((phrase, categories) in raw) {
            val norm = TextNormalizer.normalize(phrase)
            if (norm.isNotEmpty()) byNorm[norm] = categories.distinct()
            val dedup = TextNormalizer.dedupKey(phrase)
            if (dedup.isNotEmpty() && dedup !in byDedup) byDedup[dedup] = categories.distinct()
        }
        return PhraseOverrideLookup(byNorm, byDedup)
    }

    companion object {
        private const val MAX_NGRAM_TOKENS = 4

        private val NGRAM_STOP_WORDS = setOf(
            "a", "an", "the", "of", "in", "to", "for", "my", "our",
            "fresh", "frozen", "organic", "raw", "cooked", "roasted", "steamed", "grilled",
            "baked", "sauteed", "boiled", "poached", "pan", "seared", "smoked", "crispy",
            "sliced", "diced", "chopped", "shredded", "warm", "cold", "hot", "iced",
            "homemade", "leftover", "plain", "unsweetened", "lightly", "extra", "wild", "lean"
        )
    }
}
