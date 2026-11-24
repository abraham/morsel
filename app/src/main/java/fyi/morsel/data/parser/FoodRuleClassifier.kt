package fyi.morsel.data.parser

import fyi.morsel.data.ItemType
import fyi.morsel.data.balance.MealBalanceRules
import fyi.morsel.data.balance.PlateCategory
import fyi.morsel.data.shopping.ShoppingCategory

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

    private val FROZEN_PHRASES = setOf(
        "ice cream",
        "sorbet",
        "gelato",
        "popsicle",
        "popsicles",
        "tater tots",
        "hash browns",
        "frozen yogurt"
    )

    private val PANTRY_PHRASES = setOf(
        "peanut butter",
        "almond butter",
        "cashew butter",
        "sunflower butter",
        "apple butter",
        "cocoa butter",
        "olive oil",
        "avocado oil",
        "sesame oil",
        "coconut oil",
        "soy sauce",
        "hot sauce",
        "tomato sauce",
        "pasta sauce",
        "marinara sauce",
        "bbq sauce",
        "barbecue sauce",
        "maple syrup",
        "chicken broth",
        "vegetable broth",
        "beef broth",
        "salad dressing",
        "caesar dressing",
        "ranch dressing",
        "mac and cheese",
        "macaroni and cheese",
        "chips and salsa"
    )

    private val BEVERAGE_PHRASES = setOf(
        "oat milk",
        "almond milk",
        "soy milk",
        "coconut water",
        "sparkling water",
        "mineral water",
        "cold brew",
        "iced coffee",
        "black coffee",
        "green tea",
        "black tea",
        "herbal tea",
        "iced tea",
        "matcha latte",
        "orange juice",
        "apple juice"
    )

    private val DAIRY_AND_EGGS_PHRASES = setOf(
        "greek yogurt",
        "cream cheese",
        "cottage cheese",
        "sour cream",
        "heavy cream",
        "whipped cream",
        "half and half",
        "hard boiled eggs",
        "scrambled eggs"
    )

    private val DAIRY_AND_EGGS_WORDS = setOf(
        "brie", "butter", "buttermilk", "cheddar", "cheese", "cream", "egg", "eggs", "feta", "ghee",
        "gouda", "gruyere", "kefir", "milk", "mozzarella", "parmesan", "provolone", "ricotta", "skyr",
        "swiss", "yogurt", "yoghurt"
    )

    private val PANTRY_WORDS = setOf(
        "agave", "almond", "almonds", "balsamic", "bean", "beans", "broth", "cacao", "capers",
        "cashew", "cashews", "chia", "chickpea", "chickpeas", "chili", "chips", "chocolate",
        "cinnamon", "cocoa", "coconut", "condiment", "cornstarch", "curry", "dressing", "flax",
        "flaxseed", "flour", "guacamole", "hazelnut", "hazelnuts", "honey", "hummus", "jam", "jelly",
        "ketchup", "lentil", "lentils", "marinara", "mayo", "mayonnaise", "miso", "mustard", "nut",
        "nutella", "nuts", "oil", "olive", "olives", "paprika", "peanut", "peanuts", "pecan",
        "pecans", "pesto", "pickle", "pickles", "pistachio", "pistachios", "popcorn", "pretzel",
        "pretzels", "raisin", "raisins", "salsa", "salt", "sauce", "seasoning", "seed", "seeds",
        "sesame", "soup", "spice", "spices", "stock", "sugar", "syrup", "tahini", "tamari",
        "vanilla", "vinegar", "walnut", "walnuts"
    )

    private val MEAT_AND_SEAFOOD_WORDS = setOf(
        "anchovies", "bacon", "beef", "brisket", "chicken", "chorizo", "clams", "cod", "crab", "duck",
        "fish", "halibut", "ham", "lamb", "lobster", "mackerel", "meat", "meatball", "meatballs",
        "mussels", "pork", "prawn", "prawns", "prosciutto", "salami", "salmon", "sardines", "sausage",
        "sausages", "scallops", "seafood", "shrimp", "steak", "tempeh", "tilapia", "tofu", "trout",
        "tuna", "turkey", "veal", "venison"
    )

    private val BAKERY_AND_GRAINS_WORDS = setOf(
        "bagel", "bagels", "baguette", "barley", "biscuit", "biscuits", "bread", "brioche", "bun",
        "buns", "cereal", "ciabatta", "couscous", "cracker", "crackers", "croissant", "croissants",
        "croutons", "farro", "flatbread", "focaccia", "granola", "grits", "linguine", "macaroni",
        "muesli", "muffin", "muffins", "naan", "noodle", "noodles", "oat", "oatmeal", "oats", "orzo",
        "pancake", "pancakes", "pasta", "penne", "pita", "polenta", "quinoa", "ramen", "rice",
        "rigatoni", "roll", "rolls", "scone", "scones", "sourdough", "spaghetti", "toast",
        "tortilla", "tortillas", "udon", "waffle", "waffles", "wrap", "wraps"
    )

    private val BEVERAGES_WORDS = setOf(
        "alcohol", "americano", "beer", "beverage", "caffeine", "cappuccino", "chai", "cider",
        "cocktail", "cocktails", "coffee", "cola", "drink", "espresso", "juice", "kombucha",
        "latte", "lemonade", "matcha", "mocha", "seltzer", "smoothie", "soda", "tea", "water",
        "wine"
    )

    /**
     * Classifies a normalized phrase (1..4 tokens) deterministically across Healthy Eating Plate
     * categories, grocery aisle, and inferred [ItemType]. Returns `null` when unrecognized.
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
        val shoppingCategory = classifyShoppingCategory(normalized, hintedType)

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

    /**
     * Unified grocery-aisle classifier honoring explicit `"frozen"` prefixes, bundled catalog
     * lookups, pantry/beverage/dairy multi-word overrides, plate-category fallback, and
     * [ItemType.DRINK] fallback.
     */
    fun classifyShoppingCategory(
        rawName: String,
        itemType: ItemType = ItemType.FOOD,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null }
    ): ShoppingCategory {
        val normalized = TextNormalizer.normalize(rawName)
        if (normalized.isEmpty()) {
            return if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else ShoppingCategory.OTHER
        }
        val tokens = TextNormalizer.tokens(normalized)
        if (tokens.isEmpty()) {
            return if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else ShoppingCategory.OTHER
        }

        // 1. Explicit frozen qualifier always wins (e.g., "Frozen blueberries" -> FROZEN).
        if ("frozen" in tokens) return ShoppingCategory.FROZEN

        // 2. Bundled catalog aisle lookup (when provided).
        catalogCategoryLookup(rawName)?.let { return it }

        // 3. Multi-word grocery aisle overrides.
        val padded = " ${tokens.joinToString(" ")} "
        if (FROZEN_PHRASES.any { " $it " in padded }) return ShoppingCategory.FROZEN
        if (PANTRY_PHRASES.any { " $it " in padded }) return ShoppingCategory.PANTRY
        if (BEVERAGE_PHRASES.any { " $it " in padded }) return ShoppingCategory.BEVERAGES
        if (DAIRY_AND_EGGS_PHRASES.any { " $it " in padded }) return ShoppingCategory.DAIRY_AND_EGGS

        // 4. Single-word grocery aisle sets (checked before generic plate fallback so eggs -> DAIRY,
        // beans/nuts/oils/salsa -> PANTRY, poultry/fish/tofu -> MEAT_AND_SEAFOOD).
        for (token in tokens) {
            when {
                token in DAIRY_AND_EGGS_WORDS -> return ShoppingCategory.DAIRY_AND_EGGS
                token in MEAT_AND_SEAFOOD_WORDS -> return ShoppingCategory.MEAT_AND_SEAFOOD
                token in BAKERY_AND_GRAINS_WORDS -> return ShoppingCategory.BAKERY_AND_GRAINS
                token in PANTRY_WORDS -> return ShoppingCategory.PANTRY
                token in BEVERAGES_WORDS -> return ShoppingCategory.BEVERAGES
            }
        }

        // 5. Healthy Eating Plate deterministic rules fallback (covers full produce/fruit/etc. vocabulary).
        val plateCats = MealBalanceRules.classifyPhrase(normalized, itemType)
        if (plateCats.isNotEmpty()) {
            return fallbackShoppingCategory(plateCats.first(), itemType)
        }
        for (token in tokens) {
            val wordCats = MealBalanceRules.classifyPhrase(token, itemType)
            if (wordCats.isNotEmpty()) {
                return fallbackShoppingCategory(wordCats.first(), itemType)
            }
        }

        // 6. Parent drink type fallback.
        return if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else ShoppingCategory.OTHER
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
