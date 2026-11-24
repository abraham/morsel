package fyi.morsel.data.balance

import androidx.annotation.Keep
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import java.time.LocalDate

/**
 * Healthy Eating Plate categories for meal-balance parsing and display.
 * Stored by stable enum name (never ordinal) in the bundled catalog and encrypted override tables.
 */
@Keep
enum class PlateCategory {
    // Core plate sections (½ Vegetables & Fruits, ¼ Whole Grains, ¼ Healthy Protein)
    VEGETABLES,
    FRUITS,
    WHOLE_GRAINS,
    HEALTHY_PROTEIN,

    // Accompanying healthy categories
    HEALTHY_OILS,
    HEALTHY_DRINK,

    // Moderation / limit categories (recognized transparently, excluded from core plate credit)
    POTATOES,
    REFINED_GRAINS,
    RED_OR_PROCESSED_MEAT,
    DAIRY,
    FRUIT_JUICE,
    SUGARY_DRINK,
    ALCOHOL,
    SWEETS_OR_TREATS;

    val isCorePlate: Boolean
        get() = this == VEGETABLES || this == FRUITS || this == WHOLE_GRAINS || this == HEALTHY_PROTEIN

    val isAccompanying: Boolean
        get() = this == HEALTHY_OILS || this == HEALTHY_DRINK

    val isModeration: Boolean
        get() = !isCorePlate && !isAccompanying

    val plateSection: PlateSection?
        get() = when (this) {
            VEGETABLES, FRUITS -> PlateSection.VEGETABLES_AND_FRUITS
            WHOLE_GRAINS -> PlateSection.WHOLE_GRAINS
            HEALTHY_PROTEIN -> PlateSection.HEALTHY_PROTEIN
            else -> null
        }
}

enum class PlateSection {
    VEGETABLES_AND_FRUITS,
    WHOLE_GRAINS,
    HEALTHY_PROTEIN
}

enum class ParseSource {
    USER_OVERRIDE,
    PERSONAL_PHRASE_RULE,
    CATALOG_MATCH,
    DETERMINISTIC_RULE,
    ON_DEVICE_AI
}

/**
 * One non-overlapping character span inside an item description that matched one or more
 * [PlateCategory] values. [categories] is ordered with the primary highlight category first.
 */
data class ParsedFoodSpan(
    val startIndex: Int,
    val endIndex: Int,
    val text: String,
    val normalizedPhrase: String,
    val categories: List<PlateCategory>,
    val source: ParseSource
) {
    init {
        require(startIndex >= 0 && endIndex > startIndex) {
            "ParsedFoodSpan range must satisfy 0 <= startIndex < endIndex (got $startIndex..<$endIndex)"
        }
        require(categories.isNotEmpty()) {
            "ParsedFoodSpan must have at least one PlateCategory"
        }
    }

    val primaryCategory: PlateCategory
        get() = categories.first()
}

data class ParsedItemBalance(
    val itemId: Long?,
    val itemType: ItemType,
    val description: String,
    val spans: List<ParsedFoodSpan>,
    val unclassifiedClauses: List<String>
)

enum class SlotBalanceStatus {
    BALANCED,
    PARTIAL,
    NEEDS_CORE_FOOD,
    SNACK_OR_DRINK,
    UNCLASSIFIED
}

data class SlotBalanceSummary(
    val slot: EntrySlot?,
    val coveredSections: Set<PlateSection>,
    val missingSections: Set<PlateSection>,
    val coveredCategories: Set<PlateCategory>,
    val moderationCategories: Set<PlateCategory>,
    val status: SlotBalanceStatus,
    val parsedItems: List<ParsedItemBalance>
)

enum class DayBalanceTier {
    BALANCED,
    NEARLY_BALANCED,
    MISSING_SECTIONS,
    NO_CORE_DATA
}

data class DayBalanceSummary(
    val date: LocalDate,
    val tier: DayBalanceTier,
    val vegUnits: Int,
    val fruitUnits: Int,
    val wholeGrainUnits: Int,
    val proteinUnits: Int,
    val totalCoreUnits: Int,
    val vegShare: Float,
    val fruitShare: Float,
    val vegAndFruitShare: Float,
    val wholeGrainShare: Float,
    val proteinShare: Float,
    val coveredSections: Set<PlateSection>,
    val missingSections: Set<PlateSection>,
    val lightSections: Set<PlateSection>,
    val heavySections: Set<PlateSection>,
    val balancedMainMeals: Int,
    val loggedMainMeals: Int,
    val slotSummaries: List<SlotBalanceSummary>,
    val hasHealthyOils: Boolean,
    val healthyDrinkCount: Int,
    val dairyCount: Int,
    val fruitJuiceCount: Int,
    val sugaryDrinkCount: Int,
    val refinedGrainCount: Int,
    val potatoCount: Int,
    val redOrProcessedMeatCount: Int,
    val alcoholCount: Int,
    val sweetsCount: Int
)

/**
 * Saved override for one item (explicit user edit or cached on-device AI parse).
 */
data class ItemPlateOverride(val spans: List<ParsedFoodSpan>, val source: ParseSource)

/**
 * In-memory view of personal encrypted overrides passed into [MealBalanceParser].
 * A phrase mapped to an empty list in [phraseOverrides] explicitly ignores that phrase.
 */
data class MealBalanceOverrides(
    val itemOverrides: Map<Long, ItemPlateOverride> = emptyMap(),
    val phraseOverrides: Map<String, List<PlateCategory>> = emptyMap()
)
