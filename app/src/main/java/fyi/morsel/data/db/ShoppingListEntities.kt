package fyi.morsel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingListOrganizerMode

/**
 * Singleton metadata row (`id = 1`) for the single active shopping list stored in `morsel.db`.
 */
@Entity(tableName = "shopping_list_state")
data class ShoppingListStateEntity(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    @ColumnInfo(name = "source_plan_fingerprint")
    val sourcePlanFingerprint: String? = null,
    @ColumnInfo(name = "source_meal_count", defaultValue = "0")
    val sourceMealCount: Int = 0,
    @ColumnInfo(name = "source_start_date")
    val sourceStartDate: String? = null,
    @ColumnInfo(name = "source_end_date")
    val sourceEndDate: String? = null,
    @ColumnInfo(name = "organizer_mode", defaultValue = "'DETERMINISTIC'")
    val organizerMode: String = ShoppingListOrganizerMode.DETERMINISTIC.name,
    @ColumnInfo(name = "generated_at")
    val generatedAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
) {
    companion object {
        const val SINGLETON_ID: Int = 1
    }
}

/**
 * Checkable grocery item belonging to the active shopping list inside SQLCipher-encrypted `morsel.db`.
 */
@Entity(
    tableName = "shopping_list_items",
    indices = [
        Index(
            value = ["is_checked", "category", "position"],
            name = "idx_shopping_list_items_checked_category_pos"
        ),
        Index(
            value = ["normalized_name"],
            name = "idx_shopping_list_items_normalized_name"
        )
    ]
)
data class ShoppingListItemEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "normalized_name")
    val normalizedName: String,
    @ColumnInfo(name = "category", defaultValue = "'OTHER'")
    val category: String = ShoppingCategory.OTHER.name,
    @ColumnInfo(name = "meal_count", defaultValue = "1")
    val mealCount: Int = 1,
    @ColumnInfo(name = "is_checked", defaultValue = "0")
    val isChecked: Boolean = false,
    @ColumnInfo(name = "is_manual", defaultValue = "0")
    val isManual: Boolean = false,
    @ColumnInfo(name = "position")
    val position: Int,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
