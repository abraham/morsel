package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceRules
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory
import fyi.morsel.data.shopping.ShoppingCategoryClassifier

/**
 * Unified deterministic fallback classifier combining Healthy Eating Plate rules, grocery-aisle
 * rules, and food-vs-drink inference in one pass.
 */
object FoodRuleClassifier {
    private val DRINK_PLATE_CATEGORIES = setOf(
        PlateCategory.HEALTHY_DRINK,
        PlateCategory.FRUIT_JUICE,
        PlateCategory.SUGARY_DRINK,
        PlateCategory.ALCOHOL
    )
    private val FROZEN_PREFIX_REGEX = Regex("(?i)^frozen\\s+")

    /**
     * Classifies a normalized phrase (1..4 tokens) deterministically. Returns `null` when neither
     * plate rules nor grocery-aisle rules recognize the phrase.
     */
    fun classifyPhrase(normalized: String, hintedType: ItemType = ItemType.FOOD): DeterministicFoodClassification? {
        if (normalized.isBlank()) return null

        val isFrozenPrefixed = FROZEN_PREFIX_REGEX.containsMatchIn(normalized)
        val lookupForPlate = if (isFrozenPrefixed) {
            normalized.replaceFirst(FROZEN_PREFIX_REGEX, "").trim()
        } else {
            normalized
        }

        val plateCategories = MealBalanceRules.classifyPhrase(lookupForPlate, hintedType)
        val shoppingCategory = ShoppingCategoryClassifier.classify(normalized, hintedType)

        val inferredType = when {
            plateCategories.isNotEmpty() && plateCategories.all { it in DRINK_PLATE_CATEGORIES } -> ItemType.DRINK
            plateCategories.any { it in DRINK_PLATE_CATEGORIES } && hintedType == ItemType.DRINK -> ItemType.DRINK
            shoppingCategory == ShoppingCategory.BEVERAGES -> ItemType.DRINK
            else -> hintedType
        }

        val resolvedShopping = when {
            isFrozenPrefixed -> ShoppingCategory.FROZEN
            shoppingCategory != ShoppingCategory.OTHER -> shoppingCategory
            plateCategories.isNotEmpty() -> fallbackShoppingCategory(plateCategories.first(), inferredType)
            else -> ShoppingCategory.OTHER
        }

        if (plateCategories.isEmpty() && resolvedShopping == ShoppingCategory.OTHER) {
            return null
        }

        return DeterministicFoodClassification(
            inferredType = inferredType,
            shoppingCategory = resolvedShopping,
            plateCategories = plateCategories
        )
    }

    internal fun fallbackShoppingCategory(primary: PlateCategory, itemType: ItemType): ShoppingCategory =
        when (primary) {
            PlateCategory.VEGETABLES,
            PlateCategory.FRUITS,
            PlateCategory.POTATOES -> ShoppingCategory.PRODUCE

            PlateCategory.WHOLE_GRAINS,
            PlateCategory.REFINED_GRAINS -> ShoppingCategory.BAKERY_AND_GRAINS

            PlateCategory.HEALTHY_PROTEIN,
            PlateCategory.RED_OR_PROCESSED_MEAT -> ShoppingCategory.MEAT_AND_SEAFOOD

            PlateCategory.DAIRY -> ShoppingCategory.DAIRY_AND_EGGS

            PlateCategory.HEALTHY_OILS,
            PlateCategory.SWEETS_OR_TREATS -> ShoppingCategory.PANTRY

            PlateCategory.HEALTHY_DRINK,
            PlateCategory.FRUIT_JUICE,
            PlateCategory.SUGARY_DRINK,
            PlateCategory.ALCOHOL -> ShoppingCategory.BEVERAGES
        }.let { mapped ->
            if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else mapped
        }
}
