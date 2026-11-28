package fyi.morsel.data.shopping

import androidx.annotation.Keep
import java.time.Instant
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

/**
 * Persisted row in the active shopping list (`shopping_list_items`).
 */
data class ShoppingListItem(
    val id: Long,
    val name: String,
    val normalizedName: String,
    val category: ShoppingCategory,
    val mealCount: Int,
    val isChecked: Boolean,
    val isManual: Boolean,
    val position: Int,
    val createdAt: Instant,
    val updatedAt: Instant
)

/**
 * Singleton metadata row (`shopping_list_state`) for the active shopping list.
 */
data class ShoppingListMetadata(
    val sourcePlanFingerprint: String?,
    val sourceMealCount: Int,
    val sourceStartDate: LocalDate?,
    val sourceEndDate: LocalDate?,
    val organizerMode: ShoppingListOrganizerMode,
    val generatedAt: Instant,
    val updatedAt: Instant
)

/**
 * Complete reactive snapshot of the single active shopping list.
 */
data class ShoppingListSnapshot(
    val metadata: ShoppingListMetadata? = null,
    val items: List<ShoppingListItem> = emptyList()
) {
    val uncheckedCount: Int
        get() = items.count { !it.isChecked }

    val checkedCount: Int
        get() = items.count { it.isChecked }

    val isEmpty: Boolean
        get() = items.isEmpty()
}
