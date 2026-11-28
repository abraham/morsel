# Meals Page & Saved Meals Specification

## 1. Purpose, Scope, and Principles

This specification defines the **Meals** primary destination (`MealsRoute` / `MealsScreen`) and **Saved Meals** (`saved_meals`) for **Morsel** (`fyi.morsel`).

The Meals page aggregates the food items the user has logged—sorted by frequency—and lets the user **favorite** or **name** recurring meals so they surface effortlessly when **logging** and **planning**.

It preserves every encryption, privacy, UI, navigation, autocomplete, balance, planning, and sync invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`ui-style.md`](./ui-style.md), [`routing.md`](./routing.md), [`food-autocomplete.md`](./food-autocomplete.md), [`item-logging.md`](./item-logging.md), [`meal-planning.md`](./meal-planning.md), [`plan-next-week.md`](./plan-next-week.md), [`device-sync.md`](./device-sync.md), and [`glossary.md`](./glossary.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Derived from real eating history, zero setup required:** The Meals page is useful immediately as soon as the user has logged food items—no manual recipe entry or upfront curation needed.
2. **One-tap favoriting, optional naming:** Starring a frequent food item takes one tap with no dialog. Giving it a short memorable name (e.g., `"Salmon bowl"` for `"Grilled salmon, brown rice, and steamed broccoli"`) is optional and editable anytime.
3. **Full descriptions preserved for accuracy:** Selecting a named meal when logging or planning inserts its full underlying **description** so Healthy Eating Plate balance, Shopping List aisles, Signals, and Goals stay accurate, while UI chips and suggestions highlight the short **name**.
4. **Non-destructive snapshots:** Naming, editing, unfavoriting, or deleting a saved meal MUST NEVER mutate historical `LogEntry` or `PlannedEntry` records.
5. **Privacy & offline-first by construction:** All saved meal metadata lives in SQLCipher-encrypted `morsel.db`, all search and naming inputs use `IncognitoTextInput`, and navigation arguments NEVER carry plaintext meal names or descriptions.

---

## 2. Home Navigation & Routing

### 2.1 Primary Floating Toolbar (`MorselFloatingToolbar`)

Add **Meals** as a primary top-level tab in [`MorselFloatingToolbar`](../apps/android/app/src/main/java/fyi/morsel/ui/common/MorselFloatingToolbar.kt):

| Order | Tab Enum                     | Label      | Route               | Notes                                      |
| ----- | ---------------------------- | ---------- | ------------------- | ------------------------------------------ |
| 1     | `MorselFloatingTab.LOG`      | `Log`      | `LogRoute`          | Start destination (post-onboarding)        |
| 2     | `MorselFloatingTab.MEALS`    | `Meals`    | `MealsRoute`        | Frequency-ranked foods + favorites & names |
| 3     | `MorselFloatingTab.SHOPPING` | `Shopping` | `ShoppingListRoute` | Existing shopping list tab with item badge |

- **Compact-width & accessibility constraint:** On `LogScreen`, `MorselFloatingToolbar` sits alongside `LogFabMenu`. All three tabs MUST maintain `>= 48.dp × 48.dp` touch targets and MUST NOT overlap the FAB or clip labels on `320×640` screens or at `200%` font scale (tighten horizontal tab padding and collapse unselected tab labels to icon-only with full `contentDescription` when available width is constrained).

### 2.2 Route & Back-Stack Semantics

Add `@Serializable data object MealsRoute` to [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt):

- Switching between `LogRoute`, `MealsRoute`, and `ShoppingListRoute` MUST use `popUpTo<LogRoute> { inclusive = false }` with `launchSingleTop = true` (and tapping `Log` pops back to `LogRoute`), so Android **Back** from `MealsRoute` returns directly to `LogRoute`.
- [`ReminderDestinationResolver`](../apps/android/app/src/main/java/fyi/morsel/navigation/ReminderDestinationResolver.kt) MUST treat `MealsRoute` as an interruptible home surface (same as `LogRoute` and `ShoppingListRoute`) so meal reminder notifications open cleanly into logging.
- Quick-logging or quick-planning a meal from `MealsScreen` MUST pass only an opaque `savedMealId: Long?` on `EditorRoute` / `PlanMealRoute` (or hand off via in-memory `LogHandoffViewModel`)—NEVER raw meal text in route parameters or `SavedStateHandle`.

---

## 3. Meals Page Experience (`MealsScreen`)

### 3.1 Aggregation, Filtering & Sorting

- **Source data:** Aggregates all non-blank logged `FOOD` items from `items` joined with `entries` (excluding `ItemType.DRINK` so recurring water/coffee logs do not crowd out meals), grouped by canonical key `TextNormalizer.dedupKey(description)` (folding case, whitespace, and diacritics).
- **Representative description:** For each grouped key with multiple casings/spellings, pick the most recently logged trimmed description as its default display description.
- **Merging saved metadata:** Left-join aggregated logged items with `saved_meals` on `normalizedKey`. Saved meals whose `useCount == 0` (e.g., created manually, synced before history arrives, or whose old log entries were deleted) MUST still appear in `All` (when favorited/named) and in `Favorites` / `Named`.
- **Filter bar:** Connected M3 `ToggleButton` group (per [`ui-style.md`](./ui-style.md)):
  - **`All`** (default): Shows an optional **Favorites** section at the top (when `>= 1` favorite exists), followed by **Most logged** containing all remaining logged food items (including non-favorited named meals).
  - **`Favorites`**: Only meals with `isFavorite == true`.
  - **`Named`**: Only meals with a non-blank custom `name`.
- **Search:** Top-bar search action (or collapsible search field wrapped in `IncognitoTextInput`) filters offline against both `name` and `description` via `TextNormalizer`, displaying a single flat result list while active.
- **Sort order (within every section and filtered view):**
  1. `useCount` descending (most frequently logged first)
  2. `lastUsedAt` descending (most recently logged tie-breaker)
  3. Display title ascending (case-insensitive)

### 3.2 Meal Row Layout & Interactions

Each item renders in a tonal card (`surfaceContainerLow`, `20.dp` rounded corners, zero drop shadow) centered within `MaxContentWidth = 600.dp`:

- **Title:** Custom `name` when present; otherwise the representative `description`.
- **Subtitle (when named and `name != description`):** The underlying `description` (up to 2 lines, ellipsized).
- **Metadata line:** Frequency badge (`×12`, tabular numerals `tnum`), recency caption (`Last logged 2 days ago` via `DateTimeFormatting`), optional default slot pill (e.g., `Lunch`), and optional `MiniPlateIndicator` when Meal Balance is enabled.
- **Trailing 1-tap Favorite toggle:** Star `IconButton` (`>= 48.dp`, filled primary star when favorited, outlined variant when not).
  - Favoriting an unsaved logged item immediately creates a `saved_meals` row (`isFavorite = true`, `name = null`).
  - Unfavoriting a **named** meal sets `isFavorite = false` and keeps the name.
  - Unfavoriting an **unnamed** meal deletes its `saved_meals` row (historical log entries remain untouched) and shows a brief **Undo** snackbar.
- **Tapping a card** opens **`SavedMealSheet`** (modal bottom sheet) with:
  - Primary quick actions: **Log now** (opens `EditorRoute` prefilled with the meal's description, optional default slot/preparation) and **Plan meal** (opens `PlanMealRoute` prefilled with the meal's description and optional default slot).
  - Editable fields (all text fields wrapped in `IncognitoTextInput`):
    - **Name** (optional short label, max 80 chars, e.g., `"Salmon bowl"`).
    - **Food description** (prefilled from the representative description; editable for saved meals without altering past log entries).
    - **Favorite** toggle.
    - **Default meal slot** (optional `EntrySlot` chips: `Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`; defaults to the item's most-logged slot when first saving if unset).
    - **Default preparation** (optional `Preparation` chips: `Homemade`, `Pre-made`, `Takeout`, `Dining out`).
  - **Save** button and (for existing saved meals) **Remove saved meal** action (removes name/favorite metadata only; never deletes logged history).

### 3.3 Empty States

- **No logged food items yet:** Calm tonal empty card explaining that foods logged in Morsel will appear here sorted by frequency, with a primary **Log food** CTA.
- **Empty filter or search:** Concise message (e.g., `"No favorite meals yet"` / `"No meals match your search"`) with a one-tap **Show all** or **Clear search** action.

---

## 4. Surfacing Named & Favorited Meals in Logging & Planning

Named and favorited meals MUST surface proactively—without extra navigation—across every logging and planning entry point:

### 4.1 Logging (`EditorScreen`)

- **Quick-pick chip strip:** When creating a new food entry or an empty food item row (hidden once the user starts typing or when editing an existing entry), display a horizontal `LazyRow` of up to **8** quick-pick chips for **Favorited** and **Named** meals:
  - Ranked by: `isFavorite` → matches current `EntrySlot` (if selected) → `useCount` descending → `lastUsedAt` descending.
  - Chip label shows a leading star icon (if favorited) + `name` (or truncated `description` if unnamed).
  - Tapping a chip fills the active item's `description` with the meal's full description, sets `itemType = ItemType.FOOD`, applies `defaultPreparation` if the item's preparation is unset, applies `defaultSlot` if the entry's slot is unset, and triggers live Meal Balance highlighting.
- **Inline autocomplete ([`FoodAutocompleteEngine`](../apps/android/app/src/main/java/fyi/morsel/data/autocomplete/FoodAutocompleteEngine.kt)):**
  - Receives `savedMeals: List<SavedMeal>` alongside `personalHistory`.
  - Matches user queries against **both** `savedMeal.name` and `savedMeal.description` using `TextNormalizer`.
  - Applies a dedicated ranking boost above plain personal history (`BOOST_FAVORITE_MEAL` > `BOOST_NAMED_MEAL`, plus existing `BOOST_SLOT_MATCH`).
  - Renders saved matches with the `name` as primary text (with a subtle star indicator when favorited) and `description` as supporting text; tapping inserts the full `description`.
  - Focusing an empty food field surfaces top favorited/named meals first (prioritizing the current slot).

### 4.2 Single-Meal Planning (`PlanMealScreen`)

- Upgrade the existing `RecentMealSuggestion` quick-pick row into a unified **Saved & recent meals** horizontal strip:
  - Order: **Favorites** → **Named meals** → **Recent logged/planned meals** (deduplicated by `TextNormalizer.dedupKey`, boosted when matching the currently selected `EntrySlot`, capped at 10 chips).
  - Tapping a saved meal chip fills the current (or first empty) item with the meal's full `description` and `ItemType.FOOD` (and applies `defaultSlot` if the user has not manually changed the slot).
- Inline `FoodAutocompletePanel` in `PlanMealScreen` inherits the name-matching and favorite-boosting behavior from Section 4.1.

### 4.3 Weekly Planning (`PlanNextWeekScreen` / `EditWeekSlotSheet`)

- Inside [`EditWeekSlotSheet`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/EditWeekSlotSheet.kt), the quick-pick suggestion strip MUST prioritize **Favorites** and **Named** meals—boosting meals whose `defaultSlot` (or historical frequent slot) matches the slot being edited (e.g., `Breakfast` favorites when editing Wednesday Breakfast)—followed by recent meals.
- Inline autocomplete in `EditWeekSlotSheet` uses the same enhanced `FoodAutocompleteEngine`.

---

## 5. Data Model, Storage & Sync

### 5.1 Encrypted Room Schema (`morsel.db` v9 → v10)

Add `saved_meals` (`SavedMealEntity`) to [`MorselDatabase`](../apps/android/app/src/main/java/fyi/morsel/data/db/MorselDatabase.kt):

| Column                | SQLite Type | Constraints / Notes                                                      |
| --------------------- | ----------- | ------------------------------------------------------------------------ |
| `id`                  | `INTEGER`   | Primary key, auto-generated                                              |
| `uuid`                | `TEXT`      | Unique UUIDv4 (opaque identifier for sync and cross-screen references)   |
| `normalized_key`      | `TEXT`      | Unique index; `TextNormalizer.dedupKey(description)` for history linking |
| `name`                | `TEXT`      | Nullable trimmed custom label (max 80 chars)                             |
| `description`         | `TEXT`      | Non-blank trimmed canonical food description                             |
| `is_favorite`         | `INTEGER`   | Boolean (`0` / `1`), default `0`                                         |
| `default_slot`        | `TEXT`      | Nullable `EntrySlot` enum name (`@Keep`)                                 |
| `default_preparation` | `TEXT`      | Nullable `Preparation` enum name (`@Keep`)                               |
| `created_at`          | `INTEGER`   | Epoch milliseconds                                                       |
| `updated_at`          | `INTEGER`   | Epoch milliseconds                                                       |

- **Row invariant:** A row exists in `saved_meals` ONLY when `is_favorite == 1` OR `name != null`. Clearing both removes the row cleanly.
- **Database lifecycle:** Wire `SavedMealDao` and `SavedMealRepository` inside [`DatabaseGraphFactory.kt`](../apps/android/app/src/main/java/fyi/morsel/DatabaseGraphFactory.kt) so `EncryptedStorage.reset()` wipes and recreates them cleanly.
- **Migration:** Increment `MorselDatabase` version to `10`, add `MIGRATION_9_10` to [`MorselDatabaseMigrations.kt`](../apps/android/app/src/main/java/fyi/morsel/data/db/MorselDatabaseMigrations.kt), export `10.json`, and cover it in `MorselDatabaseMigrationTest`.

### 5.2 Frequency Aggregation Query

Extend [`FoodHistoryDao`](../apps/android/app/src/main/java/fyi/morsel/data/db/FoodHistoryDao.kt) (or add `MealFrequencyDao`) with a reactive query over `items` + `entries` (`WHERE i.type = 'FOOD' AND TRIM(i.description) != ''`) returning descriptions, timestamps, and slots for grouping in pure Kotlin via `TextNormalizer.dedupKey` (ensuring diacritic/punctuation/plural normalization matches `FoodAutocompleteEngine` exactly, rather than relying only on SQLite `LOWER(TRIM(...))`).

### 5.3 End-to-End Encrypted Device Sync

When Device Sync ([`device-sync.md`](./device-sync.md)) is enabled:

- Add a `SAVED_MEAL` sync record group keyed by `uuid` with last-writer-wins (HLC) resolution, following the same pattern as `SAVED_PLACE` (`name`, `description`, `normalizedKey`, `isFavorite`, `defaultSlot`, `defaultPreparation`, `createdAt`, `updatedAt`, tombstone on removal).
- On `normalized_key` conflict between two different UUIDs created offline on separate devices, deterministically merge or keep the higher-HLC record while preserving `isFavorite = a.isFavorite || b.isFavorite`.
- Frequency counts are NOT synced separately; every device derives them locally from synced `entries` and `items`.

---

## 6. Verification & Testing

- **JVM unit tests (`apps/android/app/src/test/`):**
  - Frequency aggregation, `TextNormalizer.dedupKey` grouping, most-recent casing selection, sort order, and merging with `saved_meals` (including zero-count saved meals and cleanup when unfavoriting an unnamed meal).
  - `FoodAutocompleteEngine`: matching by custom `name` vs. `description`, favorite/named ranking boosts, slot-aware empty-query ordering, and inserting full `description`.
  - `MealsViewModel`: filter toggles (`All`, `Favorites`, `Named`), search, 1-tap star toggle with undo, rename/edit sheet save, and opaque-ID quick log/plan handoffs.
  - `SAVED_MEAL` sync payload encoding, decoding, conflict handling, and tombstone behavior.
- **Instrumented & Compose UI tests (`apps/android/app/src/androidTest/`):**
  - `MorselDatabaseMigrationTest` verifying `9 -> 10` schema and index creation.
  - `MealsScreenTest` with `composeRule.enableAccessibilityChecks()` covering frequency display, favoriting, naming, filtering, and empty states.
  - `MorselFloatingToolbar` layout test verifying all 3 tabs (`Log`, `Meals`, `Shopping`) + `LogFabMenu` render without overlap or accessibility violations on `320×640` at `200%` font scale.
  - Quick-pick surfacing tests in `EditorScreenTest`, `PlanMealScreen`, and `EditWeekSlotSheet`.
