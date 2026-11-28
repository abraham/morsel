package fyi.morsel.data.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.RecentMealSuggestion
import fyi.morsel.data.parser.TextNormalizer

/**
 * Pure-Kotlin ranking helpers surfacing favorited and named [SavedMeal]s consistently across
 * Editor, Plan Meal, and Plan Next Week quick-pick strips.
 */
object SavedMealQuickPickRanker {
    const val DEFAULT_EDITOR_LIMIT = 8
    const val DEFAULT_PLAN_LIMIT = 10

    /**
     * Returns saved meals (favorites first, then named) ranked for quick-pick chips on EditorScreen:
     * `isFavorite` desc -> matches [activeSlot] -> `useCount` desc -> `lastUsedAt` desc -> title asc.
     */
    fun rankForEditor(
        summaries: List<MealSummary>,
        activeSlot: EntrySlot?,
        limit: Int = DEFAULT_EDITOR_LIMIT
    ): List<SavedMeal> = summaries
        .asSequence()
        .filter { it.savedMeal != null }
        .sortedWith(
            compareByDescending<MealSummary> { it.isFavorite }
                .thenByDescending { activeSlot != null && it.effectiveSlot == activeSlot }
                .thenByDescending { it.useCount }
                .thenByDescending { it.lastUsedAt?.toEpochMilli() ?: Long.MIN_VALUE }
                .thenBy { it.displayTitle.lowercase() }
        )
        .take(limit.coerceAtLeast(1))
        .mapNotNull { it.savedMeal }
        .toList()

    /**
     * Merges saved meals (Favorites -> Named) ahead of [recentSuggestions], deduplicated by
     * [TextNormalizer.dedupKey] and boosted when matching [activeSlot].
     */
    fun mergeForPlanning(
        summaries: List<MealSummary>,
        recentSuggestions: List<RecentMealSuggestion>,
        activeSlot: EntrySlot?,
        limit: Int = DEFAULT_PLAN_LIMIT
    ): List<RecentMealSuggestion> {
        val rankedSaved = summaries
            .asSequence()
            .filter { it.savedMeal != null }
            .sortedWith(
                compareByDescending<MealSummary> { it.isFavorite }
                    .thenByDescending { activeSlot != null && it.effectiveSlot == activeSlot }
                    .thenByDescending { it.useCount }
                    .thenByDescending { it.lastUsedAt?.toEpochMilli() ?: Long.MIN_VALUE }
                    .thenBy { it.displayTitle.lowercase() }
            )
            .toList()

        val seenKeys = HashSet<String>()
        val result = ArrayList<RecentMealSuggestion>(limit)

        for (summary in rankedSaved) {
            val saved = summary.savedMeal ?: continue
            if (!seenKeys.add(summary.normalizedKey)) continue
            result.add(
                RecentMealSuggestion(
                    description = saved.description,
                    type = ItemType.FOOD,
                    inferredSlot = summary.effectiveSlot,
                    displayTitle = saved.displayTitle,
                    isFavorite = saved.isFavorite,
                    isSaved = true
                )
            )
            if (result.size >= limit) return result
        }

        val orderedRecent = if (activeSlot != null) {
            recentSuggestions.sortedByDescending { it.inferredSlot == activeSlot }
        } else {
            recentSuggestions
        }
        for (recent in orderedRecent) {
            val key = TextNormalizer.dedupKey(recent.description)
            if (key.isEmpty() || !seenKeys.add(key)) continue
            result.add(recent)
            if (result.size >= limit) break
        }
        return result
    }
}
