package fyi.morsel.data.shopping

import androidx.annotation.Keep
import java.time.LocalDate

/**
 * Grocery-aisle sections ordered in standard store walk order.
 * Persisted by enum name (never ordinal) and kept under R8.
 */
@Keep
enum class ShoppingCategory {
    PRODUCE,
    BAKERY_AND_GRAINS,
    MEAT_AND_SEAFOOD,
    DAIRY_AND_EGGS,
    FROZEN,
    PANTRY,
    BEVERAGES,
    OTHER
}

/**
 * Indicates how the active shopping list was organized.
 * Persisted by enum name (never ordinal) and kept under R8.
 */
@Keep
enum class ShoppingListOrganizerMode {
    DETERMINISTIC,
    GEMMA_AI
}

/**
 * A single organized, deduplicated shopping item produced by either [ShoppingListOrganizer]
 * or [fyi.morsel.data.ai.ShoppingListAiOrganizer].
 */
data class OrganizedShoppingItem(
    val name: String,
    val normalizedName: String,
    val category: ShoppingCategory,
    val mealCount: Int
)

/**
 * Result of organizing upcoming planned meals into an ordered shopping list along with
 * non-plaintext source metadata for drift detection.
 */
data class OrganizedShoppingList(
    val items: List<OrganizedShoppingItem>,
    val sourcePlanFingerprint: String?,
    val sourceMealCount: Int,
    val sourceStartDate: LocalDate?,
    val sourceEndDate: LocalDate?,
    val organizerMode: ShoppingListOrganizerMode
)
