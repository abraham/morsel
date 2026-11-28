package fyi.morsel.data.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.parser.TextNormalizer
import java.time.Instant

/**
 * Pure-Kotlin aggregator combining logged `FOOD` usages with persisted [SavedMeal] metadata for
 * the Meals page. Groups by [TextNormalizer.dedupKey], picks the most recently logged casing as
 * the representative description, and sorts by frequency descending, recency descending, then
 * display title ascending.
 */
object MealFrequencyAggregator {
    fun aggregate(usages: List<LoggedFoodUsage>, savedMeals: List<SavedMeal>): List<MealSummary> {
        val grouped = LinkedHashMap<String, MutableAccumulator>()

        for (usage in usages) {
            val trimmed = usage.description.trim()
            if (trimmed.isEmpty()) continue
            val key = TextNormalizer.dedupKey(trimmed)
            if (key.isEmpty()) continue

            val acc = grouped.getOrPut(key) {
                MutableAccumulator(
                    representativeDescription = trimmed,
                    useCount = 0,
                    lastUsedAt = usage.consumedAt
                )
            }
            acc.useCount += 1
            if (usage.consumedAt.isAfter(acc.lastUsedAt)) {
                acc.lastUsedAt = usage.consumedAt
                acc.representativeDescription = trimmed
            }
            if (usage.slot != null) {
                acc.slotCounts[usage.slot] = (acc.slotCounts[usage.slot] ?: 0) + 1
            }
        }

        val savedByKey = savedMeals.associateBy { it.normalizedKey }
        val summaries = ArrayList<MealSummary>(grouped.size + savedByKey.size)
        val consumedKeys = HashSet<String>(grouped.size)

        for ((key, acc) in grouped) {
            consumedKeys.add(key)
            val saved = savedByKey[key]
            summaries.add(
                MealSummary(
                    normalizedKey = key,
                    description = saved?.description ?: acc.representativeDescription,
                    useCount = acc.useCount,
                    lastUsedAt = acc.lastUsedAt,
                    mostFrequentSlot = acc.mostFrequentSlot(),
                    savedMeal = saved
                )
            )
        }

        // Preserve saved meals whose logged history has 0 matches (e.g. synced or after deletes).
        for (saved in savedMeals) {
            if (saved.normalizedKey in consumedKeys) continue
            summaries.add(
                MealSummary(
                    normalizedKey = saved.normalizedKey,
                    description = saved.description,
                    useCount = 0,
                    lastUsedAt = null,
                    mostFrequentSlot = null,
                    savedMeal = saved
                )
            )
        }

        return summaries.sortedWith(SUMMARY_COMPARATOR)
    }

    /** Filters [summaries] offline against both custom name and underlying description. */
    fun filterByQuery(summaries: List<MealSummary>, rawQuery: String): List<MealSummary> {
        val queryTokens = TextNormalizer.tokens(rawQuery)
        if (queryTokens.isEmpty()) return summaries
        val normalizedQuery = TextNormalizer.normalize(rawQuery)

        return summaries.filter { summary ->
            matchesText(summary.customName, normalizedQuery, queryTokens) ||
                matchesText(summary.description, normalizedQuery, queryTokens)
        }
    }

    private fun matchesText(text: String?, normalizedQuery: String, queryTokens: List<String>): Boolean {
        if (text.isNullOrBlank()) return false
        val normalized = TextNormalizer.normalize(text)
        if (normalized.contains(normalizedQuery)) return true
        val targetTokens = TextNormalizer.tokens(text)
        return queryTokens.all { q -> targetTokens.any { it.startsWith(q) || it.contains(q) } }
    }

    private class MutableAccumulator(
        var representativeDescription: String,
        var useCount: Int,
        var lastUsedAt: Instant,
        val slotCounts: MutableMap<EntrySlot, Int> = HashMap()
    ) {
        fun mostFrequentSlot(): EntrySlot? = slotCounts.entries
            .sortedWith(compareByDescending<Map.Entry<EntrySlot, Int>> { it.value }.thenBy { it.key.ordinal })
            .firstOrNull()
            ?.key
    }

    private val SUMMARY_COMPARATOR: Comparator<MealSummary> =
        compareByDescending<MealSummary> { it.useCount }
            .thenByDescending { it.lastUsedAt?.toEpochMilli() ?: Long.MIN_VALUE }
            .thenBy { it.displayTitle.lowercase() }
}
