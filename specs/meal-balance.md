# Meal Balance Specification (Healthy Eating Plate)

## 1. Purpose, Scope, and Principles

This specification defines **Meal Balance** for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Meal Balance helps users see—at a glance and without counting calories—how closely each entry slot and each day aligns with the Harvard T.H. Chan School of Public Health [**Healthy Eating Plate**](https://nutritionsource.hsph.harvard.edu/healthy-eating-plate/):

- **½ Vegetables & Fruits** (aiming for color and variety; excluding potatoes from vegetables)
- **¼ Whole Grains** (distinguished from refined grains)
- **¼ Healthy Protein** (fish, poultry, beans/legumes, tofu, nuts/seeds, eggs; limiting red meat and avoiding processed meats)
- **Accompanying guidance:** Healthy plant oils in moderation; water, unsweetened coffee, or tea for hydration; limiting dairy (1–2 servings/day) and fruit juice (small glass/day); and skipping sugary drinks.

Every entry slot's logged and planned items are parsed locally into the Healthy Eating Plate categories they match and **color-highlighted inline** so users can immediately verify what Morsel recognized, spot missing parts of a meal, and see whether their day as a whole is roughly balanced.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, UI, calendar, autocomplete, planning, AI, signals, and goals invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-planning.md`](./meal-planning.md), [`food-autocomplete.md`](./food-autocomplete.md), [`on-device-ai.md`](./on-device-ai.md), [`signals.md`](./signals.md), [`goals.md`](./goals.md), and [`ui-style.md`](./ui-style.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Diet quality over calories or grams:** Consistent with both Morsel's philosophy ([`item-logging.md`](./item-logging.md)) and the Healthy Eating Plate's own guidance, Meal Balance evaluates **approximate relative proportions and food-group coverage**—NEVER calorie totals, macronutrient gram targets, or numeric diet grades.
2. **Visible, transparent parsing:** Inline color highlighting shows _exactly which words_ in an entry matched which Healthy Eating Plate category, and leaves unrecognized phrases unhighlighted so parsing never feels like a black box.
3. **User always stays in control:** Free-text food descriptions are inherently ambiguous (e.g., `"toast"` could be whole-wheat or white bread; `"bowl"` could be anything). Users MUST be able to inspect any slot's breakdown in one tap, correct a parsed category, or save a personal phrase override locally—and toggle balance highlights off entirely in Settings if they prefer plain text.
4. **Meal completeness + daily balance, calmly framed:** Main meals (`Breakfast`, `Lunch`, `Dinner`) ideally cover all three core plate sections (**Vegetables & Fruits**, **Whole Grains**, **Healthy Protein**), while snacks (`Morning snack`, `Afternoon snack`) and unslotted entries naturally contribute toward the **day's rough balance** without being flagged as "incomplete." Copy is neutral, descriptive, and encouraging—never red warning banners or guilt-tripping language.
5. **100% offline, deterministic first, optional on-device AI:** Deterministic phrase/catalog parsing runs instantaneously (`< 5 ms` per slot) on every device with zero network calls and zero new permissions. On NPU-capable devices with Gemma ready ([`on-device-ai.md`](./on-device-ai.md)), users MAY optionally invoke local Gemma parsing for complex or homemade dish names.
6. **Encrypted at rest, zero plaintext leakage:** Personal phrase overrides and cached AI parse outputs MUST live exclusively in SQLCipher-encrypted `databases/morsel.db`. `SharedPreferences`, `SavedStateHandle`, and notifications MUST NEVER store food descriptions or parsed meal contents.
7. **Accessible & never color-alone:** Every highlight and plate indicator MUST meet WCAG AA contrast in Light and Dark themes (Dynamic Color and Warm Sage fallback) and pair color with distinct icons, labels, or underline/stroke geometry so colorblind and TalkBack users get complete information.

### Attribution & Graphic Assets

- Morsel MUST NOT bundle or reproduce Harvard University's copyrighted Healthy Eating Plate image file.
- All plate visuals MUST be original Material 3 vector/Canvas composables drawn in Compose.
- The **About Healthy Eating Plate** explainer sheet MUST link/attribute the reference clearly:
  > _Inspired by the Healthy Eating Plate (Copyright © 2011, Harvard University). For more information, see The Nutrition Source, Department of Nutrition, Harvard T.H. Chan School of Public Health (`nutritionsource.hsph.harvard.edu/healthy-eating-plate/`)._

---

## 2. Healthy Eating Plate Domain Model

### 2.1 Plate Categories (`PlateCategory`)

Every parsed span maps to one or more canonical `@Keep` `PlateCategory` values (stored by stable enum name, never ordinal), divided into three clear roles:

#### A. Core Plate Sections (The 3 Plate Parts / 4 Tracked Groups)

| Enum Name         | Display Label     | Plate Section       | Daily Target Share | Representative Examples                                                                             |
| ----------------- | ----------------- | ------------------- | ------------------ | --------------------------------------------------------------------------------------------------- |
| `VEGETABLES`      | `Vegetables`      | Vegetables & Fruits | ~33% (of ½ total)  | Spinach, broccoli, carrots, tomatoes, salad greens, bell peppers, asparagus, zucchini, mushrooms    |
| `FRUITS`          | `Fruits`          | Vegetables & Fruits | ~17% (of ½ total)  | Blueberries, apples, bananas, oranges, strawberries, mango, pears, grapes, peach                    |
| `WHOLE_GRAINS`    | `Whole grains`    | Whole Grains        | ~25% (¼)           | Oats/oatmeal, brown rice, quinoa, barley, farro, whole-wheat bread/pasta/tortilla, granola, popcorn |
| `HEALTHY_PROTEIN` | `Healthy protein` | Healthy Protein     | ~25% (¼)           | Salmon, tuna, shrimp, chicken, turkey, beans, lentils, chickpeas, tofu, tempeh, eggs, nuts, seeds   |

- **Why `VEGETABLES` and `FRUITS` are distinct categories under one ½-plate section:**
  - Highlighting Vegetables and Fruits in distinct colors makes a meal visually readable at a glance (e.g., seeing blueberries as Fruit vs. spinach as Vegetables) and rewards daily variety across both.
  - For **per-meal section coverage**, **Vegetables & Fruits (½)** is satisfied when a meal includes `VEGETABLES`, `FRUITS`, or both.
  - For **daily balance**, the combined **Vegetables & Fruits** share targets **~50%**, with a calm variety note when a full day includes only one of the two (e.g., `"Plenty of fruit today · no vegetables logged yet"`).

#### B. Accompanying Healthy Categories (Off-Plate Supporters)

| Enum Name       | Display Label  | Role in Balance                                                                                                                     | Representative Examples                                                       |
| --------------- | -------------- | ----------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- |
| `HEALTHY_OILS`  | `Healthy oils` | Highlighted and celebrated when logged, but **NOT required** to mark a meal complete (cooking oils are often omitted when logging). | Olive oil, avocado oil, avocado, canola/sesame/sunflower oil, vinaigrette     |
| `HEALTHY_DRINK` | `Water & tea`  | Highlighted on drinks; contributes to daily hydration note, not counted as one of the 3 solid plate quarters.                       | Water, sparkling water, black coffee, green/black/herbal tea, unsweetened tea |

#### C. Moderation / Limit Categories (Recognized Transparently, Excluded from Core Plate Credit)

Recognizing these categories explicitly fulfills Harvard's Healthy Eating Plate rules **without** pretending they satisfy core plate sections and **without** using alarmist red UI:

| Enum Name               | Display Label          | Healthy Eating Plate Rule                                                                                                                     | Representative Examples                                                         |
| ----------------------- | ---------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| `POTATOES`              | `Potatoes`             | Harvard explicitly excludes white potatoes from Vegetables due to blood-sugar impact. Does not credit `VEGETABLES`.                           | French fries, mashed potatoes, baked potato, hash browns, tater tots, chips     |
| `REFINED_GRAINS`        | `Refined grains`       | Distinguished from `WHOLE_GRAINS`; does not credit the Whole Grains quarter.                                                                  | White bread, white rice, regular pasta, croissant, bagel (plain), pastries      |
| `RED_OR_PROCESSED_MEAT` | `Red / processed meat` | Harvard advises limiting red meat and avoiding processed meats; does not credit `HEALTHY_PROTEIN`.                                            | Steak, ground beef, pork chops, lamb, bacon, sausage, hot dog, salami, deli ham |
| `DAIRY`                 | `Dairy`                | Harvard recommends limiting milk & dairy to 1–2 servings/day. Unsweetened yogurt/cottage cheese MAY carry both `HEALTHY_PROTEIN` and `DAIRY`. | Milk, cheese, butter, cream, ice cream, yogurt, cottage cheese                  |
| `FRUIT_JUICE`           | `Juice`                | Harvard recommends limiting juice to a small glass/day; does not credit whole `FRUITS`.                                                       | Orange juice, apple juice, cranberry juice, grape juice                         |
| `SUGARY_DRINK`          | `Sugary drink`         | Harvard advises skipping sugary drinks.                                                                                                       | Soda, cola, sweetened iced tea, energy drink, fruit punch, sweetened latte      |
| `ALCOHOL`               | `Alcohol`              | Tracked neutrally as a non-hydration beverage; excluded from `HEALTHY_DRINK`.                                                                 | Beer, wine, cocktail, whiskey, hard seltzer                                     |
| `SWEETS_OR_TREATS`      | `Sweets`               | Recognized neutrally so desserts are visibly parsed without crediting core plate sections.                                                    | Cake, cookie, brownie, candy, donut, chocolate bar                              |

- **Sweet potato nuance:** Unlike white potatoes, sweet potatoes have a lower glycemic load and higher beta-carotene/fiber; when `"sweet potato"` or `"yam"` is explicitly named (unfried), Tier 1 classifies it as `VEGETABLES` (while `"sweet potato fries"` classifies as `POTATOES` / moderation). This rule MUST be documented in the `(i)` breakdown explainer.
- **Nuts, seeds & avocado dual membership:** Nuts and seeds (e.g., almonds, walnuts, peanut butter, chia seeds) carry `HEALTHY_PROTEIN` (primary highlight) and `HEALTHY_OILS` (secondary tag in breakdown). Avocado carries `VEGETABLES` + `HEALTHY_OILS`. Greek yogurt and cottage cheese carry `HEALTHY_PROTEIN` + `DAIRY`.

### 2.2 Parsed Output Structures (`MealBalanceModels.kt`)

```kotlin
@Keep
enum class PlateCategory {
    VEGETABLES,
    FRUITS,
    WHOLE_GRAINS,
    HEALTHY_PROTEIN,
    HEALTHY_OILS,
    HEALTHY_DRINK,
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

    val isModeration: Boolean
        get() = this == POTATOES || this == REFINED_GRAINS || this == RED_OR_PROCESSED_MEAT ||
            this == DAIRY || this == FRUIT_JUICE || this == SUGARY_DRINK ||
            this == ALCOHOL || this == SWEETS_OR_TREATS
}

enum class PlateSection {
    VEGETABLES_AND_FRUITS, // ½ target
    WHOLE_GRAINS,          // ¼ target
    HEALTHY_PROTEIN        // ¼ target
}

enum class ParseSource {
    USER_OVERRIDE,
    PERSONAL_PHRASE_RULE,
    CATALOG_MATCH,
    DETERMINISTIC_RULE,
    ON_DEVICE_AI
}

data class ParsedFoodSpan(
    val startIndex: Int,           // Inclusive UTF-16 offset in item.description
    val endIndex: Int,             // Exclusive UTF-16 offset in item.description
    val text: String,              // Exact slice item.description.substring(startIndex, endIndex)
    val normalizedPhrase: String,  // Normalized lookup key (for personal override matching)
    val categories: List<PlateCategory>, // Ordered: primary highlight category first
    val source: ParseSource
)

data class ParsedItemBalance(
    val itemId: Long?,
    val itemType: ItemType,
    val description: String,
    val spans: List<ParsedFoodSpan>,
    val unclassifiedClauses: List<String>
)
```

- **Non-overlapping span invariant:** All `ParsedFoodSpan` entries within one `ParsedItemBalance` MUST satisfy `0 <= startIndex < endIndex <= description.length`, sorted by `startIndex`, with zero overlapping ranges (`prev.endIndex <= next.startIndex`) so `AnnotatedString` rendering is always deterministic and crash-free.

---

## 3. Slot & Day Balance Calculation (`MealBalanceCalculator`)

All meal-level and day-level balance calculations MUST live in a pure-Kotlin `MealBalanceCalculator` with zero Android dependencies so every rule is deterministic, fast, and exhaustively unit-tested.

### 3.1 Slot Grouping

Within a calendar day (`LocalDate` in the user's `ZoneId`), items belong to slots matching Morsel's five canonical `EntrySlot` values (`BREAKFAST`, `MORNING_SNACK`, `LUNCH`, `AFTERNOON_SNACK`, `DINNER`), plus any unslotted `LogEntry`s (`slot == null`):

- **Per-card evaluation:** Each `LogEntry` card and each `PlannedEntry` card evaluates its own `items` into `SlotBalanceSummary` (if multiple `LogEntry`s share the same explicit `EntrySlot` on the same day—e.g., logging a salad and later logging an apple both tagged `LUNCH`—the **Slot Balance** aggregates all items in that `(date, slot)` bucket while still highlighting each entry's items inline!).
- **Main meals vs. snacks:**
  - **Main entry slots:** `BREAKFAST`, `LUNCH`, `DINNER` (and unslotted food-containing entries when evaluated individually). Ideal target: **all 3 core plate sections** covered (`VEGETABLES_AND_FRUITS`, `WHOLE_GRAINS`, `HEALTHY_PROTEIN`).
  - **Snack slots:** `MORNING_SNACK`, `AFTERNOON_SNACK`. Show parsed highlights and covered plate sections neutrally without an "incomplete meal" gap prompt; all parsed components still count toward the **Day Balance**.

### 3.2 Per-Slot Completeness (`SlotBalanceSummary`)

```kotlin
enum class SlotBalanceStatus {
    BALANCED,        // All 3 core plate sections present (Veg/Fruit + Whole Grains + Healthy Protein)
    PARTIAL,         // 1 or 2 core plate sections present
    NEEDS_CORE_FOOD, // Only moderation/accompanying/unclassified items present (no core plate section)
    SNACK_OR_DRINK,  // Snack slot or drinks-only entry (contributes to daily balance; no meal completeness target)
    UNCLASSIFIED     // Zero spans parsed yet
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
```

- **Main meal status rules (`BREAKFAST`, `LUNCH`, `DINNER`, or unslotted food entry):**
  - `coveredSections.size == 3` → `BALANCED` (e.g., `"Balanced plate · 3/3"`).
  - `coveredSections.size in 1..2` → `PARTIAL` (e.g., `"2/3 · Add whole grains"` — calm, actionable hint naming the missing section(s)).
  - `coveredSections.isEmpty()` and any moderation/accompanying span matched → `NEEDS_CORE_FOOD` (e.g., `"0/3 core plate sections"`).
  - Zero spans matched at all → `UNCLASSIFIED` (subtle `"Unparsed · tap to tag"` affordance so users know they can classify it).
- **Snack / drinks-only entries:**
  - Always `SNACK_OR_DRINK`, displaying compact category pills for whatever was matched (e.g., `Fruit · Healthy protein` for `"Apple and almonds"`, or `Water & tea` for `"Black coffee"`).

### 3.3 Daily Balance Math (`DayBalanceSummary`)

The Healthy Eating Plate targets approximate daily proportions of **50% Vegetables & Fruits**, **25% Whole Grains**, and **25% Healthy Protein**.

To measure "roughly balanced" **without calories or weights**—and without letting one long comma-separated salad overwhelm the rest of the day—`MealBalanceCalculator` uses **slot-capped unit weighting**:

1. **Per-slot component capping:**
   - Group all logged entries on that civil day by slot key (`entry.slot`, or unique entry ID for `slot == null`).
   - Within each slot bucket, count distinct normalized phrases matching each core category (`VEGETABLES`, `FRUITS`, `WHOLE_GRAINS`, `HEALTHY_PROTEIN`), capped at **`2` units per core category per slot** (and combined `VEGETABLES + FRUITS` capped at **`3` units per slot**).
   - _Why:_ Logging `"spinach, kale, cucumber, tomato, bell pepper, carrots, celery"` in one salad gives strong credit for Vegetables (2 units) without making a balanced day's oatmeal + brown rice + salmon look like "5% protein."
   - Multi-category phrases (e.g., `"Greek yogurt"` = `HEALTHY_PROTEIN` + `DAIRY`) contribute `1` unit to their core category (`HEALTHY_PROTEIN`) and increment the separate moderation counter (`dairyCount += 1`).
2. **Daily core plate proportions:**
   - Let `totalCoreUnits = vegUnits + fruitUnits + wholeGrainUnits + proteinUnits`.
   - When `totalCoreUnits == 0`, proportions are empty (`DayBalanceTier.NO_CORE_DATA`).
   - Otherwise:
     - `vegShare = vegUnits / totalCoreUnits`
     - `fruitShare = fruitUnits / totalCoreUnits`
     - `vegAndFruitShare = (vegUnits + fruitUnits) / totalCoreUnits` (target: `0.50`)
     - `wholeGrainShare = wholeGrainUnits / totalCoreUnits` (target: `0.25`)
     - `proteinShare = proteinUnits / totalCoreUnits` (target: `0.25`)
3. **Roughly-balanced band (`DayBalanceTier`):**
   - Because meals are naturally approximate, Morsel uses generous, humane tolerance bands around `50% / 25% / 25%` rather than brittle precision:
     - **`BALANCED` ("Roughly balanced"):** All 3 core sections are present (`vegAndFruitUnits > 0`, `wholeGrainUnits > 0`, `proteinUnits > 0`), AND each section's share falls within a calm band of its Healthy Eating Plate target:
       - `vegAndFruitShare in 0.35f..0.65f` (target `50% ± 15%`)
       - `wholeGrainShare in 0.15f..0.38f` (target `25%`)
       - `proteinShare in 0.15f..0.38f` (target `25%`)
     - **`NEARLY_BALANCED` ("Almost balanced"):** All 3 core sections are present, with one section slightly light or heavy outside the `BALANCED` band (e.g., `"Light on vegetables & fruit"` or `"Heavy on whole grains"`).
     - **`MISSING_SECTIONS` ("Missing <section>"):** Only 1 or 2 core sections logged so far today (e.g., `"Add whole grains & vegetables"` — phrased gently, especially while the day is still in progress!).
     - **`NO_CORE_DATA`:** Day has entries, none matching core plate categories yet.
4. **Daily meal completeness rollup:**
   - Also reports `balancedMainMeals` / `loggedMainMeals` across main entry slots (`BREAKFAST`, `LUNCH`, `DINNER`) logged that day (e.g., `"2 of 3 meals balanced"`).
5. **Accompanying & moderation counters (informational only):**
   - `hasHealthyOils: Boolean`, `healthyDrinkCount: Int`
   - `dairyCount: Int` (subtle note only when `> 2` in a day, matching Harvard's 1–2/day guidance)
   - `fruitJuiceCount: Int` (subtle note when `> 1` in a day)
   - `sugaryDrinkCount: Int`, `refinedGrainCount: Int`, `potatoCount: Int`, `redOrProcessedMeatCount: Int`
   - These appear strictly as calm, factual notes inside the expandable **Day Balance Sheet**—never as red badges or deductions on the main timeline.

---

## 4. Two-Tier Parsing Engine

### 4.1 Tier 1: Deterministic Local Parser (`MealBalanceParser`)

Runs purely on-device in Kotlin (`Dispatchers.Default`, zero Android dependencies, target `< 5 ms` per day of entries):

1. **Resolution priority (highest wins):**
   1. **Explicit per-item override** (saved by the user in `item_plate_overrides` for a specific `item.id` or `planned_entry_item.id`).
   2. **Personal phrase dictionary** (saved by the user in `phrase_plate_overrides` when they chose `"Remember for '<phrase>'"`).
   3. **Longest-match catalog & rule lookup** against the bundled food catalog's `plate_categories` column + curated qualifier/stem rules.
2. **Span-preserving clause & phrase segmentation:**
   - Scans `item.description` while tracking exact UTF-16 `(startIndex, endIndex)` offsets.
   - Splits on clause separators (`,`, `;`, `\n`, `+`, `&`, and word-bounded `" and "`, `" with "`, `" over "`, `" on "`, `" topped with "`, `" served with "`, `" plus "`) while protecting multi-word compounds (`"mac and cheese"`, `"peanut butter and jelly"`, `"beans and rice"`, `"fish and chips"`, `"chips and salsa"`).
   - Strips leading quantity/size prefixes (`"2 cups of "`, `"1/2 "`, `"a bowl of "`, `"a handful of "`, `"side of "`) from the **lookup key** while highlighting the food noun phrase cleanly (e.g., in `"2 medium bananas"`, highlighting `"bananas"` or `"medium bananas"` without coloring `"2 "` or `"with "`).
   - Within a longer clause that didn't match as a whole phrase (e.g., `"grilled wild salmon over steamed jasmine brown rice"`), runs a **longest-n-gram sliding match** (`4-gram → 3-gram → 2-gram → 1-gram`) so individual components (`"salmon"`, `"brown rice"`) are each highlighted at their exact character positions!
3. **Critical Healthy Eating Plate qualifier rules (applied before generic base-noun fallback):**
   - **Whole vs. refined grain qualifiers:**
     - Explicit whole-grain markers (`"whole wheat"`, `"whole-wheat"`, `"whole grain"`, `"whole-grain"`, `"100% whole"`, `"sprouted"`, `"multigrain whole"`, `"brown rice"`, `"wild rice"`, `"black rice"`, `"quinoa"`, `"oats"`, `"oatmeal"`, `"steel-cut"`, `"barley"`, `"farro"`, `"bulgur"`, `"buckwheat"`, `"millet"`, `"spelt"`, `"rye"` [whole], `"granola"`, `"popcorn"`) → `WHOLE_GRAINS`.
     - Explicit refined-grain markers or unqualified refined staples (`"white bread"`, `"white rice"`, `"jasmine rice"`, `"basmati rice"`, `"white pasta"`, `"spaghetti"`, `"fettuccine"`, `"croissant"`, `"brioche"`, `"baguette"`, `"flour tortilla"`, `"cracker"`, `"pretzel"`, `"pastry"`, `"donut"`) → `REFINED_GRAINS`.
     - Ambiguous staples (e.g., unqualified `"bread"`, `"toast"`, `"pasta"`, `"tortilla"`, `"rice"`, `"bagel"`) default to `REFINED_GRAINS` with a one-tap `"Mark as whole grain"` quick action in the breakdown sheet (and `"Remember for 'toast'"`), keeping accuracy honest without over-crediting whole grains.
   - **Potato exclusion rule:**
     - `"potato"`, `"potatoes"`, `"french fries"`, `"fries"`, `"tater tots"`, `"hash browns"`, `"mashed potatoes"`, `"potato salad"`, `"potato chips"`, `"gnocchi"` → `POTATOES` (NEVER `VEGETABLES`).
     - `"sweet potato"` / `"sweet potatoes"` / `"yam"` (when NOT followed by `"fries"` or `"chips"`) → `VEGETABLES`.
   - **Plant-based / vegetarian protein modifiers:**
     - `"veggie burger"`, `"black bean burger"`, `"impossible burger"`, `"beyond sausage"`, `"tofu bacon"`, `"tempeh bacon"`, `"turkey bacon"` (processed → still `RED_OR_PROCESSED_MEAT` for cured bacon; plant-based tofu/tempeh/bean burgers → `HEALTHY_PROTEIN`).
   - **Drink qualifiers:**
     - `"water"`, `"sparkling water"`, `"seltzer"`, `"black coffee"`, `"espresso"`, `"americano"`, `"cold brew"`, `"green tea"`, `"herbal tea"`, `"matcha"` (unsweetened) → `HEALTHY_DRINK`.
     - `"sweet tea"`, `"soda"`, `"coke"`, `"pepsi"`, `"sprite"`, `"lemonade"`, `"energy drink"`, `"mocha"`, `"frappuccino"`, `"boba"`, `"milkshake"` → `SUGARY_DRINK`.
     - `"orange juice"`, `"apple juice"`, `"juice"` → `FRUIT_JUICE`.
     - `"milk"`, `"whole milk"`, `"skim milk"`, `"latte"` (unsweetened) → `DAIRY` (+ `HEALTHY_DRINK` for coffee/tea base if applicable).
4. **Bundled Food Catalog enrichment (`food_catalog_v1.tsv` → `plate_categories` column):**
   - Extends the existing bundled catalog ([`food-autocomplete.md`](./food-autocomplete.md)) with an optional `plate_categories` TSV column (pipe-separated `PlateCategory` names, e.g., `VEGETABLES`, `FRUITS|WHOLE_GRAINS`, `HEALTHY_PROTEIN|HEALTHY_OILS`).
   - Preserves the zero-calories/zero-macros invariant of [`food-autocomplete.md`](./food-autocomplete.md) and stays within the APK asset size budget (`<= 350 KB` uncompressed, `<= 140 KB` compressed).
   - Validated by unit tests verifying every token deserializes to `PlateCategory` and key Harvard rules hold (e.g., `baked_potato` / `french_fries` NEVER include `VEGETABLES`; `bacon` / `steak` NEVER include `HEALTHY_PROTEIN`; `white_rice` NEVER includes `WHOLE_GRAINS`).

### 4.2 Tier 2: Optional On-Device Gemma Assist (`GemmaMealBalanceParser`)

Consistent with [`on-device-ai.md`](./on-device-ai.md), `GemmaMealPlanParser`, and `GemmaShoppingListOrganizer`:

- **When offered:** Only on NPU-capable devices where `GemmaModelDownloader` reports `Ready`.
- **User-initiated first:** Shown as a subtle `"Analyze with Gemma"` button inside the **Meal Balance Breakdown Sheet** whenever an entry contains unclassified text or composite dish names (e.g., `"Chicken tikka masala with naan"`, `"Bibimbap"`, `"Grandma's minestrone"`).
- **Prompt & runtime contract:**
  - Uses the existing single-owner `GemmaEngineSession` (`ThinkingConfig(enableThinking = false)`, `temperature = 0.1`, `maxOutputToken = 200`, ephemeral text-only `Conversation` closed in `finally`).
  - Sends ONLY the single item description + item type (never historical meals, locations, or dates) and requests a strict JSON array of `{ "phrase": "...", "categories": ["VEGETABLES", ...] }` validated against `PlateCategory` enum names and matched back to exact character spans in `item.description`.
  - Saves validated results into encrypted `item_plate_overrides` with `source = ON_DEVICE_AI` (never overwriting `USER_OVERRIDE`), so Gemma runs once per unchanged description.
  - Zero plaintext written to logs, cache files, or disk outside `morsel.db`.

---

## 5. Color System & Inline Highlighting UX

### 5.1 Semantic Plate Color Tokens (`MorselPlateColors`)

Per [`ui-style.md`](./ui-style.md) §2.2, screens MUST NEVER hard-code hex colors directly. Instead, `ui/theme/` defines a `CompositionLocal` (`LocalMorselPlateColors`, exposed as `MorselTheme.plateColors`) with complete **Light** and **Dark** theme palettes harmonized with Morsel's Warm Sage & Stone identity and verified for **>= 4.5:1 WCAG AA contrast** on text (`onContainer` over `container`) and **>= 3.0:1** on graphical accents (`accent` over `surfaceContainerLow`):

| `PlateCategory` Group                                                                                                                     | Semantic Hue           | Light `container` / `onContainer` / `accent` | Dark `container` / `onContainer` / `accent` | Distinct Non-Color Cue     |
| ----------------------------------------------------------------------------------------------------------------------------------------- | ---------------------- | -------------------------------------------- | ------------------------------------------- | -------------------------- |
| `VEGETABLES`                                                                                                                              | Botanical leaf green   | `#D6F0DC` / `#0F3D1E` / `#2E7D45`            | `#194326` / `#C2ECCB` / `#7ED496`           | Leaf icon · solid pill     |
| `FRUITS`                                                                                                                                  | Berry plum / rose      | `#F9DCEA` / `#4F1430` / `#A83268`            | `#521C38` / `#FFD6E8` / `#F28BB9`           | Berry/fruit icon · solid   |
| `WHOLE_GRAINS`                                                                                                                            | Warm golden ochre      | `#F9E8C4` / `#473100` / `#9E6E00`            | `#4A370A` / `#FFE7B3` / `#E9BD54`           | Grain/wheat icon · solid   |
| `HEALTHY_PROTEIN`                                                                                                                         | Warm terracotta        | `#FBDCD2` / `#4F1D0E` / `#B54A2A`            | `#562315` / `#FFDBD0` / `#F39B80`           | Protein/bean icon · solid  |
| `HEALTHY_OILS`                                                                                                                            | Olive gold             | `#ECF0C8` / `#343B00` / `#6F7A14`            | `#363D0B` / `#E4EAAC` / `#C2CE5E`           | Drop icon · soft outline   |
| `HEALTHY_DRINK`                                                                                                                           | Mineral water teal     | `#D2EEF7` / `#083544` / `#1D6F8A`            | `#123C4A` / `#C6ECFA` / `#78C7E2`           | Cup/water icon · solid     |
| Moderation (`POTATOES`, `REFINED_GRAINS`, `RED_OR_PROCESSED_MEAT`, `DAIRY`, `FRUIT_JUICE`, `SUGARY_DRINK`, `ALCOHOL`, `SWEETS_OR_TREATS`) | Calm muted stone-slate | `#E8E6E1` / `#3D423E` / `#6F7570`            | `#2E322F` / `#D3D7D2` / `#9AA19B`           | Dashed underline · neutral |

- **Why moderation items use calm stone-slate (not red):** Consistent with [`ui-style.md`](./ui-style.md) §1.3 ("Zero judgment, zero diet-app visuals"), eating white rice, potatoes, or cake is shown transparently with a **neutral stone tint + subtle dashed underline** (clearly confirming "Morsel parsed this, and it's outside the 3 core plate sections") without triggering punitive red error styling.
- **Colorblind differentiation:** Vegetables (green), Fruits (berry magenta-rose), Whole Grains (golden ochre), and Healthy Protein (terracotta) span distinct lightness and hue axes and are ALWAYS paired with category labels/icons in legends, chips, and breakdown sheets.

### 5.2 Inline Highlighting Rendering (`HighlightedFoodText`)

Inside `DayEntryCards` (logged `LogEntry` cards and `PlannedEntry` cards) and live previews in `EditorScreen` / `PlanMealScreen`:

- Renders `item.description` via a Compose `AnnotatedString` where each `ParsedFoodSpan` applies:
  - Soft rounded/tinted `SpanStyle(background = plateColor.container, color = plateColor.onContainer)` (or custom `drawBehind` rounded-pill highlight background with `4.dp` corner radius and `2.dp` horizontal padding around each matched span so multi-word spans like `frozen blueberries` look like crisp, tactile notebook highlighter strokes!).
  - For moderation categories (`isModeration == true`), uses the neutral stone container plus a subtle bottom dashed stroke (`TextDecoration` or `drawBehind` dashed line) so users immediately distinguish core plate matches from moderation items even in monochrome or colorblind viewing.
  - Unmatched connectors (`", "`, `" and "`, `" with "`) and unrecognized words remain plain `onSurface` text with no highlight—instantly communicating what was and wasn't parsed.
- **Multi-category single span:** When one phrase matches multiple categories (e.g., `"Greek yogurt"` → `HEALTHY_PROTEIN` + `DAIRY`), inline text uses the primary category highlight (`HEALTHY_PROTEIN`), while the slot's compact category legend / breakdown sheet displays all matched categories.

---

## 6. User Interface & Screens

### 6.1 Home Calendar — Day View (`LogScreen` / `DayCalendarView`)

#### A. Daily Plate Balance Strip (Top of Each Day Block with Logged Entries)

```text
┌──────────────────────────────────────────────────────────┐
│  Today · Mon, Nov 23                                     │
│  ┌────────────────────────────────────────────────────┐  │
│  │ (◔) Roughly balanced · 2/3 meals complete       >  │  │
│  │     [██████ Veg 34%][███ Fruit 16%][████ Gr 25%][████ Pr 25%] │
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │
│  │ Breakfast · 8:15 AM                         (●●●)  │  │
│  │ [food] [Granola], [frozen blueberries], and        │  │
│  │        [greek yogurt]                              │  │
│  │ [drink] [Black coffee]                             │  │
│  │        · Whole grains · Fruits · Healthy protein   │  │
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │
│  │ Lunch · 12:30 PM                            (●●○)  │  │
│  │ [food] [Grilled chicken] with [roasted broccoli]   │  │
│  │        and [white rice]                            │  │
│  │        · Missing: Whole grains                     │  │
│  └────────────────────────────────────────────────────┘  │
└──────────────────────────────────────────────────────────┘
```

- **Daily Balance Card (`DayBalanceStrip`):**
  - Rendered compactly at the top of a day's column in `DAY` view whenever the day has at least 1 logged entry and Meal Balance highlights are enabled.
  - Displays:
    1. A crisp **Mini Healthy Eating Plate** Canvas icon (`28.dp` circular plate divided into the Harvard geometry: left half = Vegetables + Fruits, top-right quarter = Whole Grains, bottom-right quarter = Healthy Protein — filled proportionally/tonally by what's logged so far).
    2. Concise status line (e.g., `"Roughly balanced · 2/3 meals"`, `"Almost balanced · Light on whole grains"`, or `"So far today · Add vegetables & protein"`).
    3. A thin `6.dp` segmented proportional bar (`Vegetables` | `Fruits` | `Whole grains` | `Healthy protein`) with subtle tick marks at `50%` and `75%` showing the Healthy Eating Plate `½ / ¼ / ¼` reference lines!
  - Tapping the Daily Balance strip (`>= 48.dp` touch target) opens the **Day Balance Breakdown Sheet** (§6.2).
- **Per-Slot / Per-Entry Card (`DayEntryCards`):**
  - **Inline highlighted descriptions:** Every `LogItem.description` and `PlannedEntryItem.description` renders with `HighlightedFoodText`.
  - **Compact Slot Plate Indicator:** Top-right of each entry slot header (next to the timestamp) displays a `20.dp` **3-part Mini Plate badge** (½ Veg/Fruit, ¼ Whole Grains, ¼ Healthy Protein — filled in category accent when covered, outlined in `outlineVariant` when missing) so users can scan a day's slots in half a second.
  - **Subtle helper line (main entry slots & planned meals only):**
    - When balanced (`3/3`): quiet compact legend or omitted if clean enough (e.g., no visual clutter — the filled mini plate + highlights already tell the story!).
    - When `1/3` or `2/3`: single `bodySmall` `onSurfaceVariant` line, e.g. `"Add whole grains"` or `"Add vegetables or fruit"`, tapping which opens the **Slot Balance Sheet** (§6.2).
    - When `UNCLASSIFIED`: subtle `"Tap to tag plate groups"` hint.
  - **Planned entries (`PlannedDayEntryCard`):** Also display inline highlights + Mini Plate badge so users can spot an unbalanced planned meal and edit it before mealtime!

#### B. Week & Month Views (`WeekCalendarView`, `MonthCalendarView`)

- Keep `WEEK` and `MONTH` views clean and fast:
  - `WEEK` view MAY show a tiny `12.dp` 3-part Mini Plate indicator in the day header row for days with logged food.
  - `MONTH` view adds NO extra text or colored highlights inside compact day cells (preserving readability on `320.dp` phones).

### 6.2 Balance Breakdown Modal Bottom Sheets

#### A. Slot Balance Sheet (Triggered by tapping a slot's mini-plate / balance hint / chip)

```text
+--------------------------------------------------+
|                    ───────                       |
|  Lunch · 12:30 PM                          (i)   |
|  (●●○) 2 of 3 plate sections · Missing Whole grains
|--------------------------------------------------|
|  Parsed items                                    |
|                                                  |
|  [Grilled chicken]                               |
|    [Healthy protein ×]             [Change]      |
|                                                  |
|  [roasted broccoli]                              |
|    [Vegetables ×]                  [Change]      |
|                                                  |
|  [white rice]                                    |
|    [Refined grains]  (swap to Whole grains?)     |
|                                                  |
|  Unclassified: "homemade sesame sauce"   [Tag +] |
|--------------------------------------------------|
|  [spark] Analyze with Gemma   <- Only if ready   |
+--------------------------------------------------+
```

- Lists every parsed span and any unclassified clauses for that slot/entry.
- Tapping **Change** or **Tag +** opens an inline `FlowRow` of `FilterChip`s for all `PlateCategory` options (Core Plate sections first, then Accompanying, then Moderation, plus `"Ignore / Not food"`).
- Includes a checkbox/toggle **`"Always use this for '<phrase>'"`** (default unchecked for one-off tweaks, one tap to save into encrypted `phrase_plate_overrides` for recurring personal foods like `"my bread"` → `WHOLE_GRAINS`).
- Includes an `(i)` button opening a concise **About the Healthy Eating Plate** explainer with Harvard attribution and explanation of key rules (including potatoes, whole vs. refined grains, and dairy/oil moderation).

#### B. Day Balance Sheet (Triggered by tapping the Day Balance Strip)

- Shows a larger (`120.dp`) original **Healthy Eating Plate** diagram comparing **Today's plate** alongside the **½ Veg & Fruit · ¼ Whole Grains · ¼ Healthy Protein** target proportions.
- Lists:
  - Per-section share and constituent items logged today (e.g., `Vegetables & Fruits — 50% (Vegetables: broccoli, spinach · Fruits: blueberries)`).
  - Meal-by-meal slot checklist (`Breakfast ✓ 3/3`, `Lunch · 2/3 — missing Whole grains`, `Dinner · not logged yet`, `Afternoon snack · Fruit, Healthy protein`).
  - Calm accompanying/moderation summary when relevant (e.g., `"Healthy oils: olive oil"`, `"Hydration: 2 water/tea"`, `"Refined grains: white rice"`, `"Dairy: 2 of 1–2/day"`).
- **Zero judgment:** Never displays red scores, calorie estimates, or punitive copy.

### 6.3 Live Parsing in `EditorScreen` & `PlanMealScreen`

- **Never fight the keyboard or cursor:** Instead of mutating the `OutlinedTextField` cursor/composition mid-typing, both `EditorScreen` and `PlanMealScreen` display a compact, debounced (`100 ms`) **Parsed Plate Preview** row directly beneath each item description field (or beneath the items section) whenever `description.isNotBlank()` and Meal Balance is enabled:
  - Shows the parsed phrases as compact color-highlighted tokens (e.g., `[Granola · Whole grains] [blueberries · Fruits] [greek yogurt · Healthy protein]`), plus a live mini-plate summary (`"3/3 plate sections"` or `"Add vegetables or fruit"`).
  - Tapping any token opens the category override picker right away (pre-saving overrides alongside the entry or planned entry).
  - Updating text re-parses off the main thread (`Dispatchers.Default`, cancelled via `flatMapLatest`) so typing stays `60/120 fps`.

### 6.4 Settings Toggle (`SettingsScreen`)

- Adds a clean toggle row in [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) (or a compact **Meal balance** preference sub-screen if personal phrase overrides management is included):
  - **Show meal balance highlights** (`Switch`, default `ON`) — controls inline highlighting and plate indicators on `LogScreen`, `EditorScreen`, and `PlanMealScreen`.
  - **Personal phrase overrides** (`N saved`, shown only when `>= 1` saved) — lets the user review or delete any custom phrase rules they saved (with Undo snackbar).
- Preference stored in `SharedPreferencesMealBalancePreferencesStore` (`morsel_meal_balance_prefs.xml`) containing **only** the boolean display toggle (NEVER personal phrases!).

---

## 7. Integrations with Signals & Goals

### 7.1 Signals Integration ([`signals.md`](./signals.md))

Adds a deterministic **Meal balance** card to `SignalsScreen` (for `7d` / `30d` / `90d`, requiring `>= 3` days with logged food in the window):

- **Balanced meals share:** e.g., `"62% of main meals covered all 3 plate sections (18 of 29)"`.
- **Balanced days:** e.g., `"11 of 18 days roughly balanced"`.
- **Average daily plate mix:** Horizontal 4-segment bar (`Vegetables`, `Fruits`, `Whole grains`, `Healthy protein`) with `50%` / `75%` Healthy Eating Plate target markers.
- **Calm pattern highlight:** Names the most frequently missing plate section or strongest slot (e.g., `"Whole grains were most often missing at lunch"` or `"Breakfast was your most balanced slot (82%)"`).
- Includes the standard `(i)` transparency sheet explaining the slot-capped unit weighting and Healthy Eating Plate reference.

### 7.2 SMART Goals Integration ([`goals.md`](./goals.md))

Extends `GoalCategory` with an additive `PLATE_BALANCE` rule option (and starter templates in `GoalsScreen`):

- **`BALANCED_MEALS`:** e.g., `"Eat at least 2 balanced meals per day"` or `"Eat at least 10 balanced meals per week"` (`ENTRIES` / `DAYS`).
- **`BALANCED_DAYS`:** e.g., `"Have a roughly balanced day at least 5 days per week"` (`DAYS`).
- **`INCLUDE_CATEGORY`:** e.g., `"Include vegetables at dinner at least 5 days per week"` or `"Include whole grains at least 1×/day"` (optional `slot` filter).
- **`LIMIT_CATEGORY`:** e.g., `"At most 1 sugary drink per week"` or `"Red/processed meat at most twice per week"` (`ITEMS` / `ENTRIES` / `DAYS`).

All evaluated purely deterministically by `GoalsEvaluator` using `MealBalanceParser` + `MealBalanceCalculator` with zero hidden state.

---

## 8. Encrypted Database Schema & Privacy

All personal overrides and cached AI parses MUST live strictly inside SQLCipher-encrypted `databases/morsel.db` (`PRAGMA secure_delete = ON`, `PRAGMA temp_store = MEMORY`, `TRUNCATE` journal mode).

### 8.1 Additive Room Migration (`MIGRATION_7_8`)

Added via an additive, lossless Room migration from version `7` → `8` (preserving all existing tables and rows):

#### `item_plate_overrides`

| Column             | SQLite Type | Constraints / Notes                                                                              |
| ------------------ | ----------- | ------------------------------------------------------------------------------------------------ |
| `id`               | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                             |
| `item_id`          | `INTEGER`   | Nullable, `FOREIGN KEY(item_id) REFERENCES items(id) ON DELETE CASCADE`                          |
| `planned_item_id`  | `INTEGER`   | Nullable, `FOREIGN KEY(planned_item_id) REFERENCES planned_entry_items(id) ON DELETE CASCADE`    |
| `description_hash` | `TEXT`      | `NOT NULL` (SHA-256 hex of `item.description` so edits automatically invalidate stale AI parses) |
| `spans_json`       | `TEXT`      | `NOT NULL` (compact JSON list of `{start, end, categories, source}` — encrypted by SQLCipher)    |
| `source`           | `TEXT`      | `NOT NULL` (`'USER_OVERRIDE'` or `'ON_DEVICE_AI'`)                                               |
| `updated_at`       | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                                    |

#### `phrase_plate_overrides`

| Column              | SQLite Type | Constraints / Notes                                                             |
| ------------------- | ----------- | ------------------------------------------------------------------------------- |
| `normalized_phrase` | `TEXT`      | `PRIMARY KEY NOT NULL` (e.g., `"toast"`, `"mom's chili"`)                       |
| `display_phrase`    | `TEXT`      | `NOT NULL` (user's display casing for Settings management list)                 |
| `categories_csv`    | `TEXT`      | `NOT NULL` (comma-separated `PlateCategory` names, or `""` for explicit Ignore) |
| `updated_at`        | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                   |

**Indices:**

- `idx_item_plate_overrides_item_id(item_id)` (`UNIQUE` where non-null, or enforced in repository transaction)
- `idx_item_plate_overrides_planned_item_id(planned_item_id)`
- `idx_phrase_plate_overrides_updated_at(updated_at)`

### 8.2 Privacy & Storage Reset Invariants

- **Zero plaintext outside `morsel.db`:** `morsel_meal_balance_prefs.xml` stores ONLY `highlights_enabled: Boolean`. Personal phrases, overrides, and parsed spans NEVER enter `SharedPreferences`, `SavedStateHandle`, notification copy, or logs.
- **Cascading delete:** Deleting a `LogEntry`, `LogItem`, or `PlannedEntry` automatically cascades deletion of its `item_plate_overrides` row via SQLite foreign keys.
- **Storage reset cleanup:** `EncryptedStorage.reset()` (`AppContainer.storage.wipe`) wipes `morsel.db` (removing `item_plate_overrides` and `phrase_plate_overrides`) AND clears `mealBalancePreferencesStore`.
- **Zero new permissions & zero network calls:** `verifyReleaseManifestPrivacy` remains unchanged.

---

## 9. Accessibility Requirements

- **WCAG AA contrast:** Every `MorselPlateColors` `(container, onContainer)` pair MUST verify `>= 4.5:1` contrast and every `accent` graphical indicator MUST verify `>= 3.0:1` contrast against `surfaceContainerLow` in both Light and Dark themes (enforced by automated unit/instrumented tests).
- **Never color-alone:**
  - Core plate indicators pair hue with distinct icons/labels and filled vs. outlined plate geometry.
  - Moderation highlights pair neutral stone fill with a dashed underline.
- **Clean TalkBack semantics:**
  - `HighlightedFoodText` exposes clean natural reading text without breaking words into awkward per-span focus stops; the enclosing entry card merges a concise balance summary into its content description (e.g., `"Breakfast, 8:15 AM. Granola, frozen blueberries, and greek yogurt. Balanced plate: whole grains, fruits, healthy protein."`).
  - `DayBalanceStrip` merges into a single `>= 48.dp` accessible button announcing the day's status and approximate percentages (`"Today's meal balance: roughly balanced. Vegetables and fruit 50%, whole grains 25%, healthy protein 25%. 2 of 3 meals complete. Double-tap for details."`).
  - Every interactive chip, override button, info button `(i)`, and sheet close/action button MUST meet `48.dp × 48.dp` minimum touch targets.
- **Font scaling & compact layouts:** Highlighted text, category chip rows (`FlowRow`), and balance strips MUST wrap cleanly at `200%` system font scale and on `320×640` compact screens (`ci36`) with zero clipped text.
- **Automated enforcement:** All new Compose UI tests MUST call `composeRule.enableAccessibilityChecks()` (Google Accessibility Test Framework).

---

## 10. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `MealBalanceParserTest`:
     - Exact UTF-16 span offsets and non-overlapping invariants on simple items, multi-clause descriptions (`"Granola, frozen blueberries, and greek yogurt"`), leading quantities (`"2 medium bananas"`), and unicode/diacritics (`"Açaí bowl"`, `"Jalapeño"`).
     - Harvard Healthy Eating Plate edge cases:
       - White potatoes (`"baked potato"`, `"french fries"`, `"mashed potatoes"`) → `POTATOES`, never `VEGETABLES`.
       - Sweet potato (`"roasted sweet potato"`) → `VEGETABLES`; `"sweet potato fries"` → `POTATOES`.
       - Whole grains (`"brown rice"`, `"whole wheat toast"`, `"quinoa"`, `"oatmeal"`) → `WHOLE_GRAINS` vs. refined grains (`"white rice"`, `"white bread"`, `"croissant"`) → `REFINED_GRAINS`.
       - Healthy proteins (`"grilled salmon"`, `"black beans"`, `"tofu"`, `"almonds"`) → `HEALTHY_PROTEIN` vs. red/processed meat (`"bacon"`, `"sausage"`, `"steak"`) → `RED_OR_PROCESSED_MEAT`.
       - Drinks (`"water"`, `"black coffee"`, `"unsweetened green tea"` → `HEALTHY_DRINK`; `"orange juice"` → `FRUIT_JUICE`; `"cola"` / `"sweet tea"` → `SUGARY_DRINK`).
       - Unrecognized phrases remain unhighlighted and appear in `unclassifiedClauses`.
     - Override precedence: `USER_OVERRIDE` > `PERSONAL_PHRASE_RULE` > `CATALOG_MATCH` > `DETERMINISTIC_RULE` > `ON_DEVICE_AI`.
   - `MealBalanceCalculatorTest`:
     - Main meal `BALANCED` (`3/3`), `PARTIAL` (`1/3`, `2/3` with accurate missing-section names), `NEEDS_CORE_FOOD`, and `UNCLASSIFIED`.
     - Snacks (`MORNING_SNACK`, `AFTERNOON_SNACK`) stay `SNACK_OR_DRINK` while contributing their parsed items to the day's total balance.
     - Slot-capped unit weighting prevents a 7-vegetable salad from distorting a balanced day's proportions.
     - Daily tier classification (`BALANCED`, `NEARLY_BALANCED`, `MISSING_SECTIONS`, `NO_CORE_DATA`) and multi-entry aggregation within the same `(date, slot)`.
   - `FoodCatalogPlateIntegrityTest`:
     - Verifies every `plate_categories` token in the bundled catalog is a valid `PlateCategory`, verifies catalog asset size stays within budget, and asserts key Harvard classification invariants across catalog entries.
   - `MorselPlateColorsContrastTest`:
     - Verifies WCAG AA contrast (`>= 4.5:1` text, `>= 3.0:1` accent) across every `PlateCategory` in both Light and Dark themes.
   - `GemmaMealBalanceParserTest`:
     - Verifies strict JSON parsing, invalid-category rejection, span alignment, cancellation safety, and `Unavailable`/`Failed` fallbacks.
   - `SignalsCalculatorTest` & `GoalsEvaluatorTest`:
     - Verifies Meal Balance Signals card metrics/thresholds and `PLATE_BALANCE` SMART goal evaluation.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `MorselDatabaseMigrationTest`: verifies lossless `MIGRATION_7_8` adding `item_plate_overrides` and `phrase_plate_overrides` with cascading deletes on `items` and `planned_entry_items`.
   - `MealBalanceUiTest` (with `composeRule.enableAccessibilityChecks()`):
     - Logging a balanced meal renders inline category highlights and a filled `3/3` slot mini-plate on `LogScreen` alongside the `DayBalanceStrip`.
     - Tapping the slot balance indicator opens the breakdown sheet, overrides an ambiguous item (e.g., `"toast"` → `Whole grains`) with `"Always use this"`, and immediately updates the highlight and day balance.
     - Planned entries on `LogScreen` and live typing in `EditorScreen` / `PlanMealScreen` render parsed category feedback accurately.
     - Toggling `"Show meal balance highlights"` off in `SettingsScreen` removes highlights cleanly.
   - `EncryptedStorageAndroidTest`: verifies `EncryptedStorage.reset()` clears `item_plate_overrides`, `phrase_plate_overrides`, and `morsel_meal_balance_prefs`.
3. **Static & privacy verification:**
   - `npm run format:check`, `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.

---

## 11. Phased Implementation Roadmap

1. **Phase 1 — Domain, Catalog & Parsing Engine:**
   - Add `PlateCategory`, `MealBalanceModels`, `MealBalanceParser`, and `MealBalanceCalculator` with full JVM unit tests.
   - Enrich `food_catalog_v1.tsv` with curated `plate_categories` and integrity tests.
2. **Phase 2 — Theme Tokens & Core UI (`LogScreen`, `EditorScreen`, `PlanMealScreen`):**
   - Add `MorselPlateColors` (Light + Dark) with automated WCAG AA contrast tests, `HighlightedFoodText`, `MiniPlateIndicator`, and `DayBalanceStrip`.
   - Wire inline highlights and per-slot/per-day indicators into `DayCalendarView` / `DayEntryCards` (logged and planned entries) plus live previews in `EditorScreen` and `PlanMealScreen`.
   - Add Settings toggle (`MealBalancePreferencesStore`).
3. **Phase 3 — Breakdown Sheets, Encrypted Overrides & Optional Gemma Assist:**
   - Add Room `MIGRATION_7_8` (`item_plate_overrides`, `phrase_plate_overrides`) and `MealBalanceOverrideRepository`.
   - Build Slot & Day Balance `ModalBottomSheet`s with one-tap overrides, personal phrase rules, Harvard attribution explainer, and optional `GemmaMealBalanceParser` integration.
4. **Phase 4 — Signals & SMART Goals Integration:**
   - Add the Meal Balance card to `SignalsScreen` and `PLATE_BALANCE` rules to `GoalsScreen` / `GoalsEvaluator`.
