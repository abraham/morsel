package fyi.morsel.data.meals

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.Preparation
import java.time.Instant

/**
 * Persisted user metadata (custom name and/or favorite flag, plus optional defaults) for a
 * recurring food item. Stored in SQLCipher-encrypted `saved_meals` and never mutates historical
 * `LogEntry` or `PlannedEntry` records.
 */
data class SavedMeal(
    val id: Long,
    val uuid: String,
    val normalizedKey: String,
    val name: String?,
    val description: String,
    val isFavorite: Boolean,
    val defaultSlot: EntrySlot?,
    val defaultPreparation: Preparation?,
    val createdAt: Instant,
    val updatedAt: Instant
) {
    /** Display label used on chips, rows, and suggestions. */
    val displayTitle: String
        get() = name?.takeIf { it.isNotBlank() } ?: description

    /** True when the meal has a user-given name distinct from its description. */
    val hasDistinctName: Boolean
        get() = !name.isNullOrBlank() && !name.equals(description, ignoreCase = true)
}

/**
 * Raw logged `FOOD` usage fed into [MealFrequencyAggregator].
 */
data class LoggedFoodUsage(val description: String, val consumedAt: Instant, val slot: EntrySlot?)

/**
 * Unified row for the Meals page merging aggregated logged food frequency with optional
 * [SavedMeal] metadata.
 */
data class MealSummary(
    val normalizedKey: String,
    val description: String,
    val useCount: Int,
    val lastUsedAt: Instant?,
    val mostFrequentSlot: EntrySlot?,
    val savedMeal: SavedMeal?
) {
    val isFavorite: Boolean
        get() = savedMeal?.isFavorite == true

    val customName: String?
        get() = savedMeal?.name

    val isNamed: Boolean
        get() = !customName.isNullOrBlank()

    val displayTitle: String
        get() = savedMeal?.displayTitle ?: description

    val hasDistinctName: Boolean
        get() = savedMeal?.hasDistinctName == true

    val effectiveSlot: EntrySlot?
        get() = savedMeal?.defaultSlot ?: mostFrequentSlot

    val defaultPreparation: Preparation?
        get() = savedMeal?.defaultPreparation
}

/** Outcome of a 1-tap favorite toggle on [SavedMealRepository]. */
sealed interface FavoriteToggleResult {
    data class Updated(val meal: SavedMeal) : FavoriteToggleResult

    data class Removed(val previousMeal: SavedMeal) : FavoriteToggleResult
}

/** Outcome of saving/editing a [SavedMeal] in the sheet. */
sealed interface SavedMealSaveResult {
    data class Saved(val meal: SavedMeal) : SavedMealSaveResult

    data class Removed(val previousMeal: SavedMeal?) : SavedMealSaveResult
}
