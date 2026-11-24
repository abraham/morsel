package fyi.morsel.data.balance

import fyi.morsel.data.ItemType
import fyi.morsel.data.autocomplete.FoodTextNormalizer

/**
 * Deterministic Harvard Healthy Eating Plate classification rules for free-text phrases not
 * directly resolved by a user override or bundled catalog entry.
 */
internal object MealBalanceRules {
    private val SWEET_POTATO_PHRASES = listOf("sweet potato", "sweet potatoes", "yam", "yams")
    private val POTATO_FRY_QUALIFIERS = setOf("fries", "fry", "chips", "chip", "tots")

    private val POTATO_PHRASES = listOf(
        "french fries",
        "french fry",
        "tater tots",
        "tater tot",
        "hash browns",
        "hash brown",
        "hashbrowns",
        "hashbrown",
        "mashed potatoes",
        "mashed potato",
        "baked potato",
        "baked potatoes",
        "roasted potatoes",
        "roasted potato",
        "potato salad",
        "potato chips",
        "potato chip",
        "potato wedges",
        "home fries",
        "curly fries",
        "waffle fries",
        "steak fries",
        "shoestring fries",
        "loaded potato",
        "scalloped potatoes",
        "au gratin potatoes",
        "patatas bravas",
        "boxty",
        "latke",
        "latkes",
        "gnocchi",
        "aloo"
    )
    private val POTATO_WORDS = setOf("potato", "potatoes", "fries", "fry", "spuds")

    private val WHOLE_GRAIN_PHRASES = listOf(
        "whole wheat",
        "whole-wheat",
        "whole grain",
        "whole-grain",
        "100% whole",
        "sprouted grain",
        "sprouted wheat",
        "sprouted bread",
        "ezekiel bread",
        "brown rice",
        "wild rice",
        "black rice",
        "red rice",
        "forbidden rice",
        "steel cut oats",
        "steel-cut oats",
        "rolled oats",
        "overnight oats",
        "wheat berries",
        "wheat berry",
        "cracked wheat",
        "rye bread",
        "pumpernickel",
        "corn tortilla",
        "corn tortillas",
        "soba noodles",
        "buckwheat noodles",
        "oat bran",
        "wheat bran"
    )
    private val WHOLE_GRAIN_WORDS = setOf(
        "quinoa",
        "oats",
        "oatmeal",
        "barley",
        "farro",
        "bulgur",
        "buckwheat",
        "millet",
        "spelt",
        "amaranth",
        "teff",
        "freekeh",
        "kamut",
        "granola",
        "muesli",
        "popcorn",
        "sorghum"
    )

    private val PLANT_PROTEIN_OVERRIDES = listOf(
        "veggie burger",
        "black bean burger",
        "bean burger",
        "lentil burger",
        "tofu burger",
        "impossible burger",
        "beyond burger",
        "plant-based burger",
        "plant based burger",
        "tofu bacon",
        "tempeh bacon",
        "tofu scramble",
        "veggie sausage",
        "plant-based sausage",
        "plant based sausage",
        "beyond sausage",
        "impossible sausage",
        "soy milk",
        "soymilk",
        "soy yogurt"
    )

    private val PROTEIN_DAIRY_PHRASES = listOf(
        "greek yogurt",
        "greek yoghurt",
        "cottage cheese",
        "icelandic yogurt",
        "skyr",
        "ricotta"
    )

    private val NUT_AND_SEED_PHRASES = listOf(
        "peanut butter",
        "almond butter",
        "cashew butter",
        "sunflower butter",
        "sunflower seed butter",
        "sunflower seeds",
        "sunflower seed",
        "pumpkin seeds",
        "pumpkin seed",
        "chia seeds",
        "chia seed",
        "flax seeds",
        "flax seed",
        "flaxseed",
        "hemp seeds",
        "hemp seed",
        "hemp hearts",
        "sesame seeds",
        "sesame seed",
        "pine nuts",
        "pine nut",
        "brazil nuts",
        "brazil nut",
        "macadamia nuts",
        "mixed nuts",
        "trail mix",
        "nut butter"
    )
    private val NUT_AND_SEED_WORDS = setOf(
        "almond",
        "almonds",
        "walnut",
        "walnuts",
        "pecan",
        "pecans",
        "cashew",
        "cashews",
        "pistachio",
        "pistachios",
        "hazelnut",
        "hazelnuts",
        "macadamia",
        "peanut",
        "peanuts",
        "pepita",
        "pepitas",
        "chia",
        "flax",
        "flaxseed",
        "tahini"
    )

    private val HEALTHY_OIL_PHRASES = listOf(
        "olive oil",
        "extra virgin olive oil",
        "avocado oil",
        "canola oil",
        "sesame oil",
        "sunflower oil",
        "peanut oil",
        "walnut oil",
        "flaxseed oil",
        "grapeseed oil",
        "safflower oil",
        "corn oil",
        "soybean oil",
        "vegetable oil",
        "oil and vinegar",
        "salad dressing",
        "balsamic vinaigrette",
        "italian dressing",
        "lemon vinaigrette"
    )
    private val HEALTHY_OIL_WORDS = setOf("evoo", "vinaigrette", "pesto", "olives", "olive")

    private val AVOCADO_WORDS = setOf("avocado", "avocados", "guacamole", "guac")

    private val RED_OR_PROCESSED_MEAT_PHRASES = listOf(
        "hot dog",
        "hot dogs",
        "corned beef",
        "roast beef",
        "ground beef",
        "beef jerky",
        "pulled pork",
        "pork chop",
        "pork chops",
        "pork belly",
        "pork loin",
        "pork tenderloin",
        "deli meat",
        "deli ham",
        "deli turkey",
        "lunch meat",
        "turkey bacon",
        "chicken sausage",
        "turkey sausage",
        "italian sausage",
        "breakfast sausage",
        "filet mignon",
        "new york strip",
        "prime rib",
        "baby back ribs",
        "short ribs",
        "lamb chop",
        "lamb chops",
        "carne asada",
        "al pastor",
        "bangers and mash",
        "surf and turf"
    )
    private val RED_OR_PROCESSED_MEAT_WORDS = setOf(
        "bacon",
        "sausage",
        "sausages",
        "hotdog",
        "hotdogs",
        "salami",
        "pepperoni",
        "bologna",
        "prosciutto",
        "chorizo",
        "pastrami",
        "ham",
        "spam",
        "bratwurst",
        "kielbasa",
        "andouille",
        "pancetta",
        "mortadella",
        "capicola",
        "beef",
        "steak",
        "ribeye",
        "sirloin",
        "brisket",
        "hamburger",
        "burger",
        "cheeseburger",
        "meatball",
        "meatballs",
        "meatloaf",
        "pork",
        "carnitas",
        "ribs",
        "lamb",
        "veal",
        "venison",
        "bison",
        "mutton",
        "jerky",
        "frankfurter",
        "wiener"
    )

    private val HEALTHY_PROTEIN_PHRASES = listOf(
        "black beans",
        "black bean",
        "pinto beans",
        "pinto bean",
        "kidney beans",
        "kidney bean",
        "navy beans",
        "cannellini beans",
        "garbanzo beans",
        "refried beans",
        "baked beans",
        "white beans",
        "lima beans",
        "fava beans",
        "adzuki beans",
        "mung beans",
        "split peas",
        "split pea",
        "black eyed peas",
        "chicken breast",
        "chicken thigh",
        "chicken thighs",
        "rotisserie chicken",
        "grilled chicken",
        "baked chicken",
        "roast chicken",
        "ground chicken",
        "ground turkey",
        "turkey breast",
        "smoked salmon",
        "hard boiled egg",
        "hard boiled eggs",
        "scrambled eggs",
        "fried egg",
        "fried eggs",
        "poached egg",
        "poached eggs",
        "soft boiled egg",
        "egg whites",
        "egg white",
        "egg salad",
        "tuna salad",
        "chicken salad",
        "protein shake",
        "protein powder"
    )
    private val HEALTHY_PROTEIN_WORDS = setOf(
        "chicken",
        "turkey",
        "duck",
        "poultry",
        "salmon",
        "tuna",
        "cod",
        "halibut",
        "tilapia",
        "trout",
        "mackerel",
        "sardine",
        "sardines",
        "anchovy",
        "anchovies",
        "herring",
        "bass",
        "snapper",
        "mahi",
        "swordfish",
        "catfish",
        "haddock",
        "pollock",
        "flounder",
        "barramundi",
        "shrimp",
        "prawn",
        "prawns",
        "crab",
        "lobster",
        "scallop",
        "scallops",
        "clam",
        "clams",
        "mussel",
        "mussels",
        "oyster",
        "oysters",
        "squid",
        "calamari",
        "octopus",
        "fish",
        "seafood",
        "sashimi",
        "ceviche",
        "beans",
        "bean",
        "chickpea",
        "chickpeas",
        "lentil",
        "lentils",
        "edamame",
        "soybean",
        "soybeans",
        "tofu",
        "tempeh",
        "seitan",
        "hummus",
        "falafel",
        "dal",
        "dahl",
        "chana",
        "egg",
        "eggs",
        "omelette",
        "omelet",
        "frittata",
        "shakshuka"
    )

    private val ALCOHOL_PHRASES = listOf(
        "red wine",
        "white wine",
        "rose wine",
        "sparkling wine",
        "hard seltzer",
        "hard cider",
        "old fashioned",
        "bloody mary",
        "gin and tonic",
        "whiskey sour",
        "pina colada",
        "long island",
        "aperol spritz",
        "espresso martini",
        "dark and stormy",
        "moscow mule",
        "rum and coke",
        "irish coffee",
        "amber ale",
        "pale ale",
        "craft beer",
        "light beer",
        "draft beer",
        "dry martini"
    )
    private val ALCOHOL_WORDS = setOf(
        "wine",
        "beer",
        "ale",
        "ipa",
        "lager",
        "stout",
        "pilsner",
        "porter",
        "cocktail",
        "margarita",
        "mojito",
        "martini",
        "negroni",
        "spritz",
        "whiskey",
        "whisky",
        "bourbon",
        "scotch",
        "vodka",
        "gin",
        "rum",
        "tequila",
        "mezcal",
        "sake",
        "soju",
        "champagne",
        "prosecco",
        "cava",
        "sangria",
        "mimosa",
        "bellini",
        "paloma",
        "daiquiri",
        "manhattan",
        "cosmopolitan",
        "amaro",
        "brandy",
        "cognac",
        "vermouth",
        "absinthe",
        "mead"
    )

    private val SUGARY_DRINK_PHRASES = listOf(
        "sweet tea",
        "sweetened tea",
        "sweetened iced tea",
        "iced mocha",
        "caramel macchiato",
        "vanilla latte",
        "pumpkin spice latte",
        "chai latte",
        "dirty chai",
        "bubble tea",
        "milk tea",
        "boba tea",
        "energy drink",
        "sports drink",
        "fruit punch",
        "root beer",
        "ginger ale",
        "ginger beer",
        "cream soda",
        "club soda",
        "dr pepper",
        "mountain dew",
        "red bull",
        "hot chocolate",
        "hot cocoa",
        "chocolate milk",
        "strawberry milk",
        "banana milk",
        "agua fresca",
        "arnold palmer",
        "thai iced tea",
        "vietnamese iced coffee",
        "spanish latte"
    )
    private val SUGARY_DRINK_WORDS = setOf(
        "soda",
        "cola",
        "coke",
        "pepsi",
        "sprite",
        "fanta",
        "lemonade",
        "limeade",
        "gatorade",
        "powerade",
        "frappuccino",
        "frappe",
        "mocha",
        "milkshake",
        "boba",
        "horchata",
        "slushie",
        "slurpee"
    )

    private val VEGETABLE_JUICE_PHRASES = listOf(
        "tomato juice",
        "vegetable juice",
        "veggie juice",
        "celery juice",
        "carrot juice",
        "beet juice",
        "green juice",
        "v8"
    )

    private val FRUIT_JUICE_PHRASES = listOf(
        "orange juice",
        "apple juice",
        "grape juice",
        "cranberry juice",
        "grapefruit juice",
        "pineapple juice",
        "pomegranate juice",
        "lemon juice",
        "lime juice",
        "mango juice",
        "peach juice",
        "cherry juice",
        "tart cherry juice",
        "prune juice",
        "apple cider"
    )
    private val FRUIT_JUICE_WORDS = setOf("juice", "oj", "nectar")

    private val HEALTHY_DRINK_PHRASES = listOf(
        "sparkling water",
        "mineral water",
        "soda water",
        "tonic water",
        "coconut water",
        "lemon water",
        "ice water",
        "tap water",
        "filtered water",
        "still water",
        "black coffee",
        "drip coffee",
        "iced coffee",
        "cold brew",
        "pour over",
        "french press",
        "green tea",
        "black tea",
        "white tea",
        "oolong tea",
        "herbal tea",
        "iced tea",
        "unsweetened tea",
        "unsweetened iced tea",
        "chamomile tea",
        "peppermint tea",
        "mint tea",
        "ginger tea",
        "hibiscus tea",
        "rooibos tea",
        "earl grey",
        "english breakfast tea",
        "jasmine tea",
        "matcha tea",
        "sencha",
        "genmaicha",
        "hojicha",
        "almond milk",
        "oat milk",
        "la croix"
    )
    private val HEALTHY_DRINK_WORDS = setOf(
        "water",
        "seltzer",
        "coffee",
        "espresso",
        "americano",
        "cortado",
        "lungo",
        "ristretto",
        "tea",
        "matcha",
        "tisane",
        "kombucha",
        "yerba",
        "mate"
    )
    private val COFFEE_DAIRY_WORDS = setOf("latte", "cappuccino", "macchiato")
    private val COFFEE_DAIRY_PHRASES = listOf("flat white", "cafe au lait", "café au lait", "breve")

    private val VEGETABLE_PHRASES = listOf(
        "bell pepper",
        "bell peppers",
        "red pepper",
        "green pepper",
        "yellow pepper",
        "brussels sprouts",
        "brussel sprouts",
        "green beans",
        "string beans",
        "snap peas",
        "sugar snap peas",
        "snow peas",
        "green peas",
        "green onions",
        "green onion",
        "spring onions",
        "spring mix",
        "mixed greens",
        "salad greens",
        "leafy greens",
        "romaine lettuce",
        "iceberg lettuce",
        "butter lettuce",
        "cherry tomatoes",
        "grape tomatoes",
        "sun dried tomatoes",
        "bok choy",
        "napa cabbage",
        "red cabbage",
        "collard greens",
        "mustard greens",
        "turnip greens",
        "swiss chard",
        "butternut squash",
        "acorn squash",
        "spaghetti squash",
        "yellow squash",
        "summer squash",
        "delicata squash",
        "baby carrots",
        "baby spinach",
        "baby kale",
        "baby arugula",
        "artichoke hearts",
        "hearts of palm",
        "bamboo shoots",
        "water chestnuts",
        "bean sprouts",
        "alfalfa sprouts",
        "pico de gallo",
        "side salad",
        "green salad",
        "garden salad",
        "house salad",
        "caesar salad",
        "greek salad",
        "cobb salad",
        "seaweed salad",
        "cucumber salad",
        "caprese salad",
        "broccoli rabe",
        "rapini",
        "shiitake mushrooms",
        "portobello mushroom",
        "cremini mushrooms"
    )
    private val VEGETABLE_WORDS = setOf(
        "spinach",
        "kale",
        "arugula",
        "lettuce",
        "romaine",
        "broccoli",
        "broccolini",
        "cauliflower",
        "carrot",
        "carrots",
        "tomato",
        "tomatoes",
        "cucumber",
        "cucumbers",
        "pepper",
        "peppers",
        "jalapeno",
        "jalapenos",
        "serrano",
        "poblano",
        "habanero",
        "onion",
        "onions",
        "shallot",
        "shallots",
        "scallion",
        "scallions",
        "leek",
        "leeks",
        "garlic",
        "asparagus",
        "zucchini",
        "courgette",
        "squash",
        "pumpkin",
        "eggplant",
        "aubergine",
        "mushroom",
        "mushrooms",
        "cabbage",
        "celery",
        "radish",
        "radishes",
        "daikon",
        "beet",
        "beets",
        "beetroot",
        "turnip",
        "turnips",
        "parsnip",
        "parsnips",
        "rutabaga",
        "fennel",
        "artichoke",
        "artichokes",
        "okra",
        "corn",
        "chard",
        "watercress",
        "endive",
        "radicchio",
        "escarole",
        "jicama",
        "kohlrabi",
        "tomatillo",
        "tomatillos",
        "sprouts",
        "microgreens",
        "seaweed",
        "nori",
        "wakame",
        "kimchi",
        "sauerkraut",
        "coleslaw",
        "slaw",
        "salad",
        "greens",
        "veggie",
        "veggies",
        "vegetable",
        "vegetables",
        "salsa",
        "gazpacho",
        "ratatouille",
        "peas",
        "pea",
        "chayote",
        "celeriac",
        "rhubarb",
        "pickle",
        "pickles",
        "gherkin",
        "capers"
    )

    private val FRUIT_PHRASES = listOf(
        "passion fruit",
        "dragon fruit",
        "star fruit",
        "blood orange",
        "navel orange",
        "mandarin orange",
        "green apple",
        "red apple",
        "honeycrisp apple",
        "fuji apple",
        "gala apple",
        "granny smith",
        "asian pear",
        "bartlett pear",
        "anjou pear",
        "bosc pear",
        "mixed berries",
        "fruit salad",
        "fruit cup",
        "dried fruit",
        "dried mango",
        "dried cranberries",
        "dried apricots",
        "dried figs",
        "medjool dates",
        "acai bowl",
        "berry bowl",
        "stone fruit",
        "prickly pear"
    )
    private val FRUIT_WORDS = setOf(
        "apple",
        "apples",
        "banana",
        "bananas",
        "orange",
        "oranges",
        "clementine",
        "clementines",
        "tangerine",
        "tangerines",
        "mandarin",
        "mandarins",
        "grapefruit",
        "grapefruits",
        "pomelo",
        "lemon",
        "lemons",
        "lime",
        "limes",
        "strawberry",
        "strawberries",
        "blueberry",
        "blueberries",
        "raspberry",
        "raspberries",
        "blackberry",
        "blackberries",
        "cranberry",
        "cranberries",
        "boysenberry",
        "elderberry",
        "gooseberry",
        "mulberry",
        "berry",
        "berries",
        "cherry",
        "cherries",
        "grape",
        "grapes",
        "peach",
        "peaches",
        "nectarine",
        "nectarines",
        "plum",
        "plums",
        "apricot",
        "apricots",
        "pear",
        "pears",
        "mango",
        "mangoes",
        "mangos",
        "pineapple",
        "papaya",
        "kiwi",
        "kiwis",
        "kiwifruit",
        "watermelon",
        "cantaloupe",
        "honeydew",
        "melon",
        "melons",
        "fig",
        "figs",
        "date",
        "dates",
        "pomegranate",
        "persimmon",
        "persimmons",
        "lychee",
        "lychees",
        "rambutan",
        "longan",
        "guava",
        "jackfruit",
        "durian",
        "kumquat",
        "quince",
        "starfruit",
        "plantain",
        "plantains",
        "acai",
        "raisin",
        "raisins",
        "prune",
        "prunes",
        "craisins",
        "applesauce",
        "fruit",
        "fruits",
        "coconut"
    )

    private val REFINED_GRAIN_PHRASES = listOf(
        "white bread",
        "white rice",
        "jasmine rice",
        "basmati rice",
        "arborio rice",
        "sushi rice",
        "sticky rice",
        "fried rice",
        "steamed rice",
        "white pasta",
        "garlic bread",
        "french bread",
        "sourdough bread",
        "italian bread",
        "pita bread",
        "naan bread",
        "english muffin",
        "english muffins",
        "flour tortilla",
        "flour tortillas",
        "tortilla chips",
        "pita chips",
        "bagel chips",
        "rice cakes",
        "rice cake",
        "rice noodles",
        "egg noodles",
        "ramen noodles",
        "udon noodles",
        "angel hair",
        "mac and cheese",
        "macaroni and cheese",
        "grilled cheese",
        "french toast",
        "bread and butter",
        "biscuits and gravy",
        "dinner roll",
        "kaiser roll",
        "brioche bun",
        "hamburger bun",
        "hot dog bun"
    )
    private val REFINED_GRAIN_WORDS = setOf(
        "bread",
        "toast",
        "baguette",
        "ciabatta",
        "brioche",
        "challah",
        "croissant",
        "croissants",
        "bagel",
        "bagels",
        "pita",
        "naan",
        "focaccia",
        "flatbread",
        "lavash",
        "roti",
        "paratha",
        "chapati",
        "tortilla",
        "tortillas",
        "wrap",
        "wraps",
        "pasta",
        "spaghetti",
        "penne",
        "rigatoni",
        "fettuccine",
        "linguine",
        "macaroni",
        "lasagna",
        "ravioli",
        "tortellini",
        "orzo",
        "ramen",
        "udon",
        "noodle",
        "noodles",
        "couscous",
        "polenta",
        "grits",
        "rice",
        "risotto",
        "pancake",
        "pancakes",
        "waffle",
        "waffles",
        "crepe",
        "crepes",
        "biscuit",
        "biscuits",
        "scone",
        "scones",
        "cracker",
        "crackers",
        "pretzel",
        "pretzels",
        "crouton",
        "croutons",
        "bun",
        "buns",
        "roll",
        "rolls",
        "pizza",
        "dumpling",
        "dumplings",
        "bao",
        "cornflakes",
        "cereal",
        "chips"
    )

    private val DAIRY_PHRASES = listOf(
        "cream cheese",
        "sour cream",
        "heavy cream",
        "whipped cream",
        "half and half",
        "whole milk",
        "skim milk",
        "2% milk",
        "1% milk",
        "string cheese",
        "goat cheese",
        "blue cheese",
        "american cheese",
        "cheddar cheese",
        "swiss cheese",
        "feta cheese",
        "parmesan cheese",
        "mozzarella cheese",
        "provolone cheese",
        "pepper jack",
        "monterey jack",
        "colby jack",
        "queso fresco",
        "creme fraiche",
        "clotted cream",
        "condensed milk"
    )
    private val DAIRY_WORDS = setOf(
        "milk",
        "cheese",
        "cheddar",
        "mozzarella",
        "parmesan",
        "brie",
        "camembert",
        "feta",
        "gouda",
        "gruyere",
        "provolone",
        "burrata",
        "halloumi",
        "paneer",
        "manchego",
        "pecorino",
        "asiago",
        "havarti",
        "muenster",
        "queso",
        "butter",
        "ghee",
        "cream",
        "buttermilk",
        "yogurt",
        "yoghurt",
        "kefir",
        "lassi",
        "ayran",
        "tzatziki",
        "raita"
    )

    private val SWEETS_PHRASES = listOf(
        "ice cream",
        "frozen yogurt",
        "cinnamon roll",
        "cinnamon rolls",
        "banana split",
        "chocolate bar",
        "candy bar",
        "gummy bears",
        "peanut butter cup",
        "rice krispie",
        "apple pie",
        "pumpkin pie",
        "pecan pie",
        "cherry pie",
        "key lime pie",
        "apple crisp",
        "apple turnover",
        "chocolate cake",
        "carrot cake",
        "angel food cake",
        "pound cake",
        "coffee cake",
        "banana bread",
        "zucchini bread",
        "cookies and cream",
        "peaches and cream",
        "strawberries and cream",
        "peanut butter and jelly",
        "pb and j",
        "bread pudding",
        "rice pudding",
        "banana pudding",
        "creme brulee",
        "panna cotta",
        "tres leches",
        "flan",
        "churro",
        "funnel cake",
        "cotton candy",
        "maple syrup",
        "chocolate syrup",
        "caramel sauce",
        "nutella"
    )
    private val SWEETS_WORDS = setOf(
        "cake",
        "cupcake",
        "cupcakes",
        "cookie",
        "cookies",
        "brownie",
        "brownies",
        "blondie",
        "pie",
        "tart",
        "pastry",
        "pastries",
        "donut",
        "donuts",
        "doughnut",
        "doughnuts",
        "muffin",
        "muffins",
        "danish",
        "eclair",
        "cannoli",
        "gelato",
        "sorbet",
        "sherbet",
        "popsicle",
        "popsicles",
        "pudding",
        "custard",
        "tiramisu",
        "cheesecake",
        "chocolate",
        "candy",
        "candies",
        "gummy",
        "gummies",
        "marshmallow",
        "marshmallows",
        "fudge",
        "toffee",
        "caramel",
        "macaron",
        "macarons",
        "baklava",
        "biscotti",
        "truffle",
        "truffles",
        "mousse",
        "meringue",
        "profiterole",
        "beignet",
        "beignets",
        "palmier",
        "macaroon",
        "cobbler",
        "strudel",
        "torte",
        "sundae",
        "dessert",
        "jam",
        "jelly",
        "marmalade",
        "honey",
        "syrup",
        "frosting",
        "icing"
    )

    private val NON_FOOD_OR_NEUTRAL_WORDS = setOf(
        "salt",
        "pepper",
        "black pepper",
        "cinnamon",
        "paprika",
        "cumin",
        "turmeric",
        "oregano",
        "thyme",
        "rosemary",
        "basil",
        "cilantro",
        "parsley",
        "dill",
        "mint",
        "ginger",
        "nutmeg",
        "allspice",
        "cardamom",
        "cloves",
        "cayenne",
        "chili powder",
        "curry powder",
        "garlic powder",
        "onion powder",
        "mustard",
        "vinegar",
        "soy sauce",
        "tamari",
        "hot sauce",
        "sriracha",
        "ketchup",
        "worcestershire",
        "fish sauce",
        "oyster sauce",
        "baking powder",
        "baking soda",
        "yeast",
        "vanilla extract",
        "ice",
        "broth",
        "stock"
    )

    /**
     * Classifies a normalized phrase (1..4 tokens) using exact deterministic Harvard Healthy Eating
     * Plate phrase and qualifier rules. Returns an empty list if the phrase is neutral or does not
     * form a recognized standalone food/drink phrase (allowing n-gram decomposition to isolate
     * individual foods inside longer free-text clauses like `"salmon brown rice broccoli"`).
     */
    fun classifyPhrase(normalized: String, itemType: ItemType): List<PlateCategory> {
        if (normalized.isBlank()) return emptyList()
        if (normalized in NON_FOOD_OR_NEUTRAL_WORDS) return emptyList()

        val tokens = FoodTextNormalizer.tokens(normalized)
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
        if (normalized in SWEETS_PHRASE_SET) return listOf(PlateCategory.SWEETS_OR_TREATS)
        if (normalized in PLANT_PROTEIN_OVERRIDE_SET) return listOf(PlateCategory.HEALTHY_PROTEIN)
        if (normalized in PROTEIN_DAIRY_PHRASE_SET) return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.DAIRY)
        if (normalized in
            NUT_AND_SEED_PHRASE_SET
        ) {
            return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_OILS)
        }
        if (normalized in HEALTHY_OIL_PHRASE_SET) return listOf(PlateCategory.HEALTHY_OILS)
        if (normalized in WHOLE_GRAIN_PHRASE_SET) return listOf(PlateCategory.WHOLE_GRAINS)
        if (normalized in RED_OR_PROCESSED_MEAT_PHRASE_SET) return listOf(PlateCategory.RED_OR_PROCESSED_MEAT)
        if (normalized in HEALTHY_PROTEIN_PHRASE_SET) return listOf(PlateCategory.HEALTHY_PROTEIN)
        if (normalized in VEGETABLE_PHRASE_SET) return listOf(PlateCategory.VEGETABLES)
        if (normalized in FRUIT_PHRASE_SET) return listOf(PlateCategory.FRUITS)
        if (normalized in REFINED_GRAIN_PHRASE_SET) return listOf(PlateCategory.REFINED_GRAINS)
        if (normalized in DAIRY_PHRASE_SET) return listOf(PlateCategory.DAIRY)

        // Two-word "<ingredient> <dessert>" compounds like "oatmeal cookie", "blueberry muffin", "apple cake".
        if (tokens.size == 2 && tokens.last() in SWEETS_WORDS && normalized !in NUT_AND_SEED_PHRASE_SET) {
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
        if (normalized in ALCOHOL_PHRASE_SET || (tokens.size == 1 && tokens.single() in ALCOHOL_WORDS)) {
            return listOf(PlateCategory.ALCOHOL)
        }
        if (normalized in VEGETABLE_JUICE_PHRASE_SET) {
            return listOf(PlateCategory.VEGETABLES)
        }
        if (normalized in FRUIT_JUICE_PHRASE_SET || (tokens.size == 1 && tokens.single() in FRUIT_JUICE_WORDS)) {
            return listOf(PlateCategory.FRUIT_JUICE)
        }
        if (normalized != "club soda" &&
            (normalized in SUGARY_DRINK_PHRASE_SET || (tokens.size == 1 && tokens.single() in SUGARY_DRINK_WORDS))
        ) {
            return listOf(PlateCategory.SUGARY_DRINK)
        }
        if (normalized == "soy milk" || normalized == "soymilk") {
            return listOf(PlateCategory.HEALTHY_PROTEIN, PlateCategory.HEALTHY_DRINK)
        }

        // Unsweetened/iced modifiers on healthy drinks ("unsweetened green tea", "iced black coffee").
        if (tokens.size in 2..3 && tokens.first() in setOf("unsweetened", "iced", "hot", "decaf", "cold")) {
            val rest = tokens.drop(1).joinToString(" ")
            if (rest in HEALTHY_DRINK_PHRASE_SET || (tokens.size == 2 && rest in HEALTHY_DRINK_WORDS)) {
                return listOf(PlateCategory.HEALTHY_DRINK)
            }
        }

        // Coffee + dairy drinks (latte, cappuccino, flat white) unless explicitly plant milk.
        val isPlantMilkDrink = normalized.contains("oat milk") ||
            normalized.contains("almond milk") ||
            normalized.contains("coconut milk")
        if (normalized in COFFEE_DAIRY_PHRASE_SET ||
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
            normalized in HEALTHY_DRINK_PHRASE_SET ||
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
        if (normalized in SWEET_POTATO_PHRASE_SET) {
            return listOf(PlateCategory.VEGETABLES)
        }
        if (tokens.size in 2..3 && containsAnyPhrase(normalized, SWEET_POTATO_PHRASES)) {
            return when {
                tokens.last() in POTATO_FRY_QUALIFIERS -> listOf(PlateCategory.POTATOES)
                tokens.last() in SWEETS_WORDS -> listOf(PlateCategory.SWEETS_OR_TREATS)
                else -> null
            }
        }
        if (normalized in POTATO_PHRASE_SET || (tokens.size == 1 && tokens.single() in POTATO_WORDS)) {
            if ("fry" in tokenSet && ("stir" in tokenSet || "pan" in tokenSet || "air" in tokenSet)) {
                return null
            }
            return listOf(PlateCategory.POTATOES)
        }
        return null
    }

    private val SWEET_POTATO_PHRASE_SET = SWEET_POTATO_PHRASES.toSet()
    private val POTATO_PHRASE_SET = POTATO_PHRASES.toSet()
    private val WHOLE_GRAIN_PHRASE_SET = WHOLE_GRAIN_PHRASES.toSet()
    private val PLANT_PROTEIN_OVERRIDE_SET = PLANT_PROTEIN_OVERRIDES.toSet()
    private val PROTEIN_DAIRY_PHRASE_SET = PROTEIN_DAIRY_PHRASES.toSet()
    private val NUT_AND_SEED_PHRASE_SET = NUT_AND_SEED_PHRASES.toSet()
    private val HEALTHY_OIL_PHRASE_SET = HEALTHY_OIL_PHRASES.toSet()
    private val RED_OR_PROCESSED_MEAT_PHRASE_SET = RED_OR_PROCESSED_MEAT_PHRASES.toSet()
    private val HEALTHY_PROTEIN_PHRASE_SET = HEALTHY_PROTEIN_PHRASES.toSet()
    private val ALCOHOL_PHRASE_SET = ALCOHOL_PHRASES.toSet()
    private val SUGARY_DRINK_PHRASE_SET = SUGARY_DRINK_PHRASES.toSet()
    private val VEGETABLE_JUICE_PHRASE_SET = VEGETABLE_JUICE_PHRASES.toSet()
    private val FRUIT_JUICE_PHRASE_SET = FRUIT_JUICE_PHRASES.toSet()
    private val HEALTHY_DRINK_PHRASE_SET = HEALTHY_DRINK_PHRASES.toSet()
    private val COFFEE_DAIRY_PHRASE_SET = COFFEE_DAIRY_PHRASES.toSet()
    private val VEGETABLE_PHRASE_SET = VEGETABLE_PHRASES.toSet()
    private val FRUIT_PHRASE_SET = FRUIT_PHRASES.toSet()
    private val REFINED_GRAIN_PHRASE_SET = REFINED_GRAIN_PHRASES.toSet()
    private val DAIRY_PHRASE_SET = DAIRY_PHRASES.toSet()
    private val SWEETS_PHRASE_SET = SWEETS_PHRASES.toSet()

    private fun containsAnyPhrase(normalized: String, phrases: List<String>): Boolean = phrases.any { phrase ->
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
