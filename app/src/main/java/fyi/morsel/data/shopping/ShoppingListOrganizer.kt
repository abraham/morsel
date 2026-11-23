package fyi.morsel.data.shopping

import fyi.morsel.data.ItemType
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryStatus
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Locale

/**
 * Pure-Kotlin deterministic organizer that transforms upcoming [PlannedEntry] rows into a
 * deduplicated, grocery-aisle-grouped [OrganizedShoppingList] with zero Android dependencies.
 */
object ShoppingListOrganizer {
    const val MAX_ITEM_NAME_LENGTH: Int = 200

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val CLAUSE_SPLIT_REGEX = Regex("[,;\\n+&]|(?i)\\b(?:and|with)\\b")
    private val LEADING_BULLET_REGEX = Regex("^[\\-*•–—]+\\s*")
    private val LEADING_ARTICLE_REGEX = Regex("(?i)^(?:a|an|some)\\s+")
    private val TRAILING_PUNCTUATION_REGEX = Regex("[.,;:!?]+$")

    // Multi-word compounds containing "and" that should stay intact when splitting meal clauses.
    private val PROTECTED_COMPOUNDS: List<String> = listOf(
        "peanut butter and jelly",
        "macaroni and cheese",
        "strawberries and cream",
        "biscuits and gravy",
        "peaches and cream",
        "cookies and cream",
        "chips and guacamole",
        "bread and butter",
        "oil and vinegar",
        "salt and pepper",
        "chips and salsa",
        "chips and guac",
        "mac and cheese",
        "rice and beans",
        "beans and rice",
        "fish and chips",
        "half and half",
        "surf and turf",
        "pb and j"
    )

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

    /** Canonical deduplication key: trimmed, collapsed whitespace, trailing punctuation removed, lowercase. */
    fun normalizeName(raw: String): String = cleanRawName(raw).lowercase(Locale.ROOT)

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

    /** Splits a free-form meal description into trimmed ingredient/item clauses while protecting compounds. */
    fun splitClauses(description: String): List<String> {
        val trimmed = description.trim()
        if (trimmed.isEmpty()) return emptyList()

        val placeholders = ArrayList<Pair<String, String>>()
        var masked = trimmed
        PROTECTED_COMPOUNDS.forEachIndexed { index, compound ->
            val regex = Regex("(?i)\\b${Regex.escape(compound)}\\b")
            masked = regex.replace(masked) { match ->
                val token = "\u0000CMPD${index}_${placeholders.size}\u0000"
                placeholders += token to match.value
                token
            }
        }

        val rawParts = masked.split(CLAUSE_SPLIT_REGEX)
        val cleanedParts = rawParts.mapNotNull { part ->
            var restored = part
            for ((token, original) in placeholders) {
                if (token in restored) {
                    restored = restored.replace(token, original)
                }
            }
            val stripped = restored
                .trim()
                .replace(LEADING_BULLET_REGEX, "")
                .replace(LEADING_ARTICLE_REGEX, "")
                .let(::cleanRawName)
            stripped.takeIf { it.isNotEmpty() }
        }

        return if (cleanedParts.isNotEmpty()) {
            cleanedParts
        } else {
            listOfNotNull(cleanRawName(trimmed).takeIf { it.isNotEmpty() })
        }
    }

    fun categorize(
        name: String,
        itemType: ItemType = ItemType.FOOD,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null }
    ): ShoppingCategory = ShoppingCategoryClassifier.classify(name, itemType, catalogCategoryLookup)

    fun organize(
        plannedEntries: List<PlannedEntry>,
        today: LocalDate,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null }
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
                for (clause in splitClauses(plannedItem.description)) {
                    val normalized = normalizeName(clause)
                    if (normalized.isEmpty()) continue
                    val category = categorize(clause, plannedItem.type, catalogCategoryLookup)
                    val existing = buckets[normalized]
                    if (existing == null) {
                        buckets[normalized] = MutableShoppingBucket(
                            displayName = displayName(clause),
                            normalizedName = normalized,
                            category = category,
                            mealCount = 1
                        )
                        seenInMeal += normalized
                    } else {
                        if (existing.category == ShoppingCategory.OTHER && category != ShoppingCategory.OTHER) {
                            existing.category = category
                        }
                        if (seenInMeal.add(normalized)) {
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
