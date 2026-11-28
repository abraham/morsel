package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.ALCOHOL_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.ALCOHOL_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.COFFEE_DAIRY_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.COFFEE_DAIRY_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.FRUIT_JUICE_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.FRUIT_JUICE_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.HEALTHY_DRINK_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.HEALTHY_DRINK_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.NON_FOOD_OR_NEUTRAL_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.SUGARY_DRINK_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.SUGARY_DRINK_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.SWEETS_PHRASES
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.SWEETS_WORDS
import fyi.morsel.data.balance.MealBalanceBeverageAndModerationLexicon.VEGETABLE_JUICE_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.AVOCADO_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.FRUIT_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.FRUIT_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.HEALTHY_OIL_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.HEALTHY_OIL_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.POTATO_FRY_QUALIFIERS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.POTATO_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.POTATO_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.REFINED_GRAIN_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.REFINED_GRAIN_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.SWEET_POTATO_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.VEGETABLE_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.VEGETABLE_WORDS
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.WHOLE_GRAIN_PHRASES
import fyi.morsel.data.balance.MealBalanceProduceAndGrainLexicon.WHOLE_GRAIN_WORDS
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.DAIRY_PHRASES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.DAIRY_WORDS
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.HEALTHY_PROTEIN_PHRASES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.HEALTHY_PROTEIN_WORDS
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.NUT_AND_SEED_PHRASES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.NUT_AND_SEED_WORDS
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.PLANT_PROTEIN_OVERRIDES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.PROTEIN_DAIRY_PHRASES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.RED_OR_PROCESSED_MEAT_PHRASES
import fyi.morsel.data.balance.MealBalanceProteinAndDairyLexicon.RED_OR_PROCESSED_MEAT_WORDS
import fyi.morsel.data.parser.TextNormalizer

/**
 * Deterministic Harvard Healthy Eating Plate classification rules for free-text phrases not
 * directly resolved by a user override or bundled catalog entry.
 */
internal object MealBalanceRules {
    /**
     * Classifies a normalized phrase (1..4 tokens) using exact deterministic Harvard Healthy Eating
     * Plate phrase and qualifier rules. Returns an empty list if the phrase is neutral or does not
     * form a recognized standalone food/drink phrase (allowing n-gram decomposition to isolate
     * individual foods inside longer free-text clauses like `"salmon brown rice broccoli"`).
     */
    fun classifyPhrase(normalized: String, itemType: ItemType): List<PlateCategory> {
        if (normalized.isBlank()) return emptyList()
        if (normalized in NON_FOOD_OR_NEUTRAL_WORDS) return emptyList()

        val tokens = TextNormalizer.tokens(normalized)
        if (tokens.isEmpty()) return emptyList()
        val tokenSet = tokens.toSet()

        // 1. Exact beverage & drink qualifier rules first (avoid matching "orange juice" as whole fruit).
        classifyBeverage(normalized, tokens, tokenSet, itemType)?.let { return it }

        // 2. Sweet potato vs. white potato rule (Harvard explicitly excludes white potatoes from Vegetables).
        classifyPotato(normalized, tokens, tokenSet)?.let { return it }

        // 3. Multi-word grain qualifiers ("100% whole wheat toast", "whole grain pasta", "white bread").
        classifyGrainQualifier(normalized, tokens)?.let { return it }

        // 4. Multi-word exact phrase matches (for 2..4-token phrases).
        if (tokens.size >= 2) {
            return classifyMultiWordPhrase(normalized, tokens, tokenSet)
        }

        // 5. Single-token word lookup.
        return classifySingleWord(tokens.single(), itemType)
    }

    private fun classifyMultiWordPhrase(
        normalized: String,
        tokens: List<String>,
        tokenSet: Set<String>
    ): List<PlateCategory> {
        if (normalized in SWEETS_PHRASES) return listOf(PlateCategory.SWEETS_OR_TREATS)
        if (normalized in PLANT_PROTEIN_OVERRIDES) return listOf(PlateCategory.HEALTHY_PROTEIN)
        if (normalized in PROTEIN_DAIRY_PHRASES) return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY)
        if (normalized in NUT_AND_SEED_PHRASES) {
            return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS)
        }
        if (normalized in HEALTHY_OIL_PHRASES) return listOf(PlateCategory.HEALTHY_OILS)
        if (normalized in WHOLE_GRAIN_PHRASES) return listOf(PlateCategory.WHOLE_GRAINS)
        if (normalized in RED_OR_PROCESSED_MEAT_PHRASES) return listOf(PlateCategory.RED_OR_PROCESSED_MEAT)
        if (normalized in HEALTHY_PROTEIN_PHRASES) return listOf(PlateCategory.HEALTHY_PROTEIN)
        if (normalized in VEGETABLE_PHRASES) return listOf(PlateCategory.VEGETABLES)
        if (normalized in FRUIT_PHRASES) return listOf(PlateCategory.FRUITS)
        if (normalized in REFINED_GRAIN_PHRASES) return listOf(PlateCategory.REFINED_GRAINS)
        if (normalized in DAIRY_PHRASES) return listOf(PlateCategory.DAIRY)

        // Two-word "<ingredient> <dessert>" compounds like "oatmeal cookie", "blueberry muffin", "apple cake".
        if (tokens.size == 2 && tokens.last() in SWEETS_WORDS && normalized !in NUT_AND_SEED_PHRASES) {
            return listOf(PlateCategory.SWEETS_OR_TREATS)
        }
        // Two-word "<plant-milk> latte/cappuccino" or "<flavor> yogurt".
        if (tokens.size == 2 && tokens.first() == "greek" && tokens.last() in setOf("yogurt", "yoghurt")) {
            return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY)
        }
        if ("veggie" in tokenSet && tokens.last() in setOf("burger", "burgers", "sausage", "sausages")) {
            return listOf(PlateCategory.HEALTHY_PROTEIN)
        }
        return emptyList()
    }

    private fun classifySingleWord(word: String, itemType: ItemType): List<PlateCategory> = when {
        word in AVOCADO_WORDS -> listOf(PlateCategory.VEGETABLES, PlateCategory.HEALTHY_OILS)
        word in NUT_AND_SEED_WORDS -> listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS)
        word in HEALTHY_OIL_WORDS -> listOf(PlateCategory.HEALTHY_OILS)
        word in WHOLE_GRAIN_WORDS -> listOf(PlateCategory.WHOLE_GRAINS)
        word in RED_OR_PROCESSED_MEAT_WORDS -> listOf(PlateCategory.RED_OR_PROCESSED_MEAT)
        word in HEALTHY_PROTEIN_WORDS -> listOf(PlateCategory.HEALTHY_PROTEIN)
        word in VEGETABLE_WORDS -> listOf(PlateCategory.VEGETABLES)
        word in FRUIT_WORDS -> listOf(PlateCategory.FRUITS)
        word in REFINED_GRAIN_WORDS -> listOf(PlateCategory.REFINED_GRAINS)
        word in DAIRY_WORDS -> listOf(PlateCategory.DAIRY)
        word in SWEETS_WORDS -> listOf(PlateCategory.SWEETS_OR_TREATS)
        itemType == ItemType.DRINK && word in HEALTHY_DRINK_WORDS -> listOf(PlateCategory.HEALTHY_DRINK)
        else -> emptyList()
    }

    private fun classifyGrainQualifier(normalized: String, tokens: List<String>): List<PlateCategory>? {
        if (tokens.size < 2) return null
        val last = tokens.last()
        val isGrainNoun = last in REFINED_GRAIN_WORDS || last in WHOLE_GRAIN_WORDS || last in setOf("muffin", "muffins")
        if (!isGrainNoun) return null
        val hasWholePrefix = normalized.startsWith("whole wheat ") ||
            normalized.startsWith("whole-wheat ") ||
            normalized.startsWith("whole grain ") ||
            normalized.startsWith("whole-grain ") ||
            normalized.startsWith("100% whole ") ||
            normalized.startsWith("sprouted ")
        if (hasWholePrefix) return listOf(PlateCategory.WHOLE_GRAINS)
        return null
    }

    private fun classifyBeverage(
        normalized: String,
        tokens: List<String>,
        tokenSet: Set<String>,
        itemType: ItemType
    ): List<PlateCategory>? {
        if (normalized in ALCOHOL_PHRASES || (tokens.size == 1 && tokens.single() in ALCOHOL_WORDS)) {
            return listOf(PlateCategory.ALCOHOL)
        }
        if (normalized in VEGETABLE_JUICE_PHRASES) {
            return listOf(PlateCategory.VEGETABLES)
        }
        if (normalized in FRUIT_JUICE_PHRASES || (tokens.size == 1 && tokens.single() in FRUIT_JUICE_WORDS)) {
            return listOf(PlateCategory.FRUIT_JUICE)
        }
        if (normalized != "club soda" &&
            (normalized in SUGARY_DRINK_PHRASES || (tokens.size == 1 && tokens.single() in SUGARY_DRINK_WORDS))
        ) {
            return listOf(PlateCategory.SUGARY_DRINK)
        }
        if (normalized == "soy milk" || normalized == "soymilk") {
            return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_DRINK)
        }

        // Unsweetened/iced modifiers on healthy drinks ("unsweetened green tea", "iced black coffee").
        if (tokens.size in 2..3 && tokens.first() in setOf("unsweetened", "iced", "hot", "decaf", "cold")) {
            val rest = tokens.drop(1).joinToString(" ")
            if (rest in HEALTHY_DRINK_PHRASES || (tokens.size == 2 && rest in HEALTHY_DRINK_WORDS)) {
                return listOf(PlateCategory.HEALTHY_DRINK)
            }
        }

        // Coffee + dairy drinks (latte, cappuccino, flat white) unless explicitly plant milk.
        val isPlantMilkDrink = normalized.contains("oat milk") ||
            normalized.contains("almond milk") ||
            normalized.contains("coconut milk")
        if (normalized in COFFEE_DAIRY_PHRASES ||
            (tokens.size == 1 && tokens.single() in COFFEE_DAIRY_WORDS) ||
            (isPlantMilkDrink && tokens.last() in COFFEE_DAIRY_WORDS)
        ) {
            return if (isPlantMilkDrink) {
                listOf(PlateCategory.HEALTHY_DRINK)
            } else {
                listOf(PlateCategory.HEALTHY_DRINK, PlateCategory.DAIRY)
            }
        }

        if (normalized == "club soda" ||
            normalized in HEALTHY_DRINK_PHRASES ||
            (tokens.size == 1 && tokens.single() in HEALTHY_DRINK_WORDS)
        ) {
            if (itemType == ItemType.DRINK || tokenSet.none { it in SWEETS_WORDS || it in REFINED_GRAIN_WORDS }) {
                return listOf(PlateCategory.HEALTHY_DRINK)
            }
        }

        // Smoothies logged as DRINK (2..3 tokens ending in "smoothie").
        if (itemType == ItemType.DRINK && tokens.last() == "smoothie") {
            val cats = buildList {
                if (tokenSet.any { it in VEGETABLE_WORDS } || "green" in tokenSet) add(PlateCategory.VEGETABLES)
                if (tokenSet.any { it in FRUIT_WORDS } || isEmpty()) add(PlateCategory.FRUITS)
                if (tokenSet.any { it in HEALTHY_PROTEIN_WORDS || it in NUT_AND_SEED_WORDS } ||
                    "protein" in tokenSet
                ) {
                    add(PlateCategory.HEALTHY_PROTEIN)
                }
            }
            return cats.distinct()
        }

        return null
    }

    private fun classifyPotato(normalized: String, tokens: List<String>, tokenSet: Set<String>): List<PlateCategory>? {
        if (normalized in SWEET_POTATO_PHRASES) {
            return listOf(PlateCategory.VEGETABLES)
        }
        if (tokens.size in 2..3 && containsAnyPhrase(normalized, SWEET_POTATO_PHRASES)) {
            return when {
                tokens.last() in POTATO_FRY_QUALIFIERS -> listOf(PlateCategory.POTATOES)
                tokens.last() in SWEETS_WORDS -> listOf(PlateCategory.SWEETS_OR_TREATS)
                else -> null
            }
        }
        if (normalized in POTATO_PHRASES || (tokens.size == 1 && tokens.single() in POTATO_WORDS)) {
            if ("fry" in tokenSet && ("stir" in tokenSet || "pan" in tokenSet || "air" in tokenSet)) {
                return null
            }
            return listOf(PlateCategory.POTATOES)
        }
        return null
    }

    private fun containsAnyPhrase(normalized: String, phrases: Collection<String>): Boolean = phrases.any { phrase ->
        containsWholePhrase(normalized, phrase)
    }

    internal fun containsWholePhrase(haystack: String, needle: String): Boolean {
        if (haystack == needle) return true
        var start = haystack.indexOf(needle)
        while (start >= 0) {
            val beforeOk = start == 0 || !haystack[start - 1].isLetterOrDigit()
            val end = start + needle.length
            val afterOk = end == haystack.length || !haystack[end].isLetterOrDigit()
            if (beforeOk && afterOk) return true
            start = haystack.indexOf(needle, start + 1)
        }
        return false
    }
}
