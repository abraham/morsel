# Unified Item Text Parser Pipeline Specification

## 1. Purpose, Scope, and Principles

This specification defines a single, consolidated **Item Text Parsing Pipeline** (`fyi.morsel.data.parser`) for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

As Morsel grew across Autocomplete, Meal Planning, Shopping List, SMART Goals, and Meal Balance, each feature introduced its own text normalizer, clause splitter, quantity stripper, food-catalog lookup index, keyword classifier, and on-device AI JSON response parser. This specification consolidates those overlapping implementations into **one deterministic, span-preserving, pure-Kotlin pipeline** backed by a **single shared offline catalog index**, while keeping domain-specific scheduling and goal-rule parsing cleanly decoupled downstream.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, and accessibility invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`food-autocomplete.md`](./food-autocomplete.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`goals.md`](./goals.md), [`meal-balance.md`](./meal-balance.md), and [`on-device-ai.md`](./on-device-ai.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### 1.1 Current Fragmentation Audit (Why Consolidation Matters)

| Responsibility                                     | Current Duplicated Implementations                                                                                                                                                                                                                                                                                                                                                                                                                                  | Divergences & Bugs Fixed by Consolidation                                                                                                                                                                                                                                                                                          |
| -------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Normalization, diacritic folding & plural stemming | [`FoodTextNormalizer`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/FoodTextNormalizer.kt), [`ShoppingListOrganizer.normalizeName`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingListOrganizer.kt), [`ShoppingCategoryClassifier`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingCategoryClassifier.kt), [`GoalsEvaluator`](../apps/android/app/src/main/java/fyi/morsel/data/goals/GoalsEvaluator.kt) | Shopping List does not fold diacritics (`"Açaí"` vs. `"Acai"`) or plurals (`"Blueberry"` vs. `"Blueberries"`), creating duplicate grocery items. `KEYWORD_FREQUENCY` goals miss plurals (`"salad"` vs. `"salads"`) and diacritics (`"cafe"` vs. `"café"`).                                                                         |
| Clause splitting & compound protection             | [`ActiveClauseParser`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/ActiveClauseParser.kt), [`ShoppingListOrganizer.splitClauses`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingListOrganizer.kt), [`MealBalanceParser.splitClauseRanges`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceParser.kt)                                                                                                  | `ActiveClauseParser` does not protect `"mac and cheese"` (splitting on `"and"` mid-phrase) and ignores `"over"` / `"topped with"`. `ShoppingListOrganizer` mutates text with `\u0000` placeholders (destroying character offsets) and protects `"rice and beans"` as one indivisible blob instead of splitting into grocery items. |
| Leading quantity, unit & lead-in stripping         | [`ActiveClauseParser`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/ActiveClauseParser.kt), [`MealBalanceParser`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceParser.kt), [`ShoppingListOrganizer`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingListOrganizer.kt)                                                                                                                                 | `ActiveClauseParser` matches `\d+` before `\d+/\d+` (failing to strip `"1/2 "` on `"1/2 avo"`). `ShoppingListOrganizer` strips only `"a/an/some"`, leaving `"2 bananas"` and `"bananas"` as separate grocery rows.                                                                                                                 |
| Bundled catalog indexing (`food_catalog_v1.tsv`)   | [`FoodCatalogIndex`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/FoodAutocompleteEngine.kt), [`MealBalanceParser`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceParser.kt)                                                                                                                                                                                                                                               | Two independent `HashMap` indexes are built in memory over the same 2,742-row TSV asset and warmed separately (`FoodAutocompleteRepository` vs. `MealBalanceEngine`).                                                                                                                                                              |
| Deterministic food/drink rule tables               | [`ShoppingCategoryClassifier`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingCategoryClassifier.kt), [`MealBalanceRules`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceRules.kt), [`GoalTextParser.DRINK_KEYWORDS`](../apps/android/app/src/main/java/fyi/morsel/data/goals/GoalTextParser.kt)                                                                                                                         | Overlapping hardcoded phrase/word sets risk drift between grocery aisle, Healthy Eating Plate group, and `ItemType.DRINK` inference.                                                                                                                                                                                               |
| On-device AI JSON response cleanup                 | [`MealBalanceAiResponseParser`](../apps/android/app/src/main/java/fyi/morsel/data/ai/MealBalanceAiParser.kt), [`ShoppingListAiResponseParser`](../apps/android/app/src/main/java/fyi/morsel/data/ai/ShoppingListAiOrganizer.kt), [`MealPlanAiResponseParser`](../apps/android/app/src/main/java/fyi/morsel/data/ai/MealPlanAiParser.kt), [`GoalAiResponseParser`](../apps/android/app/src/main/java/fyi/morsel/data/ai/GoalAiParser.kt)                             | Duplicated markdown fence stripping, lenient JSON extraction, and substring-to-span alignment helpers.                                                                                                                                                                                                                             |

### 1.2 Scope Boundary

- **In scope (consolidated into `fyi.morsel.data.parser`):**
  1. Text normalization, diacritic folding, tokenization, plural stemming, `dedupKey`, and bounded edit distance.
  2. Lossless, span-preserving clause segmentation (both full-description and cursor-aware active-clause modes) with protected indivisible compounds.
  3. Leading quantity, unit, size, and lead-in prefix extraction (preserving exact character ranges and `%` qualifiers).
  4. Single shared in-memory catalog index (`UnifiedFoodCatalogIndex`) + process-scoped `FoodCatalogRegistry`.
  5. Unified food/drink entity resolution (`FoodEntityResolver`) combining overrides, catalog lookups, deterministic rules (`FoodRuleClassifier`), and longest-first n-gram fallback to emit `ShoppingCategory`, `PlateCategory` list, and inferred `ItemType` in one pass.
  6. Shared lenient JSON extraction and UTF-16 span-alignment helpers (`AiJsonResponseParser`, `SpanAligner`) for all Tier 2 Gemma parsers.
- **Out of scope (remain dedicated domain parsers that call into this pipeline):**
  - Schedule, date, weekday, time, and slot extraction in [`MealPlanTextParser`](../apps/android/app/src/main/java/fyi/morsel/data/MealPlanTextParser.kt) (which strips schedule/slot metadata first, then passes the extracted food text through `ItemTextPipeline`).
  - Operator, numeric target, cadence, preparation, and eating-window rule extraction in [`GoalTextParser`](../apps/android/app/src/main/java/fyi/morsel/data/goals/GoalTextParser.kt) (which delegates drink/food keyword inference and plate-category detection to `ItemTextPipeline`).
  - External OpenStreetMap geocoding JSON parsing in [`NominatimParser`](../apps/android/app/src/main/java/fyi/morsel/data/osm/NominatimParser.kt) (unrelated to food/drink item text).

### 1.3 Design Principles

1. **Lossless, span-preserving IR (`ParsedItemText`):** Every stage operates on exact UTF-16 `IntRange` offsets into the original `rawText`. No stage may mutate intermediate strings in a way that invalidates character offsets.
2. **One source of truth for language rules & catalog data:** Every consumer shares one normalizer, one compound table, one quantity parser, one deterministic fallback classifier, and one in-memory index over `food_catalog_v1.tsv`.
3. **Pay only for the stages you need:** Keystroke autocomplete runs `ParseMode.ACTIVE_CLAUSE_ONLY` (Stages 1–3 only, `< 0.5 ms`), while Meal Balance, Shopping List, and Goals run `ParseMode.FULL_ANALYSIS` (Stages 1–4, `< 2 ms`).
4. **Pure Kotlin, zero Android dependencies:** Every pipeline class under `fyi.morsel.data.parser` MUST compile and run on pure JVM without Robolectric or Android `Context`, executing safely on `Dispatchers.Default`.
5. **100% offline, zero plaintext leakage:** The pipeline is stateless and in-memory only. Personal overrides and history are passed as volatile snapshots projected from SQLCipher-encrypted `morsel.db`; zero food text is written to disk, `SharedPreferences`, `SavedStateHandle`, or logs.
6. **Crash-proof on arbitrary user input:** Empty strings, emoji, combining diacritics, punctuation-only input, mismatched quotes, and multi-kilobyte pastes MUST never throw exceptions or violate span invariants.

---

## 2. Unified Pipeline Architecture

```text
rawText: String + ItemParseRequest(itemType, mode, cursorOffset?, overrides)
        │
        ▼  Stage 1: Normalization & Stemming (TextNormalizer)
        │    • NFD diacritic strip, Locale.ROOT lowercase, whitespace collapse
        │    • Token spans (exact UTF-16 ranges), plural stems, plural-folded dedupKey
        │
        ▼  Stage 2: Span-Preserving Clause Segmentation (ClauseSegmenter)
        │    • Range-masks indivisible compounds ("mac and cheese", "pb and j", ...)
        │    • FULL_ANALYSIS: emits all trimmed clause ranges
        │    • ACTIVE_CLAUSE_ONLY: emits cursor-aware active trailing clause range
        │
        ▼  Stage 3: Quantity, Unit & Lead-In Extraction (QuantityPrefixParser)
        │    • Strips leading fractions (1/2, ½), decimals, number words, units, "of",
        │      and lead-ins ("side of", "drizzle of") while guarding percentages (100%)
        │    • Records both leadingPrefixRange (for autocomplete insert) & foodRange
        │
        ├──► [Early exit when mode == ACTIVE_CLAUSE_ONLY] ──► FoodAutocompleteEngine
        │
        ▼  Stage 4: Entity Resolution & Enrichment (FoodEntityResolver)
        │    • Precedence: USER_OVERRIDE > PERSONAL_PHRASE_RULE > CATALOG_MATCH
        │                  > DETERMINISTIC_RULE > ON_DEVICE_AI
        │    • Exact clause lookup -> longest-first n-gram (4 -> 3 -> 2 -> 1) fallback
        │    • Emits sorted, non-overlapping ResolvedFoodSpan entries carrying:
        │      catalogItemId?, inferredType, shoppingCategory, plateCategories, source
        │
        ▼  Stage 5: Consumer Feature Projections (Stateless Adapters)
             ├── Autocomplete   -> ParsedAutocompleteInput + UnifiedFoodCatalogIndex search
             ├── Meal Balance   -> ParsedItemBalance -> MealBalanceCalculator & HighlightedFoodText
             ├── Shopping List  -> Deduplicated ingredients (by dedupKey) + aisle classification
             ├── SMART Goals    -> Plural/diacritic-aware KEYWORD_FREQUENCY + PLATE_BALANCE
             └── Meal Planning  -> ItemType.DRINK/FOOD inference & clean multi-item drafts
```

---

## 3. Canonical Domain Models & Invariants (`fyi.morsel.data.parser`)

### 3.1 Core Data Types

```kotlin
enum class ParseMode {
    /** Stages 1–3 only (cursor-aware active clause extraction for keystroke autocomplete). */
    ACTIVE_CLAUSE_ONLY,

    /** Stages 1–4 (full clause segmentation, quantity stripping, and entity resolution). */
    FULL_ANALYSIS
}

/** Inclusive-start, exclusive-end UTF-16 slice in the original `rawText`. */
data class TextSpan(val startIndex: Int, val endIndex: Int) {
    init {
        require(startIndex >= 0 && endIndex > startIndex) {
            "TextSpan must satisfy 0 <= startIndex < endIndex (got $startIndex..<$endIndex)"
        }
    }

    val length: Int get() = endIndex - startIndex
    fun slice(source: String): String = source.substring(startIndex, endIndex)
}

data class QuantityPrefix(
    val span: TextSpan,
    val rawText: String,
    val amountText: String?,
    val unitText: String?
)

/**
 * One segmented clause of an item description with exact offsets for both the raw clause and the
 * food-noun portion after stripping leading quantities, units, bullets, or filler lead-ins.
 */
data class ParsedClause(
    val clauseSpan: TextSpan,
    val foodSpan: TextSpan,
    val quantityPrefix: QuantityPrefix?,
    val rawFoodText: String,
    val normalizedFood: String,
    val dedupKey: String,
    val isContinuationClause: Boolean
)

/**
 * One resolved food/drink mention inside `rawText`, carrying unified metadata for every consumer.
 */
data class ResolvedFoodSpan(
    val span: TextSpan,
    val text: String,
    val normalizedPhrase: String,
    val dedupKey: String,
    val catalogItemId: String?,
    val inferredType: ItemType,
    val shoppingCategory: ShoppingCategory,
    val plateCategories: List<PlateCategory>,
    val source: ParseSource
)

data class ItemParseRequest(
    val rawText: String,
    val itemType: ItemType = ItemType.FOOD,
    val mode: ParseMode = ParseMode.FULL_ANALYSIS,
    val cursorOffset: Int? = null,
    val itemId: Long? = null,
    val overrides: MealBalanceOverrides = MealBalanceOverrides()
)

data class ParsedItemText(
    val rawText: String,
    val itemType: ItemType,
    val clauses: List<ParsedClause>,
    val resolvedSpans: List<ResolvedFoodSpan>,
    val unclassifiedClauses: List<ParsedClause>,
    val activeClausePrefix: String,
    val activeClauseQuery: String,
    val activeClauseIsContinuation: Boolean,
    val activeClauseHasQuantityPrefix: Boolean
)
```

### 3.2 Mandatory Structural Invariants

Every `ParsedItemText` emitted by `ItemTextPipeline` MUST satisfy:

1. **Exact UTF-16 slice fidelity:** For every `ParsedClause`, `clause.foodSpan.slice(rawText) == clause.rawFoodText` and `clause.clauseSpan.startIndex <= clause.foodSpan.startIndex < clause.foodSpan.endIndex <= clause.clauseSpan.endIndex <= rawText.length`. For every `ResolvedFoodSpan`, `resolved.span.slice(rawText) == resolved.text`.
2. **Sorted, non-overlapping spans:** `resolvedSpans` MUST be sorted strictly ascending by `span.startIndex` with `prev.span.endIndex <= next.span.startIndex`.
3. **Deterministic purity:** Given identical `(ItemParseRequest, UnifiedFoodCatalogIndex)` inputs, `ItemTextPipeline.parse(...)` MUST return an equal `ParsedItemText` regardless of device locale (`Locale.ROOT` for all internal normalization/case-folding) or thread scheduling.
4. **Total function (no throws on valid strings):** Blank, punctuation-only, surrogate-pair/emoji, or very long strings MUST return a valid `ParsedItemText` without throwing `IndexOutOfBoundsException` or `IllegalArgumentException`.

---

## 4. Stage-by-Stage Specification

### 4.1 Stage 1: Normalization, Tokenization & Stemming (`TextNormalizer`)

Promotes and supersedes [`FoodTextNormalizer`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/FoodTextNormalizer.kt) as the single normalization authority for the entire app:

1. **`normalize(text)`:** Applies `Normalizer.Form.NFD`, removes combining diacritical marks (`\p{M}+`), trims, collapses internal whitespace runs (`\s+`) to a single space, and lowercases with `Locale.ROOT`.
2. **`tokenSpans(text)` / `tokens(text)`:** Splits on `[^\p{L}\p{N}]+` (or matches `[\p{L}\p{Nd}]+(?:['’\-][\p{L}\p{Nd}]+)*` when preserving apostrophes/hyphens for exact UTF-16 n-gram spans).
3. **`stems(token)`:** Preserves the exact plural-aware prefix stemming rules from [`food-autocomplete.md`](./food-autocomplete.md) §3.1:
   - Length `<= 3`: `[token]`.
   - `-ies` → `[base + "y", base + "ie"]` (`"berries"` → `["berry", "berrie"]`).
   - `-oes`, `-ches`, `-shes`, `-sses`, `-xes`, `-zes` → drop `-es` (`"tomatoes"` → `"tomato"`).
   - Trailing `-s` excluding false plurals (`-ss`, `-us`, `-is` like `"hummus"`, `"swiss"`, `"couscous"`) → drop `-s`.
4. **`dedupKey(text)`:** Plural-folded normalized token string (`"Frozen blueberries"` and `"frozen blueberry"` both → `"frozen blueberri"`). Used uniformly by Autocomplete deduplication, Shopping List deduplication, Personal Phrase Override matching, and Catalog lookups.
5. **`isWithinEditDistanceOne(a, b)`:** Bounded Damerau-Levenshtein `<= 1` helper retained for Autocomplete's typo fallback.
6. **`containsPhraseMatch(text, query)`:** New shared plural- and diacritic-aware word-boundary phrase matcher used by `GoalsEvaluator` (`KEYWORD_FREQUENCY`) so a goal for `"salad"` matches `"Salads"` and `"cafe"` matches `"Café"`.

### 4.2 Stage 2: Span-Preserving Clause Segmentation (`ClauseSegmenter`)

Replaces `ActiveClauseParser`'s regex scan, `ShoppingListOrganizer.splitClauses`, and `MealBalanceParser.splitClauseRanges` with one range-based segmenter:

1. **Protected indivisible compounds (range-masked, zero string mutation):**
   - Scans `rawText.lowercase(Locale.ROOT)` with word-boundary guards to collect protected `IntRange`s for true single-dish compounds whose `"and"` is part of the dish name:
     - `"peanut butter and jelly"`, `"pb and j"`, `"macaroni and cheese"`, `"mac and cheese"`, `"half and half"`, `"oil and vinegar"`, `"salt and pepper"`, `"bread and butter"`, `"biscuits and gravy"`, `"fish and chips"`, `"bangers and mash"`, `"surf and turf"`, `"strawberries and cream"`, `"peaches and cream"`, `"cookies and cream"`.
   - **Intentional unification of decomposable pairs:** Multi-item pairs like `"apple and peanut butter"`, `"rice and beans"`, `"beans and rice"`, `"chips and salsa"`, and `"chips and guacamole"` are NOT masked as indivisible—splitting them improves **both** Meal Balance (highlighting each item in its own category color) and Shopping List (placing `"Rice"` in Bakery & Grains, `"Beans"` in Pantry, `"Apple"` in Produce, `"Peanut butter"` in Pantry).
2. **Separator grammar:**
   - Matches `(?:[,;\n+&]|(?i)\b(?:topped\s+with|served\s+with|and|with|over|on|plus)\b)` outside any protected compound range.
   - Leading bullet/quote punctuation (`-`, `*`, `•`, `–`, `—`, `(`, `[`, `"`, `'`) and trailing clause punctuation (`.`, `,`, `;`, `:`, `!`, `?`, `)`, `]`, `"`, `'`) are trimmed by advancing `startIndex`/`endIndex` without allocating modified copies.
3. **Active-clause mode (`ParseMode.ACTIVE_CLAUSE_ONLY`):**
   - Slices `window = rawText.substring(0, (cursorOffset ?: rawText.length).coerceIn(0, rawText.length))`.
   - Finds the last unmasked separator in `window` (using only `,`, `;`, `+`, `&`, `and`, `with` so typing `"chicken on..."` or `"salad over..."` still behaves naturally during autocomplete, or respecting the full separator set cleanly while never splitting inside `"mac and cheese"`!).
   - Exposes `activeClausePrefix` (`rawText.substring(0, foodStart)`) and `activeClauseQuery` (`rawText.substring(foodStart, window.length)`) so `ParsedAutocompleteInput.buildInsertText(...)` preserves exact user casing, prior clauses, and leading quantities.

### 4.3 Stage 3: Quantity, Unit & Lead-In Extraction (`QuantityPrefixParser`)

Consolidates `ActiveClauseParser.extractLeadingQuantityPrefix` and `MealBalanceParser.stripLeadingPrefix`:

1. **Lead-in phrases:** Matches `(?i)^(?:(?:a|an|some)\s+)?(?:side|drizzle|splash|dash|pinch|handful|bowl|cup|glass|mug|plate|slice|slices|piece|pieces|scoop|scoops|serving|servings|can|bottle)\s+of\s+`.
2. **Quantity + optional unit/size + optional `"of"`:**
   - **Fraction-first ordering (fixes `1/2` bug):** `(?i)^(?:(?:\d+/\d+|\d+(?:[.,]\d+)?|½|¼|¾|⅓|⅔)|a|an|one|two|three|four|five|six|half|some)\b`.
   - **Percentage guard:** MUST abort if the character immediately following the matched quantity is `'%'` (keeping `"100% whole wheat toast"` intact!).
   - **Unit/size vocabulary:** Unified set (`small`, `medium`, `large`, `big`, `little`, `cup(s)`, `slice(s)`, `tbsp`, `tsp`, `tablespoon(s)`, `teaspoon(s)`, `piece(s)`, `bowl(s)`, `glass(es)`, `bottle(s)`, `can(s)`, `serving(s)`, `oz`, `g`, `gram(s)`, `handful`, `scoop(s)`, `mug`, `plate`, `bunch`, `drizzle`, `splash`).
   - **Connecting `"of"`:** Optional `"of "` following quantity or unit.
3. **Chained pass (max 2 iterations):** Handles nested prefixes like `"a side of 2 cups of spinach"` → `quantityPrefix = "a side of 2 cups of "`, `foodSpan = "spinach"`.
4. **Never empties the clause:** If stripping would leave zero non-whitespace characters (e.g., user has only typed `"2 cups "` so far), returns `foodSpan = clauseSpan` (for `FULL_ANALYSIS`) or empty `activeClauseQuery` with full `activeClausePrefix` (for `ACTIVE_CLAUSE_ONLY`).

### 4.4 Stage 4: Unified Catalog Index & Entity Resolver (`UnifiedFoodCatalogIndex`, `FoodEntityResolver`)

#### A. Single Shared Catalog Index (`UnifiedFoodCatalogIndex` & `FoodCatalogRegistry`)

Replaces both [`FoodCatalogIndex`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/FoodAutocompleteEngine.kt) and [`MealBalanceParser`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceParser.kt)'s duplicate maps with ONE immutable index constructed once per process off the main thread:

- Holds:
  - `indexedItems: List<IndexedCatalogItem>` (precomputed `normalizedName`, `tokens`, `dedupKey`, `indexedAliases` for Autocomplete scoring).
  - `exactByNormalized: Map<String, List<FoodCatalogItem>>` (O(1) exact name/alias lookup).
  - `byDedupKey: Map<String, List<FoodCatalogItem>>` (O(1) plural-folded name/alias lookup).
- Exposes typed lookup helpers:
  - `lookupItem(normalized: String, dedupKey: String, preferredType: ItemType?): FoodCatalogItem?` (prefers matching `ItemType`, then non-empty `plateCategories`, then `isIngredient`, then `popularityTier`).
  - `lookupShoppingCategory(name: String): ShoppingCategory?` (delegates directly to `lookupItem`).
- **`FoodCatalogRegistry`:** Process-scoped holder wired in [`AppContainer`](../apps/android/app/src/main/java/fyi/morsel/AppContainer.kt) exposing `val index: StateFlow<UnifiedFoodCatalogIndex>` (starts immediately as `UnifiedFoodCatalogIndex.EMPTY`, warms once on `Dispatchers.Default` via `AppStartupCoordinator` with `Mutex` single-load guard and `loadCatalogOrEmpty()` cancellation-safe fallback). Both `FoodAutocompleteRepository` and `ItemTextPipeline` share this single `FoodCatalogRegistry`.

#### B. Unified Deterministic Fallback Classifier (`FoodRuleClassifier`)

Consolidates [`MealBalanceRules`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceRules.kt), [`ShoppingCategoryClassifier`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingCategoryClassifier.kt), and [`GoalTextParser.DRINK_KEYWORDS`](../apps/android/app/src/main/java/fyi/morsel/data/goals/GoalTextParser.kt) into one pure-Kotlin rule classifier returning:

```kotlin
data class DeterministicFoodClassification(
    val inferredType: ItemType,
    val shoppingCategory: ShoppingCategory,
    val plateCategories: List<PlateCategory>
)
```

- Preserves every Harvard Healthy Eating Plate rule from [`meal-balance.md`](./meal-balance.md) §4.1 (white potatoes vs. sweet potatoes, whole vs. refined grains, plant-based protein overrides, red/processed meat limits, healthy drinks vs. fruit juice vs. sugary drinks vs. alcohol).
- Preserves [`shopping-list.md`](./shopping-list.md) §3.3's explicit `"frozen ..."` prefix rule (`ShoppingCategory.FROZEN`) orthogonal to `plateCategories` (so `"Frozen blueberries"` yields `shoppingCategory = FROZEN`, `plateCategories = [FRUITS]`, `inferredType = FOOD`!).
- Explicitly recognizes neutral seasonings/non-food items (`"Salt"`, `"Baking powder"`, `"Paper towels"`) with `plateCategories = emptyList()`.

#### C. Entity Resolution Precedence & Longest-First N-Gram Fallback (`FoodEntityResolver`)

For each `ParsedClause` in `FULL_ANALYSIS` mode:

1. **Per-item `USER_OVERRIDE`:** If `request.itemId` has a `USER_OVERRIDE` in `request.overrides.itemOverrides`, sanitize its spans against `rawText.length` (enforcing exact slice + non-overlap) and return immediately.
2. **Whole-clause match:** Check in strict precedence order:
   1. `PERSONAL_PHRASE_RULE` (`overrides.phraseOverrides` by `normalizedFood` then `dedupKey`; empty list = explicit Ignore).
   2. `CATALOG_MATCH` (`catalogIndex.lookupItem(normalizedFood, dedupKey, itemType)`; if catalog item has empty `plateCategories`, mark as neutral/ignored for plate balance while still retaining its `shoppingCategory` for Shopping List!).
   3. `DETERMINISTIC_RULE` (`FoodRuleClassifier.classifyPhrase(normalizedFood, itemType)`).
3. **Longest-first n-gram fallback (`4 → 3 → 2 → 1`):** If whole-clause resolution returned `NoMatch`, slide n-grams over exact UTF-16 word tokens inside `clause.foodSpan` (skipping single-token prep stop words like `"grilled"`, `"steamed"`, `"organic"`), resolving each matched n-gram through the same precedence (`PERSONAL_PHRASE_RULE` → `CATALOG_MATCH` → `DETERMINISTIC_RULE`).
4. **Cached `ON_DEVICE_AI` fallback:** If neither whole-clause nor n-gram fallback matched any span in `clause.foodSpan`, apply any sanitized `ON_DEVICE_AI` spans falling inside `clause.foodSpan`.
5. **Unclassified tracking:** If zero spans matched in `clause`, record `clause` in `unclassifiedClauses` (unless explicitly ignored by a personal phrase rule or catalog-neutral seasoning).

### 4.5 Shared On-Device AI Response Utilities (`AiJsonResponseParser` & `SpanAligner`)

Consolidates duplicated code across `MealBalanceAiParser`, `ShoppingListAiOrganizer`, `MealPlanAiParser`, and `GoalAiParser` into `fyi.morsel.data.ai.AiJsonResponseParser`:

- `stripCodeFence(rawOutput: String): String` — removes optional ` ```json ... ``` ` wrappers.
- `extractJsonObject(rawOutput: String): JsonObject?` — lenient direct parse with `{ ... }` substring fallback.
- `extractJsonArray(rawOutput: String, wrapperKeys: List<String> = listOf("items", "spans")): JsonArray?` — lenient array parse with `[ ... ]` and wrapped-object fallback.
- `SpanAligner.alignPhrases(description: String, candidates: List<Pair<String, T>>): List<AlignedSpan<T>>` — case-insensitive, word-boundary, non-overlapping UTF-16 alignment back into `description` with optional full-description fallback for composite dish names (e.g., `"Bibimbap"`).

---

## 5. Consumer Integration Contracts

### 5.1 Food Autocomplete ([`food-autocomplete.md`](./food-autocomplete.md))

- `FoodAutocompleteEngine.suggest(...)` calls `ItemTextPipeline.parse(ItemParseRequest(rawInput, itemType, mode = ParseMode.ACTIVE_CLAUSE_ONLY, cursorOffset = cursorOffset))`.
- Uses `parsed.activeClausePrefix`, `parsed.activeClauseQuery`, `parsed.activeClauseIsContinuation`, and `parsed.activeClauseHasQuantityPrefix` directly in `AutocompleteInsertBuilder` (preserving proper-noun capitalization rules like `"Greek yogurt"` and `"Caesar salad"`).
- Queries `UnifiedFoodCatalogIndex.indexedItems` directly instead of owning a separate `FoodCatalogIndex`.
- **Behavioral improvements:** `"1/2 avo"` now strips `"1/2 "` cleanly and suggests `"Avocado"` (`"1/2 avocado"`); `"mac and ch"` no longer splits inside `"mac and cheese"`.

### 5.2 Meal Balance ([`meal-balance.md`](./meal-balance.md))

- `MealBalanceParser` becomes a thin adapter delegating to `ItemTextPipeline.parse(..., mode = ParseMode.FULL_ANALYSIS)` and mapping `ResolvedFoodSpan` entries with `plateCategories.isNotEmpty()` to `ParsedFoodSpan`.
- `MealBalanceEngine` is retired or delegates directly to `FoodCatalogRegistry` so catalog loading happens once app-wide.
- Zero behavioral regressions on any existing `MealBalanceParserTest`, `MealBalanceCalculatorTest`, or `FoodCatalogPlateIntegrityTest` case.

### 5.3 Shopping List ([`shopping-list.md`](./shopping-list.md))

- `ShoppingListOrganizer.organize(...)` runs each `PlannedEntryItem` through `ItemTextPipeline.parse(..., mode = ParseMode.FULL_ANALYSIS)`.
- Deduplicates grocery items across planned meals by `clause.dedupKey` (or `resolvedSpan.dedupKey`), stripping leading quantities (`"2 bananas"` + `"3 bananas"` → `"Bananas ×2"`) and folding diacritics & plurals (`"Frozen blueberries"` + `"frozen blueberry"` → `"Frozen blueberries ×2"`, `"Açaí"` + `"Acai"` → `"Açaí ×2"`).
- Resolves `ShoppingCategory` directly from the unified `FoodEntityResolver` (honoring `"frozen ..."` → `FROZEN`, catalog aisle lookup, deterministic rules, and `ItemType.DRINK` → `BEVERAGES`).
- Manual trip additions in `ShoppingListViewModel` use the same `ItemTextPipeline` single-clause categorization.

### 5.4 SMART Goals ([`goals.md`](./goals.md))

- `GoalsEvaluator.countKeywordFrequency` replaces raw regex matching with `TextNormalizer.containsPhraseMatch(item.description, goal.keyword)` so plurals and diacritics match cleanly.
- `GoalsEvaluator.countPlateBalance` uses the shared `ItemTextPipeline` + `MealBalanceCalculator` backed by `FoodCatalogRegistry`.
- `GoalTextParser` replaces its hardcoded 16-word `DRINK_KEYWORDS` set with `FoodEntityResolver` / `UnifiedFoodCatalogIndex` (`inferredType == ItemType.DRINK`), improving drink detection for `"cold brew"`, `"oat milk latte"`, `"sparkling water"`, `"kombucha"`, etc.

### 5.5 Meal Planning ([`meal-planning.md`](./meal-planning.md))

- `MealPlanTextParser` continues extracting time, slot, and schedule expressions first, then passes the extracted food description through `ItemTextPipeline` (`FULL_ANALYSIS`) to:
  1. Infer `ItemType.DRINK` automatically when all resolved spans are drinks (e.g., `"black coffee every weekday at 8am"` → `ItemType.DRINK`, not `ItemType.FOOD`), and
  2. Optionally split multi-part descriptions when appropriate while keeping single-meal phrasing natural.

### 5.6 Dependency Graph (`AppContainer` & `AppStartupCoordinator`)

- [`AppContainer`](../apps/android/app/src/main/java/fyi/morsel/AppContainer.kt) owns ONE `foodCatalogRegistry: FoodCatalogRegistry` and ONE `itemTextPipeline: ItemTextPipeline` (backed by `foodCatalogRegistry`).
- [`AppStartupCoordinator`](../apps/android/app/src/main/java/fyi/morsel/AppStartupCoordinator.kt) warms `foodCatalogRegistry.warmUp()` once off the main thread after storage unlocks (replacing separate `foodAutocompleteRepository.warmUp()` and `mealBalanceEngine.warmUp()` catalog loads).

---

## 6. Performance, Memory & Privacy Budgets

| Metric                                                | Budget / Invariant                                                                                                  |
| ----------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------- |
| `ParseMode.ACTIVE_CLAUSE_ONLY` latency (keystroke)    | `< 0.5 ms` p99 on mid-range Android 14+ CPU (zero catalog lookup, zero regex recompilation)                         |
| `ParseMode.FULL_ANALYSIS` latency (single item)       | `< 2.0 ms` p99 (O(1) hash lookups + bounded `4→1` n-gram window)                                                    |
| Full day evaluation (20 items)                        | `< 15 ms` on `Dispatchers.Default`                                                                                  |
| One-time `UnifiedFoodCatalogIndex` build (2,742 rows) | `< 35 ms` off main thread, loaded once per process via `Mutex`                                                      |
| Catalog memory overhead                               | Reduced by ~45% compared to maintaining separate `FoodCatalogIndex` + `MealBalanceParser` maps                      |
| Main-thread disk I/O                                  | Strictly `0` (`StrictMode` clean)                                                                                   |
| Plaintext leakage                                     | Zero disk writes, zero `SharedPreferences` text, zero `SavedStateHandle` text, zero log output of user descriptions |
| Permissions & network                                 | Zero new permissions, zero network calls (`verifyReleaseManifestPrivacy` unchanged)                                 |

---

## 7. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `TextNormalizerTest`: diacritic folding, plural stemming, false-plural protection (`"hummus"`, `"swiss"`, `"couscous"`), `dedupKey`, Damerau-Levenshtein `<= 1`, and `containsPhraseMatch` (plural + diacritic word-boundary matching).
   - `ClauseSegmenterTest`: exact UTF-16 offsets, indivisible compound protection (`"mac and cheese"`, `"peanut butter and jelly"`), decomposable pair splitting (`"apple and peanut butter"`, `"rice and beans"`), cursor-aware `ACTIVE_CLAUSE_ONLY` slicing, and malformed/punctuation-only input resilience.
   - `QuantityPrefixParserTest`: fractions (`"1/2 avocado"`, `"3/4 cup oats"`, `"½ banana"`), decimals, number words, units, lead-ins (`"a drizzle of olive oil"`, `"side of broccoli"`), chained prefixes, and percentage protection (`"100% whole wheat toast"`).
   - `UnifiedFoodCatalogIndexTest` & `FoodCatalogRegistryTest`: single-load `Mutex` caching, graceful IO fallback, `CancellationException` rethrow, and O(1) lookup consistency for both `ShoppingCategory` and `PlateCategory`.
   - `ItemTextPipelineTest`: end-to-end span invariants (exact slice fidelity, sorted non-overlapping ranges), 5-tier override precedence, n-gram fallback on unseparated multi-food clauses (`"salmon brown rice broccoli"`), catalog-neutral seasoning handling, and Harvard Healthy Eating Plate rules.
   - `AiJsonResponseParserTest`: fence stripping, lenient object/array extraction, and `SpanAligner` UTF-16 alignment + composite-dish fallback.
   - **Cross-feature parity test (`ItemTextPipelineParityTest`):** Asserts that Autocomplete, Meal Balance, Shopping List, and Goals produce consistent interpretations on shared tricky inputs (`"1/2 avocado"`, `"2 medium bananas"`, `"Açaí bowl"`, `"Frozen blueberries"`, `"Mac and cheese"`, `"Granola, frozen blueberries, and greek yogurt"`, `"Baked potato"` vs. `"Roasted sweet potato"`, `"Sparkling water"` vs. `"Cola"`).
2. **Existing regression suites:**
   - All existing tests in `FoodAutocompleteEngineTest`, `FoodCatalogIntegrityTest`, `MealBalanceParserTest`, `MealBalanceCalculatorTest`, `FoodCatalogPlateIntegrityTest`, `ShoppingListOrganizerTest`, `MealPlanTextParserTest`, `GoalTextParserTest`, `GoalsEvaluatorTest`, `PlateBalanceGoalsTest`, and `MealBalanceSignalCalculatorTest` MUST pass (with explicit test updates only where intentional bug fixes apply, such as Shopping List deduplicating `"2 bananas"` / `"bananas"` and `"Blueberry"` / `"Blueberries"`).
3. **Static & build verification:**
   - `npm run format:check`, `spotlessCheck`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `lintDebug`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.

---

## 8. Phased Consolidation & Migration Roadmap

1. **Phase 1 — Pipeline Core & Shared Catalog Index (`data/parser/`):**
   - Create `TextNormalizer`, `ClauseSegmenter`, `QuantityPrefixParser`, `UnifiedFoodCatalogIndex`, `FoodCatalogRegistry`, `FoodRuleClassifier`, `FoodEntityResolver`, `ItemTextPipeline`, and `AiJsonResponseParser` + `SpanAligner`.
   - Add full unit test coverage (`TextNormalizerTest`, `ClauseSegmenterTest`, `QuantityPrefixParserTest`, `ItemTextPipelineTest`, `AiJsonResponseParserTest`) with zero behavioral disruption to existing screens.
2. **Phase 2 — Migrate Meal Balance & Autocomplete:**
   - Re-implement `MealBalanceParser` as a thin adapter over `ItemTextPipeline` and replace `MealBalanceEngine`'s private catalog loader with `FoodCatalogRegistry`.
   - Migrate `FoodAutocompleteEngine` and `ActiveClauseParser` onto `ItemTextPipeline` (`ACTIVE_CLAUSE_ONLY`) and `UnifiedFoodCatalogIndex`, retiring duplicate `FoodCatalogIndex` and `FoodTextNormalizer` copies.
3. **Phase 3 — Migrate Shopping List:**
   - Migrate `ShoppingListOrganizer` onto `ItemTextPipeline` (`FULL_ANALYSIS`), enabling plural/diacritic folding and leading-quantity stripping in grocery deduplication and retiring `ShoppingCategoryClassifier`'s duplicate keyword tables.
4. **Phase 4 — Migrate Goals, Meal Planning & AI Response Parsers + Cleanup:**
   - Upgrade `GoalsEvaluator` (`KEYWORD_FREQUENCY`) to `TextNormalizer.containsPhraseMatch`, migrate `GoalTextParser` drink detection and `MealPlanTextParser` item-type inference onto `ItemTextPipeline`, and migrate all four `*AiResponseParser` classes onto `AiJsonResponseParser` + `SpanAligner`.
   - Remove deprecated legacy helpers and register new immutable `fyi.morsel.data.parser.*` models in [`compose-stability.conf`](../apps/android/app/compose-stability.conf).
