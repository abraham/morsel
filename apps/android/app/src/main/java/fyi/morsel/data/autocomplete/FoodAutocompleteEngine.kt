package fyi.morsel.data.autocomplete

import fyi.morsel.data.ItemType
import fyi.morsel.data.meals.SavedMeal
import fyi.morsel.data.parser.TextNormalizer
import fyi.morsel.data.parser.UnifiedFoodCatalogIndex
import fyi.morsel.data.parser.UnifiedIndexedCatalogItem
import java.time.Duration
import java.time.Instant
import kotlin.math.ln

/**
 * Pure-Kotlin autocomplete engine blending encrypted personal food history with Morsel's shared
 * [UnifiedFoodCatalogIndex]. Zero Android dependencies.
 */
object FoodAutocompleteEngine {
    private const val MIN_TYPO_QUERY_LENGTH = 4
    private const val TYPO_FALLBACK_THRESHOLD = 3
    private const val CROSS_TYPE_OMISSION_THRESHOLD = 3

    private const val TIER_PERSONAL_PREFIX = 4_000.0
    private const val TIER_PERSONAL_TOKEN = 3_000.0
    private const val TIER_CATALOG_PREFIX = 2_000.0
    private const val TIER_CATALOG_TOKEN = 1_000.0
    private const val TIER_TYPO_FALLBACK = 500.0

    private const val BOOST_ITEM_TYPE_MATCH = 250.0
    private const val BOOST_FAVORITE_MEAL = 600.0
    private const val BOOST_NAMED_MEAL = 300.0
    private const val BOOST_SLOT_MATCH = 60.0
    private const val BOOST_FIRST_WORD_PREFIX = 45.0
    private const val BOOST_INGREDIENT_SHOPPING = 90.0
    private const val BOOST_RECENCY_30D = 40.0
    private const val BOOST_RECENCY_90D = 20.0
    private const val POPULARITY_WEIGHT = 18.0
    private const val FREQUENCY_WEIGHT = 15.0
    private const val LENGTH_PENALTY_PER_CHAR = 0.25

    fun suggest(
        rawInput: String,
        personalHistory: List<PersonalFoodItem>,
        catalogIndex: UnifiedFoodCatalogIndex,
        context: FoodAutocompleteQueryContext,
        now: Instant,
        savedMeals: List<SavedMeal> = emptyList()
    ): List<FoodAutocompleteSuggestion> {
        val parsed = ActiveClauseParser.parse(rawInput)
        val normalizedQuery = TextNormalizer.normalize(parsed.query)

        if (normalizedQuery.isEmpty()) {
            return suggestForEmptyQuery(parsed, personalHistory, savedMeals, context, now)
        }

        val queryTokens = TextNormalizer.tokens(parsed.query)
        if (queryTokens.isEmpty()) return emptyList()
        val firstStem = TextNormalizer.stems(queryTokens.first()).first()
        val singleChar = normalizedQuery.length == 1

        val scored = ArrayList<ScoredCandidate>()
        val personalByKey = personalHistory
            .filter { it.type == ItemType.FOOD }
            .associateBy { TextNormalizer.dedupKey(it.description) }

        // 0. Score saved meals (matching custom name or underlying description, boosted above plain history).
        scoreSavedMeals(
            parsed = parsed,
            normalizedQuery = normalizedQuery,
            queryTokens = queryTokens,
            firstStem = firstStem,
            singleChar = singleChar,
            savedMeals = savedMeals,
            personalByKey = personalByKey,
            catalogIndex = catalogIndex,
            context = context,
            now = now,
            out = scored
        )

        // 1. Score Personal history.
        for (personal in personalHistory) {
            val normName = TextNormalizer.normalize(personal.description)
            if (normName.isEmpty()) continue
            val nameTokens = TextNormalizer.tokens(personal.description)
            val tier = matchPersonalTier(normalizedQuery, queryTokens, singleChar, normName, nameTokens) ?: continue

            val score = tier +
                personalBoosts(personal, nameTokens, firstStem, context, now) -
                personal.description.length * LENGTH_PENALTY_PER_CHAR

            scored += ScoredCandidate(
                dedupKey = TextNormalizer.dedupKey(personal.description),
                suggestion = FoodAutocompleteSuggestion(
                    displayText = personal.description,
                    insertText = parsed.buildInsertText(personal.description),
                    matchedAlias = null,
                    type = personal.type,
                    source = FoodAutocompleteSource.PERSONAL,
                    shoppingCategory = catalogIndex.lookupShoppingCategory(personal.description)
                ),
                matchesContextType = context.itemType == null || personal.type == context.itemType,
                score = score,
                nameLength = personal.description.length
            )
        }

        // 2. Score Bundled catalog (if enabled).
        if (context.includeCatalog) {
            scoreCatalogEntries(
                parsed = parsed,
                normalizedQuery = normalizedQuery,
                queryTokens = queryTokens,
                firstStem = firstStem,
                singleChar = singleChar,
                catalogIndex = catalogIndex,
                context = context,
                out = scored
            )

            // 3. Bounded typo tolerance (edit distance <= 1) when query >= 4 chars and < 3 hits found.
            if (normalizedQuery.length >= MIN_TYPO_QUERY_LENGTH && scored.size < TYPO_FALLBACK_THRESHOLD) {
                scoreTypoFallback(
                    parsed = parsed,
                    queryTokens = queryTokens,
                    catalogIndex = catalogIndex,
                    context = context,
                    existingKeys = scored.mapTo(HashSet()) { it.dedupKey },
                    out = scored
                )
            }
        }

        val deduped = deduplicate(scored)
        val filtered = filterCrossTypeCatalog(deduped, context.itemType)

        // Hide the suggestion list when the sole exact match equals what the user already typed.
        if (filtered.size == 1 &&
            TextNormalizer.normalize(filtered.single().suggestion.insertText) ==
            TextNormalizer.normalize(rawInput)
        ) {
            return emptyList()
        }

        return filtered
            .take(context.limit.coerceAtLeast(1))
            .map { it.suggestion }
    }

    private fun suggestForEmptyQuery(
        parsed: ParsedAutocompleteInput,
        personalHistory: List<PersonalFoodItem>,
        savedMeals: List<SavedMeal>,
        context: FoodAutocompleteQueryContext,
        now: Instant
    ): List<FoodAutocompleteSuggestion> {
        if (context.surface != FoodAutocompleteSurface.ITEM_EDITOR &&
            context.surface != FoodAutocompleteSurface.MEAL_PLAN
        ) {
            return emptyList()
        }
        val candidates = ArrayList<ScoredCandidate>()
        val personalByKey = personalHistory
            .filter { it.type == ItemType.FOOD }
            .associateBy { TextNormalizer.dedupKey(it.description) }

        if (context.itemType == null || context.itemType == ItemType.FOOD) {
            for (meal in savedMeals) {
                val personal = personalByKey[meal.normalizedKey]
                val effectiveSlot = meal.defaultSlot ?: personal?.preferredSlot
                val baseBoost = savedMealBoosts(meal, personal, effectiveSlot, emptyList(), "", context, now)
                candidates += ScoredCandidate(
                    dedupKey = meal.normalizedKey,
                    suggestion = FoodAutocompleteSuggestion(
                        displayText = meal.displayTitle,
                        insertText = parsed.buildInsertText(meal.description),
                        matchedAlias = null,
                        supportingText = meal.description.takeIf { meal.hasDistinctName },
                        type = ItemType.FOOD,
                        source = FoodAutocompleteSource.PERSONAL,
                        shoppingCategory = null,
                        isFavorite = meal.isFavorite,
                        defaultSlot = meal.defaultSlot,
                        defaultPreparation = meal.defaultPreparation
                    ),
                    matchesContextType = true,
                    score = baseBoost,
                    nameLength = meal.displayTitle.length
                )
            }
        }

        personalHistory
            .filter { context.itemType == null || it.type == context.itemType }
            .forEach { personal ->
                val score = personalBoosts(
                    personal = personal,
                    nameTokens = TextNormalizer.tokens(personal.description),
                    firstStem = "",
                    context = context,
                    now = now
                )
                candidates += ScoredCandidate(
                    dedupKey = TextNormalizer.dedupKey(personal.description),
                    suggestion = FoodAutocompleteSuggestion(
                        displayText = personal.description,
                        insertText = parsed.buildInsertText(personal.description),
                        matchedAlias = null,
                        type = personal.type,
                        source = FoodAutocompleteSource.PERSONAL,
                        shoppingCategory = null
                    ),
                    matchesContextType = true,
                    score = score,
                    nameLength = personal.description.length
                )
            }
        return deduplicate(candidates)
            .take(context.limit.coerceAtLeast(1))
            .map { it.suggestion }
    }

    @Suppress("LongParameterList")
    private fun scoreSavedMeals(
        parsed: ParsedAutocompleteInput,
        normalizedQuery: String,
        queryTokens: List<String>,
        firstStem: String,
        singleChar: Boolean,
        savedMeals: List<SavedMeal>,
        personalByKey: Map<String, PersonalFoodItem>,
        catalogIndex: UnifiedFoodCatalogIndex,
        context: FoodAutocompleteQueryContext,
        now: Instant,
        out: MutableList<ScoredCandidate>
    ) {
        for (meal in savedMeals) {
            val normDesc = TextNormalizer.normalize(meal.description)
            val descTokens = TextNormalizer.tokens(meal.description)
            val descTier = if (normDesc.isNotEmpty()) {
                matchPersonalTier(normalizedQuery, queryTokens, singleChar, normDesc, descTokens)
            } else {
                null
            }
            val normName = meal.name?.let(TextNormalizer::normalize).orEmpty()
            val nameTokens = meal.name?.let(TextNormalizer::tokens).orEmpty()
            val nameTier = if (normName.isNotEmpty()) {
                matchPersonalTier(normalizedQuery, queryTokens, singleChar, normName, nameTokens)
            } else {
                null
            }
            val tier = listOfNotNull(nameTier, descTier).maxOrNull() ?: continue
            val personal = personalByKey[meal.normalizedKey]
            val effectiveSlot = meal.defaultSlot ?: personal?.preferredSlot
            val primaryTokens = if (nameTier != null) nameTokens else descTokens
            val score = tier +
                savedMealBoosts(meal, personal, effectiveSlot, primaryTokens, firstStem, context, now) -
                meal.displayTitle.length * LENGTH_PENALTY_PER_CHAR

            out += ScoredCandidate(
                dedupKey = meal.normalizedKey,
                suggestion = FoodAutocompleteSuggestion(
                    displayText = meal.displayTitle,
                    insertText = parsed.buildInsertText(meal.description),
                    matchedAlias = null,
                    supportingText = meal.description.takeIf { meal.hasDistinctName },
                    type = ItemType.FOOD,
                    source = FoodAutocompleteSource.PERSONAL,
                    shoppingCategory = catalogIndex.lookupShoppingCategory(meal.description),
                    isFavorite = meal.isFavorite,
                    defaultSlot = meal.defaultSlot,
                    defaultPreparation = meal.defaultPreparation
                ),
                matchesContextType = context.itemType == null || context.itemType == ItemType.FOOD,
                score = score,
                nameLength = meal.displayTitle.length
            )
        }
    }

    private fun savedMealBoosts(
        meal: SavedMeal,
        personal: PersonalFoodItem?,
        effectiveSlot: fyi.morsel.data.EntrySlot?,
        matchTokens: List<String>,
        firstStem: String,
        context: FoodAutocompleteQueryContext,
        now: Instant
    ): Double {
        var boost = if (meal.isFavorite) BOOST_FAVORITE_MEAL else BOOST_NAMED_MEAL
        if (meal.isFavorite && !meal.name.isNullOrBlank()) boost += 40.0
        if (context.itemType != null && context.itemType == ItemType.FOOD) boost += BOOST_ITEM_TYPE_MATCH
        if (context.slot != null && effectiveSlot == context.slot) boost += BOOST_SLOT_MATCH
        if (firstStem.isNotEmpty() && matchTokens.firstOrNull()?.startsWith(firstStem) == true) {
            boost += BOOST_FIRST_WORD_PREFIX
        }
        val useCount = personal?.useCount ?: 0
        if (useCount > 0) {
            boost += ln((useCount + 1).toDouble()) * FREQUENCY_WEIGHT
        }
        val recencyInstant = personal?.lastUsedAt ?: meal.updatedAt
        val ageDays = Duration.between(recencyInstant, now).toDays().coerceAtLeast(0L)
        boost += when {
            ageDays <= 30L -> BOOST_RECENCY_30D
            ageDays <= 90L -> BOOST_RECENCY_90D
            else -> 0.0
        }
        return boost
    }

    private fun matchPersonalTier(
        normalizedQuery: String,
        queryTokens: List<String>,
        singleChar: Boolean,
        normName: String,
        nameTokens: List<String>
    ): Double? = when {
        normName.startsWith(normalizedQuery) -> TIER_PERSONAL_PREFIX
        !singleChar && TextNormalizer.matchesTokens(queryTokens, nameTokens) -> TIER_PERSONAL_TOKEN
        else -> null
    }

    private fun scoreCatalogEntries(
        parsed: ParsedAutocompleteInput,
        normalizedQuery: String,
        queryTokens: List<String>,
        firstStem: String,
        singleChar: Boolean,
        catalogIndex: UnifiedFoodCatalogIndex,
        context: FoodAutocompleteQueryContext,
        out: MutableList<ScoredCandidate>
    ) {
        for (entry in catalogIndex.indexedItems) {
            val item = entry.item
            if (singleChar) {
                if (item.popularityTier < 3) continue
                if (context.itemType != null && item.type != context.itemType) continue
                if (!entry.normalizedName.startsWith(normalizedQuery)) continue
                addCatalogCandidate(parsed, entry, TIER_CATALOG_PREFIX, null, firstStem, context, out)
                continue
            }

            when {
                entry.normalizedName.startsWith(normalizedQuery) -> {
                    addCatalogCandidate(parsed, entry, TIER_CATALOG_PREFIX, null, firstStem, context, out)
                }

                TextNormalizer.matchesTokens(queryTokens, entry.tokens) -> {
                    addCatalogCandidate(parsed, entry, TIER_CATALOG_TOKEN, null, firstStem, context, out)
                }

                else -> {
                    val matchedAlias = entry.indexedAliases.firstOrNull { alias ->
                        alias.normalized.startsWith(normalizedQuery) ||
                            TextNormalizer.matchesTokens(queryTokens, alias.tokens)
                    }
                    if (matchedAlias != null) {
                        addCatalogCandidate(
                            parsed = parsed,
                            entry = entry,
                            tierScore = TIER_CATALOG_TOKEN - 10.0,
                            matchedAlias = matchedAlias.raw,
                            firstStem = firstStem,
                            context = context,
                            out = out
                        )
                    }
                }
            }
        }
    }

    private fun scoreTypoFallback(
        parsed: ParsedAutocompleteInput,
        queryTokens: List<String>,
        catalogIndex: UnifiedFoodCatalogIndex,
        context: FoodAutocompleteQueryContext,
        existingKeys: Set<String>,
        out: MutableList<ScoredCandidate>
    ) {
        val firstStem = TextNormalizer.stems(queryTokens.first()).first()
        for (entry in catalogIndex.indexedItems) {
            if (entry.dedupKey in existingKeys) continue
            val matches = queryTokens.all { qToken ->
                entry.tokens.any { cToken ->
                    cToken.startsWith(qToken) ||
                        (
                            qToken.length >= MIN_TYPO_QUERY_LENGTH &&
                                TextNormalizer.isWithinEditDistanceOne(qToken, cToken)
                            )
                }
            }
            if (matches) {
                addCatalogCandidate(parsed, entry, TIER_TYPO_FALLBACK, null, firstStem, context, out)
            }
        }
    }

    private fun addCatalogCandidate(
        parsed: ParsedAutocompleteInput,
        entry: UnifiedIndexedCatalogItem,
        tierScore: Double,
        matchedAlias: String?,
        firstStem: String,
        context: FoodAutocompleteQueryContext,
        out: MutableList<ScoredCandidate>
    ) {
        val item = entry.item
        val matchesType = context.itemType == null || item.type == context.itemType
        var score = tierScore
        if (matchesType && context.itemType != null) score += BOOST_ITEM_TYPE_MATCH
        if (context.slot != null && context.slot in item.typicalSlots) score += BOOST_SLOT_MATCH
        if (context.surface == FoodAutocompleteSurface.SHOPPING_LIST && item.isIngredient) {
            score += BOOST_INGREDIENT_SHOPPING
        }
        if (firstStem.isNotEmpty() && entry.tokens.firstOrNull()?.startsWith(firstStem) == true) {
            score += BOOST_FIRST_WORD_PREFIX
        }
        score += item.popularityTier * POPULARITY_WEIGHT
        score -= item.name.length * LENGTH_PENALTY_PER_CHAR

        out += ScoredCandidate(
            dedupKey = entry.dedupKey,
            suggestion = FoodAutocompleteSuggestion(
                displayText = item.name,
                insertText = parsed.buildInsertText(item.name),
                matchedAlias = matchedAlias,
                type = item.type,
                source = FoodAutocompleteSource.CATALOG,
                shoppingCategory = item.shoppingCategory
            ),
            matchesContextType = matchesType,
            score = score,
            nameLength = item.name.length
        )
    }

    private fun personalBoosts(
        personal: PersonalFoodItem,
        nameTokens: List<String>,
        firstStem: String,
        context: FoodAutocompleteQueryContext,
        now: Instant
    ): Double {
        var boost = 0.0
        if (context.itemType != null && personal.type == context.itemType) boost += BOOST_ITEM_TYPE_MATCH
        if (context.slot != null && personal.preferredSlot == context.slot) boost += BOOST_SLOT_MATCH
        if (firstStem.isNotEmpty() && nameTokens.firstOrNull()?.startsWith(firstStem) == true) {
            boost += BOOST_FIRST_WORD_PREFIX
        }
        boost += ln((personal.useCount.coerceAtLeast(1) + 1).toDouble()) * FREQUENCY_WEIGHT
        val ageDays = Duration.between(personal.lastUsedAt, now).toDays().coerceAtLeast(0L)
        boost += when {
            ageDays <= 30L -> BOOST_RECENCY_30D
            ageDays <= 90L -> BOOST_RECENCY_90D
            else -> 0.0
        }
        return boost
    }

    private fun deduplicate(candidates: List<ScoredCandidate>): List<ScoredCandidate> {
        val bestByKey = LinkedHashMap<String, ScoredCandidate>()
        for (candidate in candidates) {
            val existing = bestByKey[candidate.dedupKey]
            if (existing == null || isBetterDuplicate(candidate, existing)) {
                bestByKey[candidate.dedupKey] = candidate
            }
        }
        return bestByKey.values.sortedWith(CANDIDATE_COMPARATOR)
    }

    private fun isBetterDuplicate(candidate: ScoredCandidate, existing: ScoredCandidate): Boolean {
        if (candidate.suggestion.source != existing.suggestion.source) {
            return candidate.suggestion.source == FoodAutocompleteSource.PERSONAL
        }
        return CANDIDATE_COMPARATOR.compare(candidate, existing) < 0
    }

    private fun filterCrossTypeCatalog(sorted: List<ScoredCandidate>, requestedType: ItemType?): List<ScoredCandidate> {
        if (requestedType == null) return sorted
        val matchingTypeCount = sorted.count { it.matchesContextType }
        return if (matchingTypeCount >= CROSS_TYPE_OMISSION_THRESHOLD) {
            sorted.filter { it.matchesContextType || it.suggestion.source == FoodAutocompleteSource.PERSONAL }
        } else {
            sorted
        }
    }

    private data class ScoredCandidate(
        val dedupKey: String,
        val suggestion: FoodAutocompleteSuggestion,
        val matchesContextType: Boolean,
        val score: Double,
        val nameLength: Int
    )

    private val CANDIDATE_COMPARATOR = compareByDescending<ScoredCandidate> { it.matchesContextType }
        .thenByDescending { it.score }
        .thenBy { it.nameLength }
        .thenBy { it.suggestion.displayText.lowercase() }
}
