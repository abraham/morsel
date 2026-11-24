package fyi.morsel.data.shopping

import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryStatus
import fyi.morsel.data.parser.FoodRuleClassifier
import fyi.morsel.data.parser.ItemTextPipeline
import fyi.morsel.data.parser.TextNormalizer
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale

/**
 * Pure-Kotlin deterministic organizer backed by [ItemTextPipeline] that transforms upcoming
 * [PlannedEntry] rows into a quantity-stripped, plural/diacritic-deduplicated, grocery-aisle-grouped
 * [OrganizedShoppingList] with zero Android dependencies.
 */
object ShoppingListOrganizer {
    const val MAX_ITEM_NAME_LENGTH: Int = 200

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TRAILING_PUNCTUATION_REGEX = Regex("[.,;:!?]+$")
    private val defaultPipeline = ItemTextPipeline()

    /** Keeps only upcoming unresolved plans (`status == PLANNED` and `plannedDate >= today`). */
    fun filterUpcomingPlans(plannedEntries: List<PlannedEntry>, today: LocalDate): List<PlannedEntry> =
        plannedEntries.filter { entry ->
            entry.status == PlannedEntryStatus.PLANNED && !entry.plannedDate.isBefore(today)
        }

    /**
     * Computes a deterministic SHA-256 hex digest over sorted `(id, updatedAt)` pairs of upcoming plans.
     * Contains zero plaintext meal descriptions; returns `null` when [upcomingPlans] is empty.
     */
    fun computeSourceFingerprint(upcomingPlans: List<PlannedEntry>): String? {
        if (upcomingPlans.isEmpty()) return null
        val sorted = upcomingPlans.sortedWith(
            compareBy<PlannedEntry> { it.id }.thenBy { it.updatedAt.toEpochMilli() }
        )
        val digest = MessageDigest.getInstance("SHA-256")
        for (plan in sorted) {
            digest.update("${plan.id}:${plan.updatedAt.toEpochMilli()}\n".toByteArray(Charsets.UTF_8))
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    /** Canonical diacritic-folded normalized key (trimmed, collapsed whitespace, lowercase). */
    fun normalizeName(raw: String): String = TextNormalizer.normalize(cleanRawName(raw))

    /** Clean human-readable display label (sentence-cased when the source fragment is all lowercase). */
    fun displayName(raw: String): String {
        val cleaned = cleanRawName(raw)
        if (cleaned.isEmpty()) return ""
        val capped = if (cleaned.length > MAX_ITEM_NAME_LENGTH) {
            cleaned.take(MAX_ITEM_NAME_LENGTH).trimEnd()
        } else {
            cleaned
        }
        val hasUppercase = capped.any { it.isUpperCase() }
        return if (!hasUppercase) {
            capped.replaceFirstChar { ch ->
                if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
            }
        } else {
            capped
        }
    }

    /**
     * Splits a free-form meal description into trimmed, quantity-stripped ingredient/item clauses
     * using [ItemTextPipeline], protecting indivisible compounds while splitting decomposable pairs.
     */
    fun splitClauses(description: String): List<String> {
        val trimmed = description.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parsed = defaultPipeline.parseFull(trimmed)
        val clauses = parsed.clauses.mapNotNull { clause ->
            cleanRawName(clause.rawFoodText).takeIf { it.isNotEmpty() }
        }
        return if (clauses.isNotEmpty()) {
            clauses
        } else {
            listOfNotNull(cleanRawName(trimmed).takeIf { it.isNotEmpty() })
        }
    }

    fun categorize(
        name: String,
        itemType: ItemType = ItemType.FOOD,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null }
    ): ShoppingCategory = FoodRuleClassifier.classifyShoppingCategory(name, itemType, catalogCategoryLookup)

    fun organize(
        plannedEntries: List<PlannedEntry>,
        today: LocalDate,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null },
        pipeline: ItemTextPipeline = defaultPipeline
    ): OrganizedShoppingList {
        val upcoming = filterUpcomingPlans(plannedEntries, today)
        if (upcoming.isEmpty()) {
            return OrganizedShoppingList(
                items = emptyList(),
                sourcePlanFingerprint = null,
                sourceMealCount = 0,
                sourceStartDate = null,
                sourceEndDate = null,
                organizerMode = ShoppingListOrganizerMode.DETERMINISTIC
            )
        }

        val chronological = upcoming.sortedWith(
            compareBy<PlannedEntry> { it.plannedDate }
                .thenBy { it.slot.ordinal }
                .thenBy { it.id }
        )

        val buckets = LinkedHashMap<String, MutableShoppingBucket>()
        for (plan in chronological) {
            // Each ingredient counts at most once per planned meal even if repeated across child items.
            val seenInMeal = HashSet<String>()
            for (plannedItem in plan.items.sortedBy { it.position }) {
                val parsed = pipeline.parseFull(plannedItem.description, plannedItem.type)
                for (clause in parsed.clauses) {
                    val dedupKey = clause.dedupKey.ifEmpty { clause.normalizedFood }
                    if (dedupKey.isEmpty()) continue
                    val category = categorize(clause.rawFoodText, plannedItem.type, catalogCategoryLookup)
                    val existing = buckets[dedupKey]
                    if (existing == null) {
                        buckets[dedupKey] = MutableShoppingBucket(
                            displayName = displayName(clause.rawFoodText),
                            normalizedName = clause.normalizedFood,
                            category = category,
                            mealCount = 1
                        )
                        seenInMeal += dedupKey
                    } else {
                        if (existing.category == ShoppingCategory.OTHER && category != ShoppingCategory.OTHER) {
                            existing.category = category
                        }
                        if (seenInMeal.add(dedupKey)) {
                            existing.mealCount += 1
                        }
                    }
                }
            }
        }

        val orderedItems = buckets.values
            .map { bucket ->
                OrganizedShoppingItem(
                    name = bucket.displayName,
                    normalizedName = bucket.normalizedName,
                    category = bucket.category,
                    mealCount = bucket.mealCount
                )
            }
            .sortedWith(
                compareBy<OrganizedShoppingItem> { it.category.ordinal }
                    .thenBy { it.normalizedName }
            )

        return OrganizedShoppingList(
            items = orderedItems,
            sourcePlanFingerprint = computeSourceFingerprint(upcoming),
            sourceMealCount = upcoming.size,
            sourceStartDate = chronological.first().plannedDate,
            sourceEndDate = chronological.last().plannedDate,
            organizerMode = ShoppingListOrganizerMode.DETERMINISTIC
        )
    }

    private fun cleanRawName(raw: String): String = raw
        .trim()
        .replace(WHITESPACE_REGEX, " ")
        .replace(TRAILING_PUNCTUATION_REGEX, "")
        .trim()

    private class MutableShoppingBucket(
        val displayName: String,
        val normalizedName: String,
        var category: ShoppingCategory,
        var mealCount: Int
    )
}
