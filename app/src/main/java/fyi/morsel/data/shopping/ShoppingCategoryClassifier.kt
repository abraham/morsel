package fyi.morsel.data.shopping

import fyi.morsel.data.ItemType
import java.util.Locale

/**
 * Pure-Kotlin deterministic grocery-aisle classifier using explicit frozen prefixes,
 * multi-word phrase overrides, single-word keyword sets, and [ItemType.DRINK] fallback.
 */
internal object ShoppingCategoryClassifier {
    private val WORD_SPLIT_REGEX = Regex("[^\\p{L}\\p{Nd}]+")

    private val PHRASE_OVERRIDES: List<Pair<String, ShoppingCategory>> = listOf(
        // Frozen multi-word items without leading "frozen"
        "ice cream" to ShoppingCategory.FROZEN,
        "sorbet" to ShoppingCategory.FROZEN,
        "gelato" to ShoppingCategory.FROZEN,
        "popsicle" to ShoppingCategory.FROZEN,
        "popsicles" to ShoppingCategory.FROZEN,
        "tater tots" to ShoppingCategory.FROZEN,
        "hash browns" to ShoppingCategory.FROZEN,
        // Nut/seed butters & pantry spreads before "butter" -> DAIRY_AND_EGGS
        "peanut butter" to ShoppingCategory.PANTRY,
        "almond butter" to ShoppingCategory.PANTRY,
        "cashew butter" to ShoppingCategory.PANTRY,
        "sunflower butter" to ShoppingCategory.PANTRY,
        "apple butter" to ShoppingCategory.PANTRY,
        "cocoa butter" to ShoppingCategory.PANTRY,
        "olive oil" to ShoppingCategory.PANTRY,
        "avocado oil" to ShoppingCategory.PANTRY,
        "sesame oil" to ShoppingCategory.PANTRY,
        "coconut oil" to ShoppingCategory.PANTRY,
        "soy sauce" to ShoppingCategory.PANTRY,
        "hot sauce" to ShoppingCategory.PANTRY,
        "tomato sauce" to ShoppingCategory.PANTRY,
        "pasta sauce" to ShoppingCategory.PANTRY,
        "marinara sauce" to ShoppingCategory.PANTRY,
        "bbq sauce" to ShoppingCategory.PANTRY,
        "barbecue sauce" to ShoppingCategory.PANTRY,
        "maple syrup" to ShoppingCategory.PANTRY,
        "chicken broth" to ShoppingCategory.PANTRY,
        "vegetable broth" to ShoppingCategory.PANTRY,
        "beef broth" to ShoppingCategory.PANTRY,
        "salad dressing" to ShoppingCategory.PANTRY,
        "caesar dressing" to ShoppingCategory.PANTRY,
        "ranch dressing" to ShoppingCategory.PANTRY,
        "mac and cheese" to ShoppingCategory.PANTRY,
        "macaroni and cheese" to ShoppingCategory.PANTRY,
        "chips and salsa" to ShoppingCategory.PANTRY,
        // Plant milks & multi-word beverages before "milk" -> DAIRY_AND_EGGS
        "oat milk" to ShoppingCategory.BEVERAGES,
        "almond milk" to ShoppingCategory.BEVERAGES,
        "soy milk" to ShoppingCategory.BEVERAGES,
        "coconut water" to ShoppingCategory.BEVERAGES,
        "sparkling water" to ShoppingCategory.BEVERAGES,
        "mineral water" to ShoppingCategory.BEVERAGES,
        "cold brew" to ShoppingCategory.BEVERAGES,
        "iced coffee" to ShoppingCategory.BEVERAGES,
        "black coffee" to ShoppingCategory.BEVERAGES,
        "green tea" to ShoppingCategory.BEVERAGES,
        "black tea" to ShoppingCategory.BEVERAGES,
        "herbal tea" to ShoppingCategory.BEVERAGES,
        "iced tea" to ShoppingCategory.BEVERAGES,
        "matcha latte" to ShoppingCategory.BEVERAGES,
        "orange juice" to ShoppingCategory.BEVERAGES,
        "apple juice" to ShoppingCategory.BEVERAGES,
        // Dairy multi-word phrases
        "greek yogurt" to ShoppingCategory.DAIRY_AND_EGGS,
        "cream cheese" to ShoppingCategory.DAIRY_AND_EGGS,
        "cottage cheese" to ShoppingCategory.DAIRY_AND_EGGS,
        "sour cream" to ShoppingCategory.DAIRY_AND_EGGS,
        "heavy cream" to ShoppingCategory.DAIRY_AND_EGGS,
        "whipped cream" to ShoppingCategory.DAIRY_AND_EGGS,
        "half and half" to ShoppingCategory.DAIRY_AND_EGGS,
        "hard boiled eggs" to ShoppingCategory.DAIRY_AND_EGGS,
        "scrambled eggs" to ShoppingCategory.DAIRY_AND_EGGS,
        // Meat & seafood multi-word phrases
        "ground beef" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "ground turkey" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "ground pork" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "ground chicken" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "chicken breast" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "chicken thigh" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "chicken thighs" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "pork chop" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "pork chops" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "deli turkey" to ShoppingCategory.MEAT_AND_SEAFOOD,
        "smoked salmon" to ShoppingCategory.MEAT_AND_SEAFOOD,
        // Produce multi-word phrases
        "sweet potato" to ShoppingCategory.PRODUCE,
        "sweet potatoes" to ShoppingCategory.PRODUCE,
        "bell pepper" to ShoppingCategory.PRODUCE,
        "bell peppers" to ShoppingCategory.PRODUCE,
        "brussels sprouts" to ShoppingCategory.PRODUCE,
        "green beans" to ShoppingCategory.PRODUCE,
        "green onions" to ShoppingCategory.PRODUCE,
        "spring mix" to ShoppingCategory.PRODUCE,
        "mixed greens" to ShoppingCategory.PRODUCE,
        "romaine lettuce" to ShoppingCategory.PRODUCE,
        "cherry tomatoes" to ShoppingCategory.PRODUCE,
        // Bakery & grains multi-word phrases
        "english muffin" to ShoppingCategory.BAKERY_AND_GRAINS,
        "english muffins" to ShoppingCategory.BAKERY_AND_GRAINS,
        "pita bread" to ShoppingCategory.BAKERY_AND_GRAINS,
        "sourdough bread" to ShoppingCategory.BAKERY_AND_GRAINS,
        "brown rice" to ShoppingCategory.BAKERY_AND_GRAINS,
        "white rice" to ShoppingCategory.BAKERY_AND_GRAINS,
        "jasmine rice" to ShoppingCategory.BAKERY_AND_GRAINS,
        "rolled oats" to ShoppingCategory.BAKERY_AND_GRAINS,
        "overnight oats" to ShoppingCategory.BAKERY_AND_GRAINS,
        "grain bowl" to ShoppingCategory.BAKERY_AND_GRAINS
    )

    private val PRODUCE_WORDS: Set<String> = setOf(
        "apple", "apples", "apricot", "apricots", "arugula", "asparagus", "avocado", "avocados",
        "banana", "bananas", "basil", "beet", "beets", "berries", "berry", "blackberry", "blackberries",
        "blueberry", "blueberries", "broccoli", "cabbage", "cantaloupe", "carrot", "carrots",
        "cauliflower", "celery", "cherries", "cherry", "chives", "cilantro", "clementine", "clementines",
        "corn", "cucumber", "cucumbers", "dates", "dill", "edamame", "eggplant", "eggplants", "fennel",
        "fig", "figs", "fruit", "garlic", "ginger", "grape", "grapefruit", "grapes", "greens", "herb",
        "herbs", "jalapeno", "jalapenos", "kale", "kiwi", "kiwis", "leek", "leeks", "lemon", "lemons",
        "lettuce", "lime", "limes", "mandarin", "mango", "mangoes", "melon", "mint", "mushroom",
        "mushrooms", "nectarine", "onion", "onions", "orange", "oranges", "parsley", "peach", "peaches",
        "pear", "pears", "peas", "pepper", "peppers", "pineapple", "plum", "plums", "pomegranate",
        "potato", "potatoes", "radish", "radishes", "raspberries", "raspberry", "romaine", "rosemary",
        "salad", "scallion", "scallions", "shallot", "shallots", "spinach", "sprouts", "squash",
        "strawberries", "strawberry", "tangerine", "thyme", "tomato", "tomatoes", "vegetable",
        "vegetables", "veggie", "veggies", "watermelon", "zucchini"
    )

    private val DAIRY_AND_EGGS_WORDS: Set<String> = setOf(
        "brie", "butter", "buttermilk", "cheddar", "cheese", "cream", "egg", "eggs", "feta", "ghee",
        "gouda", "gruyere", "kefir", "milk", "mozzarella", "parmesan", "provolone", "ricotta", "skyr",
        "swiss", "yogurt", "yoghurt"
    )

    private val MEAT_AND_SEAFOOD_WORDS: Set<String> = setOf(
        "anchovies", "bacon", "beef", "brisket", "chicken", "chorizo", "clams", "cod", "crab", "duck",
        "fish", "halibut", "ham", "lamb", "lobster", "mackerel", "meat", "meatball", "meatballs",
        "mussels", "pork", "prawn", "prawns", "prosciutto", "salami", "salmon", "sardines", "sausage",
        "sausages", "scallops", "seafood", "shrimp", "steak", "tempeh", "tilapia", "tofu", "trout",
        "tuna", "turkey", "veal", "venison"
    )

    private val BAKERY_AND_GRAINS_WORDS: Set<String> = setOf(
        "bagel", "bagels", "baguette", "barley", "biscuit", "biscuits", "bread", "brioche", "bun",
        "buns", "cereal", "ciabatta", "couscous", "cracker", "crackers", "croissant", "croissants",
        "croutons", "farro", "flatbread", "focaccia", "granola", "grits", "linguine", "macaroni",
        "muesli", "muffin", "muffins", "naan", "noodle", "noodles", "oat", "oatmeal", "oats", "orzo",
        "pancake", "pancakes", "pasta", "penne", "pita", "polenta", "quinoa", "ramen", "rice", "rigatoni",
        "roll", "rolls", "scone", "scones", "sourdough", "spaghetti", "toast", "tortilla", "tortillas",
        "udon", "waffle", "waffles", "wrap", "wraps"
    )

    private val PANTRY_WORDS: Set<String> = setOf(
        "agave", "almonds", "balsamic", "bean", "beans", "broth", "cacao", "capers", "cashews",
        "chia", "chickpea", "chickpeas", "chili", "chips", "chocolate", "cinnamon", "cocoa", "coconut",
        "condiment", "cornstarch", "curry", "dressing", "flax", "flour", "guacamole", "hazelnuts",
        "honey", "hummus", "jam", "jelly", "ketchup", "lentil", "lentils", "marinara", "mayo",
        "mayonnaise", "miso", "mustard", "nut", "nutella", "nuts", "oil", "olives", "paprika",
        "peanut", "peanuts", "pecans", "pesto", "pickle", "pickles", "pistachios", "popcorn",
        "pretzels", "raisins", "salsa", "salt", "sauce", "seasoning", "seeds", "sesame", "soup",
        "spice", "spices", "stock", "sugar", "syrup", "tahini", "tamari", "vanilla", "vinegar",
        "walnuts"
    )

    private val BEVERAGES_WORDS: Set<String> = setOf(
        "americano", "beer", "beverage", "cappuccino", "chai", "cider", "coffee", "cola", "drink",
        "espresso", "juice", "kombucha", "latte", "lemonade", "matcha", "mocha", "seltzer", "smoothie",
        "soda", "tea", "water", "wine"
    )

    fun classify(
        name: String,
        itemType: ItemType = ItemType.FOOD,
        catalogCategoryLookup: (String) -> ShoppingCategory? = { null }
    ): ShoppingCategory {
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) {
            return if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else ShoppingCategory.OTHER
        }

        val tokens = lower.split(WORD_SPLIT_REGEX).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            return if (itemType == ItemType.DRINK) ShoppingCategory.BEVERAGES else ShoppingCategory.OTHER
        }

        // Rule 1: Explicit frozen qualifier always wins (e.g., "Frozen blueberries" -> FROZEN).
        if (tokens.first() == "frozen" || "frozen" in tokens) {
            return ShoppingCategory.FROZEN
        }

        // Rule 1.5: Exact bundled food catalog aisle match (when available).
        catalogCategoryLookup(name)?.let { catalogCategory ->
            return catalogCategory
        }

        // Rule 2: Multi-word phrase overrides (handles compounds like "peanut butter", "oat milk", "greek yogurt").
        val padded = " ${tokens.joinToString(" ")} "
        for ((phrase, category) in PHRASE_OVERRIDES) {
            if (" $phrase " in padded) return category
        }

        // Rule 3: Single-word curated keyword sets.
        for (token in tokens) {
            when {
                token in PRODUCE_WORDS -> return ShoppingCategory.PRODUCE
                token in DAIRY_AND_EGGS_WORDS -> return ShoppingCategory.DAIRY_AND_EGGS
                token in MEAT_AND_SEAFOOD_WORDS -> return ShoppingCategory.MEAT_AND_SEAFOOD
                token in BAKERY_AND_GRAINS_WORDS -> return ShoppingCategory.BAKERY_AND_GRAINS
                token in PANTRY_WORDS -> return ShoppingCategory.PANTRY
                token in BEVERAGES_WORDS -> return ShoppingCategory.BEVERAGES
            }
        }

        // Rule 4: Parent drink type fallback.
        if (itemType == ItemType.DRINK) return ShoppingCategory.BEVERAGES

        return ShoppingCategory.OTHER
    }
}
