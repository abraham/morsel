# Food Database & Autocomplete Specification

## 1. Purpose, Scope, and Principles

This specification defines an offline **Food & Drink Database and Autocomplete** system for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Autocomplete speeds up typing food and drink names across Morsel—in the item editor, meal planner, shopping list manual-add bar, and SMART goal keyword input—by blending two strictly local sources:

1. **Personal encrypted history** derived live from the user's own encrypted `items` and `planned_entry_items` in `morsel.db`.
2. **A curated, read-only bundled offline food & drink catalog** shipped inside the APK.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, minimalism, planning, shopping, and accessibility invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`goals.md`](./goals.md), and [`signals.md`](./signals.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Zero calories, macros, or nutrition metadata:** Consistent with [`item-logging.md`](./item-logging.md) and [`goals.md`](./goals.md), the food database stores **names, aliases, item type (`FOOD` / `DRINK`), optional grocery aisle (`ShoppingCategory`), and optional typical entry slots** only. Morsel MUST NOT bundle or display calorie counts, macronutrients, serving-size grams, nutrition grades, or barcode lookup tables.
2. **100% offline, zero network calls, zero new permissions:** Autocomplete MUST execute entirely on-device with zero network requests, zero remote food APIs, and zero Android permissions. `verifyReleaseManifestPrivacy` MUST remain unchanged.
3. **Personal history first, bundled catalog second:** Foods and drinks the user has already logged or planned MUST rank ahead of generic catalog entries, while the bundled catalog eliminates cold-start friction on day one and helps with spelling and quick entry of new items.
4. **Strict privacy boundary between personal data and static catalog:**
   - The bundled catalog is a static, read-only, non-PII APK asset containing only generic food and drink names.
   - All personal food phrases, frequencies, and recency signals MUST live exclusively inside SQLCipher-encrypted `databases/morsel.db` and in volatile process memory—NEVER written into an unencrypted database, `SharedPreferences`, plain cache files, `SavedStateHandle`, or OS keyboard dictionaries (`IncognitoTextInput` remains required on every text input).
   - Deleting a log entry or resetting storage (`EncryptedStorage.reset()`) MUST immediately remove that entry's text from personal autocomplete with zero ghost remnants.
5. **Fast, unobtrusive, never steals focus:** Suggestions MUST appear inline in `< 16 ms` per keystroke without dismissing the soft keyboard, blocking manual free-text entry, or auto-saving forms. Free-text items not in the database remain first-class citizens.
6. **Respect explicit user metadata:** Selecting an autocomplete suggestion fills the item's text (and MAY set `ItemType` only when appropriate for the surface), but MUST NEVER silently infer or overwrite **Preparation** (`Origin`: `Home made`, `Pre-made`, `Takeout`, `Dining out`), consistent with [`item-logging.md`](./item-logging.md).

---

## 2. Architecture & Data Sources

### 2.1 Dual-Source Model

```text
User keystroke (Editor / Plan Meal / Shopping List / Goal Keyword)
        │
        ▼ (debounced ~75 ms, cancelled via flatMapLatest)
FoodAutocompleteEngine (pure Kotlin, Dispatchers.Default)
  ├── Source 1: PersonalFoodHistorySource (encrypted morsel.db via Room DAO)
  │     └── Aggregated live from `items` JOIN `entries` + `planned_entry_items`
  └── Source 2: BundledFoodCatalogSource (read-only APK asset, loaded lazily once)
        └── Curated generic foods & drinks + aliases + ItemType + ShoppingCategory
        │
        ▼
Normalized, deduplicated, ranked List<FoodAutocompleteSuggestion> (max 6)
```

### 2.2 Bundled Offline Food Catalog (`BundledFoodCatalogSource`)

#### Format & Storage

- Shipped as a read-only, version-controlled asset in the APK (e.g., `app/src/main/assets/food_catalog_v1.tsv` or compact JSON) so diffs are human-readable, verifiable in code review, and directly loadable in pure JVM unit tests without Robolectric.
- **Target size & budget (v1):** `1,500–3,000` everyday foods, ingredients, prepared dishes, snacks, and drinks covering broad international cuisines and common grocery staples. Asset size MUST remain strictly bounded (`<= 300 KB` uncompressed, `<= 120 KB` compressed in the APK), enforced by unit/build checks so catalog growth is always an explicit decision.
- **Provenance & licensing:** Curated from original and public-domain / CC0 sources only (including optional cleaned natural-language seed terms from public-domain USDA FoodData Central Foundation / SR Legacy)—never raw clinical USDA strings (e.g., `"Chicken, broilers or fryers, breast, meat only, cooked, roasted"`), copyrighted proprietary brand databases, or scraped restaurant menus.
- **Lazy initialization & graceful fallback:** Loaded once off the main thread (`Dispatchers.Default`) into an immutable in-memory search index on first autocomplete request (or warmed asynchronously after app startup) and cached for the process lifetime. Must never perform disk I/O on the main thread (`StrictMode` clean). All catalog lookups MUST degrade gracefully via a cancellation-safe wrapper (rethrowing `CancellationException`, returning empty on read/parse failure so logging is never blocked).
- **Scalability seam (`FoodCatalogSource` → FTS5 via SQLCipher):** Access MUST go through a `FoodCatalogSource` interface. If a future version scales past ~10,000 items (or adds an optional expanded/branded pack), the backing implementation can swap to a prebuilt read-only SQLite FTS5 (`unicode61 remove_diacritics 2`, `bm25()`) database without changing the ranker, repositories, or UI:
  - Because Android's platform SQLite does not guarantee FTS5 and Morsel already bundles SQLCipher, a read-only public SQLite catalog can be opened via SQLCipher with an empty passphrase (`ByteArray(0)`, `OPEN_READONLY`) and verified `PRAGMA user_version`.
  - When unpacked out of APK assets, an installer MUST copy atomically into `noBackupFilesDir/food/` using a `.part` file, streaming SHA-256 verification (`DigestOutputStream`), `fd.sync()`, rename, and writing the installed hash file last so an interrupted or corrupt copy is never opened and app updates replace the read-only copy wholesale with zero migrations.

#### Catalog Entry Schema (`FoodCatalogItem`)

| Field              | Type               | Required | Description                                                                                                  |
| ------------------ | ------------------ | -------- | ------------------------------------------------------------------------------------------------------------ |
| `id`               | `String`           | Yes      | Stable slug identifier (e.g., `"greek_yogurt"`, `"iced_matcha_latte"`), unique across the catalog.           |
| `name`             | `String`           | Yes      | Canonical display name in sentence case (e.g., `"Greek yogurt"`, `"Avocado toast"`, `"Sparkling water"`).    |
| `type`             | `ItemType`         | Yes      | `FOOD` or `DRINK`.                                                                                           |
| `aliases`          | `List<String>`     | No       | Common synonyms, abbreviations, or alternate spellings (e.g., `["oj"]` for `"Orange juice"`, `["pb"]`).      |
| `shoppingCategory` | `ShoppingCategory` | Yes      | Grocery aisle enum from [`shopping-list.md`](./shopping-list.md) (also usable to enrich grocery sorting).    |
| `typicalSlots`     | `Set<EntrySlot>`   | No       | Optional meal-slot affinity (e.g., `{BREAKFAST}` for `"Oatmeal"`, `{LUNCH, DINNER}` for `"Chicken Caesar"`). |
| `isIngredient`     | `Boolean`          | Yes      | `true` for standalone grocery/ingredient items (`"Spinach"`, `"Olive oil"`), `false` for composed dishes.    |
| `popularityTier`   | `Int` (`1..3`)     | Yes      | Coarse tie-breaker (`3` = everyday staple like `"Coffee"`/`"Eggs"`, `2` = common, `1` = specialty).          |

#### Catalog Integrity Invariants (Verified in Unit Tests)

- Every `id` MUST be unique and lowercase ASCII snake_case.
- Every `name` MUST be trimmed, non-blank, `<= 80` characters, and unique after normalization per `ItemType`.
- Zero entries may contain calorie, macro, or weight annotations (e.g., `"100g"`, `"kcal"`).
- Every `type`, `shoppingCategory`, and `typicalSlots` token MUST deserialize cleanly into existing `@Keep` domain enums.

### 2.3 Personal Encrypted History (`PersonalFoodHistorySource`)

Personal suggestions are derived **directly from encrypted `morsel.db`** with **no separate unencrypted or duplicated history table**:

- Reads aggregated distinct descriptions from:
  - `items` joined with `entries` (`description`, `type`, usage count, `MAX(entries.consumed_at)`, and most frequent non-null `entries.slot`), AND
  - `planned_entry_items` joined with `planned_entries` (`description`, `type`, usage count, `MAX(planned_entries.updated_at)`, and `planned_entries.slot`).
- Bounded to the most recent / frequent `500` distinct `(normalizedDescription, type)` entries per query so memory and SQLCipher query latency stay tiny even after years of logging.
- **Automatic consistency:** Because personal history is projected directly from `items` and `planned_entry_items`, editing an entry, deleting an entry, or running `EncryptedStorage.reset()` immediately updates or removes personal suggestions with zero stale data.
- **Optional indexing migration:** If profiling shows `GROUP BY` scans on large databases exceed `10 ms`, a lossless Room migration MAY add a covering index on `items(type, updated_at)` without changing any existing columns.

---

## 3. Matching, Clause Parsing, and Ranking (`FoodAutocompleteEngine`)

All normalization, clause extraction, matching, deduplication, and ranking MUST live in a pure-Kotlin `FoodAutocompleteEngine` with zero Android dependencies.

### 3.1 Text Normalization & Plural Stemming

Both user queries and candidate names/aliases MUST be normalized identically:

1. Trim leading/trailing whitespace and collapse internal runs of whitespace to a single space.
2. Lowercase with `Locale.ROOT`.
3. Strip combining diacritical marks (`Normalizer.Form.NFD` + remove `\p{M}`) so `"jalap"` matches `"Jalapeño"` and `"cafe"` matches `"Café au lait"`.
4. Split tokens on non-letter/non-digit boundaries (`[^\p{L}\p{N}]+`), preserving the original display spelling in returned suggestions.
5. **Plural-aware prefix stems:** Tokens of length `> 3` MUST expand plural forms so singular and plural queries match either number cleanly:
   - `-ies` → `-y` and `-ie` (`"berries"` matches `"Berry"` and `"Blueberries"`).
   - `-oes`, `-ches`, `-shes`, `-xes`, `-sses` → drop `-es` (`"tomatoes"` → `"tomato"`, `"peaches"` → `"peach"`).
   - Trailing `-s` (excluding false plurals ending in `-ss`, `-us`, `-is` such as `"hummus"`, `"swiss"`, `"couscous"`) → drop `-s` (`"bananas"` → `"banana"`).
6. **Plural-folded dedup key:** Deduplicating across Personal history and Bundled catalog uses a plural-folded token key (`"berries"` and `"berry"` → `"berri"`, `"eggs"` and `"egg"` → `"egg"`) so users never see both `"Blueberries"` and `"Blueberry"` side-by-side.

### 3.2 Active-Clause & Leading-Quantity Autocomplete

Morsel users frequently type multi-part meals in one item field (e.g., `"Granola, frozen blueberries, and greek yogurt"`) or lead with casual amounts (e.g., `"2 medium ban"`, `"1 cup gr yog"`, `"a glass of spar"`).

- **Active-clause extraction:** When the input contains a clause separator (`,`, `;`, `+`, `" and "`, `" with "`, `" & "`), the engine extracts the **active trailing clause** after the last separator (at the end of the text, or before the current cursor when cursor-aware):
  - Example: typing `"Granola, frozen bl"` queries `"frozen bl"` → suggests `"Frozen blueberries"`.
  - Selecting `"Frozen blueberries"` replaces **only the active clause** while preserving the prefix and natural casing: `"Granola, frozen blueberries"`.
- **Leading quantity/unit preservation:** Within the active clause (or full input), if the user leads with a numeric/word quantity (`"2"`, `"1/2"`, `"½"`, `"a"`, `"one"`, `"two"`, `"half"`) and an optional casual unit/size word (`"small"`, `"medium"`, `"large"`, `"cup"`, `"cups"`, `"slice"`, `"slices"`, `"tbsp"`, `"tsp"`, `"piece"`, `"bowl"`, `"glass"`, `"bottle"`, `"can"`, `"oz"`, `"g"`, plus optional `"of"`), the engine MUST strip that prefix when querying and preserve it verbatim on selection (e.g., `"2 medium ban"` → `"2 medium bananas"`, `"a cup of cof"` → `"a cup of coffee"`).
- When neither a separator nor a quantity prefix is present, the full input is queried and replaced on selection.

### 3.3 Query Threshold & Matching Rules

- **Empty query (`""`):**
  - On `EditorScreen` and `PlanMealScreen`: MAY show up to `5` compact **Personal recent/frequent chips** (matching the current `ItemType` and boosted by current `EntrySlot`), never dumping generic catalog items before the user types.
  - On `ShoppingListScreen` and `GoalEditorScreen`: shows no autocomplete dropdown when empty.
- **1-character query:** Matches **exact prefix only** on Personal history (and top `popularityTier == 3` catalog items matching `ItemType`) to avoid noisy suggestions.
- **`>= 2`-character query:** Supports:
  1. **Full-phrase prefix match** (`normalizedName.startsWith(query)`).
  2. **Multi-token prefix match** (every whitespace-separated query token matches the start of a word in `normalizedName`, in any order—e.g., `"gr yog"` or `"yog gr"` matches `"Greek yogurt"`).
  3. **Alias match** (prefix or token-prefix match on any catalog alias, displaying the canonical name with an optional subtle matched-alias hint when non-obvious, e.g., `"Orange juice (OJ)"`).
  4. **Typo tolerance (optional v1.1 / `>= 4` chars):** Bounded edit distance `<= 1` (Damerau-Levenshtein) ONLY when exact prefix and token-prefix matches yield fewer than `3` results, preventing noisy false positives.

### 3.4 Ranking & Deduplication

Candidates matching the query are deduplicated by plural-folded normalized key (§3.1) (`Personal` wins over `Catalog` when both share the same key, keeping the user's exact capitalization/phrasing).

Suggestions are sorted deterministically by descending score across these tiers:

| Priority | Match Tier                                        | Boosts / Tie-Breakers                                                                                                 |
| -------- | ------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------- |
| 1        | Personal history — exact phrase prefix match      | +ItemType match, +active `EntrySlot` match, log-scaled frequency, recency decay (30d / 90d), shorter name             |
| 2        | Personal history — multi-token / word-start match | +ItemType match, +active `EntrySlot` match, frequency, recency, shorter name                                          |
| 3        | Bundled catalog — exact phrase prefix match       | +ItemType match, +`typicalSlots` match, +`isIngredient` boost on Shopping List, `popularityTier`, shorter plain name  |
| 4        | Bundled catalog — word-start or alias match       | +ItemType match, +`typicalSlots` match, `popularityTier`, first-word starts with first query stem, shorter plain name |

- **Plainer/shorter-form tie-breaking:** Within a tier, shorter canonical names rank ahead of longer variants (e.g., `"Banana"` before `"Banana bread"`, `"Greek yogurt"` before `"Greek yogurt parfait"`) so the simplest form surfaces first.

- **ItemType filtering:**
  - When a surface has an explicit `ItemType` context (`FOOD` vs `DRINK` on `EditorScreen` or `PlanMealScreen`, or `itemTypeFilter` on `GoalEditorScreen`), matching-type suggestions are strongly preferred:
    - Exact-type matches ALWAYS rank ahead of cross-type matches.
    - If `>= 3` matching-type results exist, cross-type catalog items are omitted so typing `"wa"` in a `DRINK` field suggests `"Water"` / `"Warm milk"`, not `"Waffles"`.
    - Cross-type personal history or exact-prefix catalog items MAY still appear at the bottom if the user typed an unambiguous cross-type item (e.g., typing `"coffee"` while the food tab is selected), and tapping a cross-type suggestion updates the item's text without surprising silent mutations—or offers a subtle type badge (`Drink` / `Food`) so the user sees what will be inserted.
- **Maximum suggestions shown:** Capped at **`5`** rows in dropdowns / inline panels (and `6` chips for empty-input recents) so the suggestion list fits cleanly above the soft keyboard on compact screens (`320×640` / `ci36`).

---

## 4. User Interface & Surface Integrations

### 4.1 Item Editor (`EditorScreen`)

```text
+--------------------------------------------------+
| <-  Log food                            [Save]   |
|--------------------------------------------------|
|  [ Food* | Drink ]                               |
|  ┌────────────────────────────────────────────┐  |
|  │ What did you eat?                          │  |
|  │ gr yog|                                    │  |  <- IncognitoTextInput
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ [history] Greek yogurt with berries        │  |  <- Personal history
|  │ [catalog] Greek yogurt                     │  |  <- Bundled catalog
|  │ [catalog] Granola and yogurt               │  |
|  └────────────────────────────────────────────┘  |
|  Origin (optional): [Home made] [Pre-made] ...   |
+--------------------------------------------------+
```

- **Inline non-modal suggestion card:** Renders directly below the focused item's `OutlinedTextField` inside the existing scrollable column (rather than a focus-stealing popup window), keeping the keyboard open and `WindowInsets.ime` scrolling smooth.
- **Selection behavior:**
  - Tapping a suggestion inserts the completed text (or replaces the active trailing clause for compound entries), places the cursor at the end, and dismisses the suggestion list until the user types again.
  - Selecting a suggestion NEVER auto-saves the entry and NEVER overwrites an explicit `Origin` tag.
  - If the user taps a suggestion whose `ItemType` matches, `ItemType` stays unchanged; if cross-type and the item description was previously empty/single-clause, it MAY update `ItemType` to match the selected suggestion (matching `PlanMealScreen`'s existing `RecentMealSuggestion` behavior).
- **Dismissal:** Suggestions hide automatically when the field loses focus, when the query exactly matches the sole suggestion, or when the user taps outside / scrolls away.

### 4.2 Meal Planner (`PlanMealScreen`)

- Uses the exact same `FoodAutocompletePanel` below each planned item's `OutlinedTextField`.
- Complements the existing `RecentSuggestionsSection` chips (shown when the active field is empty) with live type-ahead suggestions once the user begins typing.
- Boosts catalog items whose `typicalSlots` match the currently selected planned `EntrySlot` (e.g., `Breakfast` boosts `"Oatmeal"`, `"Scrambled eggs"`, `"Granola"`).

### 4.3 Shopping List Manual Add (`ShoppingListScreen`)

- The bottom `"Add item for this trip…"` `IncognitoTextInput` displays a compact horizontal suggestion strip or anchored list **above** the bottom input bar when typing (`>= 2` chars).
- Boosts catalog items with `isIngredient == true` (e.g., `"Greek yogurt"`, `"Spinach"`, `"Olive oil"`) over composed restaurant dishes.
- **Bonus deterministic categorization synergy:** [`ShoppingCategoryClassifier`](../apps/android/app/src/main/java/fyi/morsel/data/shopping/ShoppingCategoryClassifier.kt) MAY consult the bundled catalog's `shoppingCategory` for exact normalized matches before falling back to its keyword rules, improving grocery-aisle accuracy for both planned-meal items and manual items.

### 4.4 SMART Goal Keyword Input (`GoalEditorScreen`)

- When `GoalCategory == KEYWORD_FREQUENCY`, the `"Keyword to match"` `IncognitoTextInput` offers concise autocomplete suggestions from personal history and bundled catalog filtered by `uiState.itemTypeFilter` (`All` / `Food` / `Drinks`).
- Selecting a suggestion fills `keyword` (clamped to `GoalRepository.MAX_KEYWORD_LENGTH`) and refreshes the live 28-day baseline immediately.

### 4.5 Settings Toggle (`SettingsScreen`)

- [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) MAY expose a lightweight **Food suggestions** preference (or sub-setting) with a simple boolean toggle:
  - **Built-in food suggestions** (`ON` by default): enables/disables the bundled offline catalog while personal history suggestions remain available (or a single `"Autocomplete suggestions"` toggle controlling both).
- Stored as a single non-sensitive boolean in dedicated `SharedPreferences` (e.g., `morsel_autocomplete_prefs`, strictly cleared on `EncryptedStorage.reset()`), containing ZERO food text or user history.

---

## 5. Privacy, Encryption & Performance Guarantees

1. **Zero plaintext personal data outside `morsel.db`:**
   - Personal history queries run directly against SQLCipher-encrypted `morsel.db`.
   - Active autocomplete query text and suggestion lists live strictly in ViewModel in-memory `StateFlow`s—NEVER written to `SavedStateHandle`, `SharedPreferences`, disk caches, or `Log.*` calls.
2. **Keyboard privacy preserved:** Every text field wired to autocomplete MUST remain wrapped in [`IncognitoTextInput`](../apps/android/app/src/main/java/fyi/morsel/ui/common/IncognitoTextInput.kt) (`IME_FLAG_NO_PERSONALIZED_LEARNING` + autofill disabled) so the OS keyboard never learns private eating habits.
3. **Fail-closed when encrypted storage is locked:** If encrypted storage is unavailable or locked, `PersonalFoodHistorySource` returns an empty list without buffering or throwing; autocomplete continues seamlessly from the non-PII bundled catalog (or hides gracefully).
4. **StrictMode & frame-budget compliance:**
   - Catalog asset loading and token matching run on `Dispatchers.Default`; SQLCipher history queries run on `Dispatchers.IO`.
   - Keystroke queries are debounced (`75 ms`) and cancelled via `flatMapLatest`, completing in `< 15 ms` on mid-range Android 14+ devices with zero main-thread disk I/O.
5. **No telemetry bloat:** Autocomplete keystrokes and selected food names MUST NEVER be recorded in `signal_events`.

---

## 6. Accessibility

- Every suggestion row MUST have a minimum touch target height of **`48.dp`**, WCAG AA text contrast, and clear visual + semantic separation between rows.
- Each suggestion row MUST expose a complete TalkBack `contentDescription` naming the item and its source (e.g., `"Greek yogurt, from your history"` vs. `"Greek yogurt, built-in food suggestion"`), never relying on icon color alone.
- When suggestions appear or update for a query, the container MUST provide non-intrusive polite accessibility announcements (or semantic state) without interrupting active typing on every keystroke.
- Suggestions MUST remain fully usable with large font scales (`200%`), compact viewports (`320×640`), TalkBack linear navigation, and hardware keyboards (`Tab` / `ArrowDown` / `Enter`).
- Every integrated screen (`EditorScreen`, `PlanMealScreen`, `ShoppingListScreen`, `GoalEditorScreen`) MUST pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`).

---

## 7. Phased Implementation Plan

1. **Phase 1 — Curated Catalog Asset & Pure-Kotlin Engine:**
   - Create version-controlled catalog asset (`app/src/main/assets/food_catalog_v1.tsv`), `FoodCatalogModels`, `BundledAssetFoodCatalogSource`, and pure-Kotlin `FoodAutocompleteEngine` (normalization, active-clause extraction, prefix/token/alias matching, ranking, deduplication).
   - Add `FoodCatalogIntegrityTest` and `FoodAutocompleteEngineTest`.
2. **Phase 2 — Personal Encrypted History Source & Repository:**
   - Add bounded aggregate query in `EntryDao` / `FoodHistoryDao` combining `items` and `planned_entry_items` inside encrypted `morsel.db`.
   - Create `FoodAutocompleteRepository` (blending `PersonalFoodHistorySource` + `BundledFoodCatalogSource` with in-memory invalidation on DB changes) and wire it into `AppContainer` / `AppDependencies`.
3. **Phase 3 — Shared UI Component & Screen Integrations:**
   - Build reusable M3 `FoodAutocompletePanel` (inline non-focus-stealing suggestion rows with `48.dp` targets and TalkBack semantics).
   - Wire into `EditorViewModel`/`EditorScreen`, `PlanMealViewModel`/`PlanMealScreen`, `ShoppingListViewModel`/`ShoppingListScreen` (plus `ShoppingCategoryClassifier` catalog lookup), and `GoalEditorViewModel`/`GoalEditorScreen`.
4. **Phase 4 — Settings Toggle & Full Verification:**
   - Add optional non-PII autocomplete preference toggle in `SettingsScreen` + reset cleanup in `AppContainer.storage.wipe`.
   - Run JVM tests, ATF-enabled Compose UI tests on `ci36`, `EncryptedStorageAndroidTest`, and full CI checks.

---

## 8. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `FoodCatalogIntegrityTest`: parses the real bundled asset and verifies schema validity, unique IDs, unique normalized names per `ItemType`, valid enums, zero nutrition/calorie strings, file size budget (`<= 300 KB` raw), and minimum catalog coverage (`>= 1,500` items across both `FOOD` and `DRINK` and all `ShoppingCategory` aisles).
   - `FoodAutocompleteEngineTest`:
     - Verifies normalization and diacritic folding (`"jalap"` → `"Jalapeño"`, `"cafe"` → `"Café au lait"`).
     - Verifies plural stemming and dedup keys (`"bananas"` ↔ `"Banana"`, `"berries"` ↔ `"Berry"`, false plurals `"hummus"` / `"couscous"` untouched, and `"Blueberries"` + `"Blueberry"` deduplicated).
     - Verifies multi-token matching (`"gr yog"` → `"Greek yogurt"`) and alias matching (`"oj"` → `"Orange juice"`).
     - Verifies active-clause and leading-quantity extraction/replacement (`"Granola, frozen bl"` → `"Granola, frozen blueberries"`, `"2 medium ban"` → `"2 medium bananas"`).
     - Verifies ranking order (Personal history > Bundled catalog, exact prefix > token match, shorter plain name tie-breaking, `ItemType` and `EntrySlot` boosts, `isIngredient` boost on Shopping List, and deduplication keeping personal casing).
     - Verifies empty-query behavior (personal recents only on logging/planning surfaces; empty on shopping/goal surfaces) and cancellation-safe fallback when catalog lookup fails.
   - `FoodAutocompleteRepositoryTest` & ViewModel tests: verifies debounced search, cancellation on rapid typing, preference toggle disabling catalog suggestions, and zero silent mutation of `Origin`.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `FoodAutocompleteUiTest` (with `composeRule.enableAccessibilityChecks()`):
     - Typing in `EditorScreen` shows bundled catalog suggestions, tapping fills the field without saving, and saving promotes that item into Personal history on the next entry.
     - Verifies active-clause replacement for comma-separated meals (`"Oatmeal, blueb"` → `"Oatmeal, blueberries"`).
     - Verifies autocomplete in `PlanMealScreen`, `ShoppingListScreen` manual add, and `GoalEditorScreen` keyword field.
   - `EncryptedStorageAndroidTest`: verifies that deleting a logged entry or calling `EncryptedStorage.reset()` immediately removes its text from personal autocomplete, and verifies zero personal food strings leak into `shared_prefs/` or files outside `morsel.db`.
3. **Static & privacy verification:**
   - `npm run format:check`, `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
