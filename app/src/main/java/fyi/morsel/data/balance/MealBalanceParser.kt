package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodCatalogItem
import fyi.morsel.data.autocomplete.FoodTextNormalizer
import java.util.Locale

/**
 * Pure-Kotlin, span-preserving Healthy Eating Plate parser.
 *
 * Parses free-text item descriptions into sorted, non-overlapping [ParsedFoodSpan] ranges with
 * exact UTF-16 offsets in the original text so Compose can color-highlight matched words inline.
 *
 * Resolution priority:
 * 1. Explicit per-item `USER_OVERRIDE`
 * 2. Personal phrase rules (`PERSONAL_PHRASE_RULE`)
 * 3. Bundled offline food catalog (`CATALOG_MATCH`)
 * 4. Deterministic Harvard Healthy Eating Plate rules (`DETERMINISTIC_RULE`)
 * 5. Cached on-device AI parse (`ON_DEVICE_AI`, applied only where higher tiers found no match)
 */
class MealBalanceParser(catalogItems: List<FoodCatalogItem> = emptyList()) {
    private data class CatalogEntry(val type: ItemType, val plateCategories: List<PlateCategory>)

    private val exactCatalogByKey: Map<String, List<CatalogEntry>>
    private val dedupCatalogByKey: Map<String, List<CatalogEntry>>

    init {
        val exactMap = HashMap<String, MutableList<CatalogEntry>>(catalogItems.size * 2)
        val dedupMap = HashMap<String, MutableList<CatalogEntry>>(catalogItems.size * 2)
        for (item in catalogItems) {
            val entry = CatalogEntry(type = item.type, plateCategories = item.plateCategories)
            val names = buildList {
                add(item.name)
                addAll(item.aliases)
            }
            for (rawName in names) {
                val normalized = FoodTextNormalizer.normalize(rawName)
                if (normalized.isNotEmpty()) {
                    exactMap.getOrPut(normalized) { ArrayList(2) }.add(entry)
                }
                val dedup = FoodTextNormalizer.dedupKey(rawName)
                if (dedup.isNotEmpty()) {
                    dedupMap.getOrPut(dedup) { ArrayList(2) }.add(entry)
                }
            }
        }
        exactCatalogByKey = exactMap
        dedupCatalogByKey = dedupMap
    }

    fun parseItem(
        description: String,
        itemType: ItemType = ItemType.FOOD,
        itemId: Long? = null,
        overrides: MealBalanceOverrides = MealBalanceOverrides()
    ): ParsedItemBalance {
        if (description.isBlank()) {
            return ParsedItemBalance(
                itemId = itemId,
                itemType = itemType,
                description = description,
                spans = emptyList(),
                unclassifiedClauses = emptyList()
            )
        }

        val itemOverride = itemId?.let { overrides.itemOverrides[it] }
        if (itemOverride != null && itemOverride.source == ParseSource.USER_OVERRIDE) {
            val sanitized = sanitizeOverrideSpans(description, itemOverride.spans, ParseSource.USER_OVERRIDE)
            return ParsedItemBalance(
                itemId = itemId,
                itemType = itemType,
                description = description,
                spans = sanitized,
                unclassifiedClauses = emptyList()
            )
        }

        val normalizedPhraseOverrides = buildPhraseOverrideLookup(overrides.phraseOverrides)
        val spans = ArrayList<ParsedFoodSpan>()
        val unclassified = ArrayList<String>()

        for (clauseRange in splitClauseRanges(description)) {
            val strippedRange = stripLeadingPrefix(description, clauseRange) ?: continue
            val clauseText = description.substring(strippedRange.first, strippedRange.last + 1)
            val normalizedClause = FoodTextNormalizer.normalize(clauseText)
            if (normalizedClause.isEmpty()) continue

            when (val wholeResult = matchPhrase(normalizedClause, itemType, normalizedPhraseOverrides)) {
                is MatchResult.Matched -> {
                    spans += ParsedFoodSpan(
                        startIndex = strippedRange.first,
                        endIndex = strippedRange.last + 1,
                        text = clauseText,
                        normalizedPhrase = normalizedClause,
                        categories = wholeResult.categories,
                        source = wholeResult.source
                    )
                }

                MatchResult.ExplicitlyIgnored -> Unit

                MatchResult.NoMatch -> {
                    val subSpans = matchNgramsInRange(
                        description = description,
                        range = strippedRange,
                        itemType = itemType,
                        phraseOverrides = normalizedPhraseOverrides
                    )
                    if (subSpans.isNotEmpty()) {
                        spans.addAll(subSpans)
                    } else if (itemOverride != null && itemOverride.source == ParseSource.ON_DEVICE_AI) {
                        val aiSpans = sanitizeOverrideSpans(description, itemOverride.spans, ParseSource.ON_DEVICE_AI)
                            .filter { it.startIndex >= strippedRange.first && it.endIndex <= strippedRange.last + 1 }
                        if (aiSpans.isNotEmpty()) {
                            spans.addAll(aiSpans)
                        } else {
                            unclassified += clauseText
                        }
                    } else {
                        unclassified += clauseText
                    }
                }
            }
        }

        val finalSpans = enforceNonOverlapping(description, spans)
        return ParsedItemBalance(
            itemId = itemId,
            itemType = itemType,
            description = description,
            spans = finalSpans,
            unclassifiedClauses = unclassified
        )
    }

    private sealed interface MatchResult {
        data class Matched(val categories: List<PlateCategory>, val source: ParseSource) : MatchResult
        data object ExplicitlyIgnored : MatchResult
        data object NoMatch : MatchResult
    }

    private class PhraseOverrideLookup(
        val byNormalized: Map<String, List<PlateCategory>>,
        val byDedup: Map<String, List<PlateCategory>>
    )

    private fun buildPhraseOverrideLookup(raw: Map<String, List<PlateCategory>>): PhraseOverrideLookup {
        if (raw.isEmpty()) return PhraseOverrideLookup(emptyMap(), emptyMap())
        val byNorm = HashMap<String, List<PlateCategory>>(raw.size)
        val byDedup = HashMap<String, List<PlateCategory>>(raw.size)
        for ((phrase, categories) in raw) {
            val norm = FoodTextNormalizer.normalize(phrase)
            if (norm.isNotEmpty()) byNorm[norm] = categories.distinct()
            val dedup = FoodTextNormalizer.dedupKey(phrase)
            if (dedup.isNotEmpty() && dedup !in byDedup) byDedup[dedup] = categories.distinct()
        }
        return PhraseOverrideLookup(byNorm, byDedup)
    }

    private fun matchPhrase(
        normalized: String,
        itemType: ItemType,
        phraseOverrides: PhraseOverrideLookup,
        allowCatalogNeutralIgnore: Boolean = true
    ): MatchResult {
        val dedupKey = FoodTextNormalizer.dedupKey(normalized)

        // 1. Personal phrase override (exact normalized, then plural-folded).
        val personal = phraseOverrides.byNormalized[normalized] ?: phraseOverrides.byDedup[dedupKey]
        if (personal != null) {
            return if (personal.isEmpty()) {
                MatchResult.ExplicitlyIgnored
            } else {
                MatchResult.Matched(personal, ParseSource.PERSONAL_PHRASE_RULE)
            }
        }

        // 2. Bundled offline food catalog (exact normalized, then plural-folded).
        val catalogEntry = lookupCatalog(normalized, dedupKey, itemType)
        if (catalogEntry != null) {
            return if (catalogEntry.plateCategories.isNotEmpty()) {
                MatchResult.Matched(catalogEntry.plateCategories, ParseSource.CATALOG_MATCH)
            } else if (allowCatalogNeutralIgnore) {
                MatchResult.ExplicitlyIgnored
            } else {
                MatchResult.NoMatch
            }
        }

        // 3. Deterministic Harvard Healthy Eating Plate rules.
        val ruleCategories = MealBalanceRules.classifyPhrase(normalized, itemType)
        if (ruleCategories.isNotEmpty()) {
            return MatchResult.Matched(ruleCategories, ParseSource.DETERMINISTIC_RULE)
        }

        return MatchResult.NoMatch
    }

    private fun lookupCatalog(normalized: String, dedupKey: String, itemType: ItemType): CatalogEntry? {
        val exactMatches = exactCatalogByKey[normalized]
        if (!exactMatches.isNullOrEmpty()) {
            return selectBestCatalogEntry(exactMatches, itemType)
        }
        if (dedupKey.isEmpty()) return null
        val dedupMatches = dedupCatalogByKey[dedupKey]
        if (!dedupMatches.isNullOrEmpty()) {
            return selectBestCatalogEntry(dedupMatches, itemType)
        }
        return null
    }

    private fun selectBestCatalogEntry(entries: List<CatalogEntry>, itemType: ItemType): CatalogEntry =
        entries.firstOrNull { it.type == itemType && it.plateCategories.isNotEmpty() }
            ?: entries.firstOrNull { it.type == itemType }
            ?: entries.firstOrNull { it.plateCategories.isNotEmpty() }
            ?: entries.first()

    /**
     * Slides longest-first n-grams (`4 -> 3 -> 2 -> 1`) across word tokens inside [range] so
     * multi-word clauses like `"grilled wild salmon"` or `"steamed jasmine brown rice"` highlight
     * each recognized food span at its exact UTF-16 position.
     */
    private fun matchNgramsInRange(
        description: String,
        range: IntRange,
        itemType: ItemType,
        phraseOverrides: PhraseOverrideLookup
    ): List<ParsedFoodSpan> {
        val slice = description.substring(range.first, range.last + 1)
        val tokenRanges = WORD_TOKEN_REGEX.findAll(slice).map { match ->
            (range.first + match.range.first)..(range.first + match.range.last)
        }.toList()
        if (tokenRanges.isEmpty()) return emptyList()

        val matched = ArrayList<ParsedFoodSpan>()
        var index = 0
        while (index < tokenRanges.size) {
            var foundSpan: ParsedFoodSpan? = null
            var consumedTokens = 1
            val maxN = minOf(MAX_NGRAM_TOKENS, tokenRanges.size - index)
            for (n in maxN downTo 1) {
                val start = tokenRanges[index].first
                val endInclusive = tokenRanges[index + n - 1].last
                val candidateRaw = description.substring(start, endInclusive + 1)
                val normalized = FoodTextNormalizer.normalize(candidateRaw)
                if (normalized.isEmpty()) continue
                // Skip single-token connector/modifier noise when running n-gram fallback.
                if (n == 1 && normalized in NGRAM_STOP_WORDS) continue

                when (
                    val result = matchPhrase(
                        normalized = normalized,
                        itemType = itemType,
                        phraseOverrides = phraseOverrides,
                        allowCatalogNeutralIgnore = false
                    )
                ) {
                    is MatchResult.Matched -> {
                        foundSpan = ParsedFoodSpan(
                            startIndex = start,
                            endIndex = endInclusive + 1,
                            text = candidateRaw,
                            normalizedPhrase = normalized,
                            categories = result.categories,
                            source = result.source
                        )
                        consumedTokens = n
                        break
                    }

                    MatchResult.ExplicitlyIgnored -> {
                        // Explicitly ignored by a personal phrase rule: advance past it without matching sub-tokens.
                        consumedTokens = n
                        break
                    }

                    MatchResult.NoMatch -> Unit
                }
            }
            if (foundSpan != null) {
                matched += foundSpan
            }
            index += consumedTokens
        }
        return matched
    }

    /**
     * Splits [description] into trimmed non-empty clause [IntRange]s (inclusive start..end) while
     * keeping indivisible culinary compounds (e.g., `"mac and cheese"`, `"peanut butter and jelly"`)
     * intact and preserving exact original character offsets.
     */
    private fun splitClauseRanges(description: String): List<IntRange> {
        val protectedRanges = findProtectedCompoundRanges(description)
        val separatorRanges = CLAUSE_SEPARATOR_REGEX.findAll(description)
            .map { it.range }
            .filter { sep -> protectedRanges.none { comp -> sep.first >= comp.first && sep.last <= comp.last } }
            .toList()

        val results = ArrayList<IntRange>(separatorRanges.size + 1)
        var cursor = 0
        for (sep in separatorRanges) {
            trimClauseRange(description, cursor, sep.first - 1)?.let { results += it }
            cursor = sep.last + 1
        }
        trimClauseRange(description, cursor, description.length - 1)?.let { results += it }
        return results
    }

    private fun findProtectedCompoundRanges(description: String): List<IntRange> {
        val lower = description.lowercase(Locale.ROOT)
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
        return ranges
    }

    private fun trimClauseRange(description: String, rawStart: Int, rawEndInclusive: Int): IntRange? {
        var start = rawStart.coerceAtLeast(0)
        var end = rawEndInclusive.coerceAtMost(description.length - 1)
        while (start <= end && (description[start].isWhitespace() || description[start] in LEADING_PUNCTUATION)) {
            start++
        }
        while (end >= start && (description[end].isWhitespace() || description[end] in TRAILING_PUNCTUATION)) {
            end--
        }
        return if (start <= end) start..end else null
    }

    /**
     * Strips leading casual quantities/units/articles/filler (`"2 medium "`, `"a cup of "`,
     * `"a drizzle of "`, `"side of "`) while returning the exact remaining [IntRange] inside
     * [description]. Leaves percentages like `"100% whole wheat"` intact.
     */
    private fun stripLeadingPrefix(description: String, range: IntRange): IntRange? {
        var start = range.first
        val end = range.last

        // Loop at most twice for chained prefixes like "a side of ..." or "2 cups of ...".
        repeat(2) {
            val sub = description.substring(start, end + 1)
            val nextOffset = leadingPrefixLength(sub)
            if (nextOffset <= 0 || start + nextOffset > end) return@repeat
            start += nextOffset
            while (start <= end && description[start].isWhitespace()) start++
        }

        return trimClauseRange(description, start, end)
    }

    private fun leadingPrefixLength(text: String): Int {
        // Explicit multi-word lead-ins ("side of ", "drizzle of ", "splash of ", "scoop of ").
        val leadInMatch = LEAD_IN_PREFIX_REGEX.find(text)
        if (leadInMatch != null) return leadInMatch.range.last + 1

        // Numeric/word quantity + optional unit/size + optional "of" (never match "100%").
        val qtyMatch = QUANTITY_PREFIX_REGEX.find(text) ?: return 0
        val afterQty = qtyMatch.range.last + 1
        if (afterQty >= text.length || text[afterQty] == '%' || !text[afterQty].isWhitespace()) return 0

        var cursor = skipSpaces(text, afterQty)
        if (cursor >= text.length) return 0

        val unitEnd = nextWordEnd(text, cursor)
        val candidateUnit = text.substring(cursor, unitEnd).lowercase(Locale.ROOT)
        if (candidateUnit in QUANTITY_UNIT_WORDS && unitEnd < text.length && text[unitEnd].isWhitespace()) {
            val afterUnit = skipSpaces(text, unitEnd)
            if (afterUnit < text.length) cursor = afterUnit
        }

        val ofEnd = nextWordEnd(text, cursor)
        if (text.substring(cursor, ofEnd).equals("of", ignoreCase = true) &&
            ofEnd < text.length &&
            text[ofEnd].isWhitespace()
        ) {
            val afterOf = skipSpaces(text, ofEnd)
            if (afterOf < text.length) cursor = afterOf
        }

        return cursor
    }

    private fun sanitizeOverrideSpans(
        description: String,
        spans: List<ParsedFoodSpan>,
        source: ParseSource
    ): List<ParsedFoodSpan> {
        val valid = spans.mapNotNull { span ->
            if (span.startIndex < 0 || span.endIndex > description.length || span.startIndex >= span.endIndex) {
                return@mapNotNull null
            }
            val actualText = description.substring(span.startIndex, span.endIndex)
            val norm = FoodTextNormalizer.normalize(actualText)
            if (norm.isEmpty() || span.categories.isEmpty()) return@mapNotNull null
            span.copy(
                text = actualText,
                normalizedPhrase = norm,
                categories = span.categories.distinct(),
                source = source
            )
        }
        return enforceNonOverlapping(description, valid)
    }

    private fun enforceNonOverlapping(description: String, spans: List<ParsedFoodSpan>): List<ParsedFoodSpan> {
        if (spans.isEmpty()) return emptyList()
        val sorted = spans.sortedWith(compareBy<ParsedFoodSpan> { it.startIndex }.thenByDescending { it.endIndex })
        val accepted = ArrayList<ParsedFoodSpan>(sorted.size)
        var lastEnd = 0
        for (span in sorted) {
            if (span.startIndex >= lastEnd && span.endIndex <= description.length) {
                accepted += span
                lastEnd = span.endIndex
            }
        }
        return accepted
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

    companion object {
        private const val MAX_NGRAM_TOKENS = 4

        private val CLAUSE_SEPARATOR_REGEX = Regex(
            "(?:[,;\\n+&]|(?i)\\b(?:topped\\s+with|served\\s+with|and|with|over|on|plus)\\b)"
        )
        private val WORD_TOKEN_REGEX = Regex("[\\p{L}\\p{Nd}]+(?:['’\\-][\\p{L}\\p{Nd}]+)*")
        private val LEAD_IN_PREFIX_REGEX = Regex(
            """(?i)^(?:(?:a|an|some)\s+)?(?:side|drizzle|splash|dash|pinch|handful|bowl|cup|glass|mug|plate|slice|slices|piece|pieces|scoop|scoops|serving|servings|can|bottle)\s+of\s+"""
        )
        private val QUANTITY_PREFIX_REGEX = Regex(
            """(?i)^(?:(?:\d+/\d+|\d+(?:[.,]\d+)?|½|¼|¾)|a|an|one|two|three|four|five|six|half|some)\b"""
        )

        private val QUANTITY_UNIT_WORDS = setOf(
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

        private val LEADING_PUNCTUATION = setOf('-', '*', '•', '–', '—', '(', '[', '"', '\'')
        private val TRAILING_PUNCTUATION = setOf('.', ',', ';', ':', '!', '?', ')', ']', '"', '\'')

        // Culinary compounds whose "and" is part of a single dish name rather than two separate foods.
        private val INDIVISIBLE_COMPOUNDS = listOf(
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

        private val NGRAM_STOP_WORDS = setOf(
            "a",
            "an",
            "the",
            "of",
            "in",
            "to",
            "for",
            "my",
            "our",
            "fresh",
            "frozen",
            "organic",
            "raw",
            "cooked",
            "roasted",
            "steamed",
            "grilled",
            "baked",
            "sauteed",
            "boiled",
            "poached",
            "pan",
            "seared",
            "smoked",
            "crispy",
            "sliced",
            "diced",
            "chopped",
            "shredded",
            "warm",
            "cold",
            "hot",
            "iced",
            "homemade",
            "leftover",
            "plain",
            "unsweetened",
            "lightly",
            "extra",
            "wild",
            "lean"
        )
    }
}
