# Shopping List Specification

## 1. Purpose, Scope, and Principles

This specification defines the **Shopping List** feature for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Shopping List turns the user's upcoming **planned meals** ([`meal-planning.md`](./meal-planning.md)) into an organized, checkable grocery list—grouping ingredients by store section, combining duplicate items across multi-day plans, and letting the user check items off while shopping. The list is intentionally **ephemeral** (a short-lived working checklist rather than a long-term record), while persisting reliably across app closes, process death, and device restarts until cleared or expired.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, meal-planning, and on-device AI invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`meal-planning.md`](./meal-planning.md), [`on-device-ai.md`](./on-device-ai.md), and [`signals.md`](./signals.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Derived from upcoming plans, never affecting food logs:** Shopping List reads upcoming `PlannedEntry` rows (`status == PLANNED`, `plannedDate >= today`) and NEVER creates, modifies, or logs `entries`, `items`, or `planned_entries`. Checking off a grocery item means it is in the basket, not eaten.
2. **Short-lived working state that survives app closes:** Morsel maintains a **single active shopping list**—no multi-list folders, history archive, or price/pantry tracking. The active list MUST survive closing or killing the app and rebooting the phone, and MUST automatically expire and wipe itself after inactivity so stale lists never linger long term.
3. **Encrypted at rest, zero plaintext leakage:** Even though the shopping list is temporary, grocery items reveal what the user plans to eat and MUST be stored exclusively inside the SQLCipher-encrypted database (`databases/morsel.db`). Shopping list text MUST NEVER be stored in `SharedPreferences`, plain cache files, or `SavedStateHandle`.
4. **Always works offline; optionally enhanced with on-device Gemma AI:** Deterministic local splitting, deduplication, and grocery-aisle categorization MUST work immediately on every device with zero network access. When the user's device has on-device Gemma installed and ready, they MAY run `"Organize with Gemma"` locally to decompose composite meal names (e.g., `"Chicken Caesar salad"` → lettuce, chicken, parmesan, dressing) and merge synonyms.
5. **Non-destructive updates:** Regenerating or updating the list after planned meals change MUST preserve checked states on matching items and keep any quick manual items the user added for the trip.
6. **Zero unused telemetry & zero new permissions:** Shopping List MUST NOT require any Android permission, MUST NOT perform network requests, and MUST NOT emit hidden `signal_events` telemetry.

---

## 2. Navigation & User Interface

### 2.1 Entry Points (`LogScreen` & Floating Toolbar)

1. **Floating Toolbar (`MorselFloatingToolbar`):** Both [`LogScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/log/LogScreen.kt) and `ShoppingListScreen` display a Material 3 Expressive `HorizontalFloatingToolbar` with two primary items:
   - **Log** — active on `LogScreen`; tapping from `ShoppingListScreen` returns to `LogRoute`.
   - **Shopping** — navigates to `ShoppingListRoute` (`launchSingleTop = true`) and displays a compact unchecked-item count badge whenever an active shopping list has unchecked items (e.g., `"Shopping, 8 items left"` for TalkBack), giving 1-tap return mid-shop after closing and reopening the app.
2. **FAB Menu stays focused on logging & planning:** `LogScreen`'s `FloatingActionButtonMenu` stays dedicated to **Plan meal**, **Log drink**, and **Log food** (positioned next to the floating toolbar, which hides while the FAB menu is expanded).

### 2.2 Shopping List Screen (`ShoppingListScreen`)

```text
+--------------------------------------------------+
| <-  Shopping list             [spark] [refresh] ⋮|
|--------------------------------------------------|
|  From 9 planned meals · Nov 22 – Nov 28          |
|  [ Your planned meals changed · Update list ]    |  <- Shown only when plans drifted
|--------------------------------------------------|
|  PRODUCE                                         |
|  [ ] Frozen blueberries                     ×7   |
|  [ ] Broccoli                               ×3   |
|  [ ] Asparagus                                   |
|                                                  |
|  DAIRY & EGGS                                    |
|  [ ] Greek yogurt                           ×7   |
|                                                  |
|  MEAT & SEAFOOD                                  |
|  [ ] Chicken                                ×3   |
|  [ ] Salmon                                      |
|                                                  |
|  BAKERY & GRAINS                                 |
|  [ ] Granola                                ×7   |
|  [ ] Rice                                   ×3   |
|                                                  |
|  BEVERAGES                                       |
|  [ ] Black coffee                           ×7   |
|--------------------------------------------------|
|  ▾ Checked (2)                         Clear     |  <- Collapsible section
|  [✓] Olive oil                                   |
|  [✓] Paper towels                                |
|--------------------------------------------------|
|  [ + Add item for this trip…              ] [+]  |  <- IncognitoTextInput
+--------------------------------------------------+
```

#### Top App Bar Actions

- **Back navigation (`48.dp × 48.dp`):** Returns to `LogScreen`.
- **Organize with Gemma (`[spark]`):** Shown only when `ShoppingListAiOrganizer.isAvailable()` is `true` and upcoming planned meals exist. Runs on-device Gemma organization over current upcoming planned meals with a cancellable inline progress indicator.
- **Update / Regenerate (`[refresh]`):** Rebuilds/merges the list from current upcoming planned meals (shown when upcoming planned meals exist).
- **Overflow menu (`⋮`):**
  - **Clear checked** (enabled when `checkedCount > 0`) — removes only checked items immediately with an Undo snackbar (`"Cleared N checked items · Undo"`).
  - **Clear list** (enabled when `totalCount > 0`) — prompts a confirmation dialog `"Clear shopping list?"` when unchecked items remain, or clears immediately if all items are already checked.

#### Screen States

1. **No active list and no upcoming planned meals:**
   - Displays a calm empty state explaining that the shopping list builds automatically from upcoming planned meals, with a primary button `"Plan a meal"` navigating to `PlanMealRoute` (plus the bottom manual-add field remains usable if the user just wants a quick throwaway list).
2. **No active list yet, upcoming planned meals exist (first open):**
   - Automatically generates and persists the deterministic shopping list off the main thread (`Dispatchers.Default` for organization, `Dispatchers.IO` for Room write) so the user lands directly on an organized, checkable list without an extra setup step.
3. **Active list exists, planned meals changed since generation:**
   - Displays the existing list immediately (never blocking or unexpectedly reshuffling mid-aisle) with a compact top banner: `"Your planned meals changed"` + `"Update"` action button.
4. **All items checked off:**
   - Displays a calm completion card above the collapsible `"Checked (N)"` section (`"Everything checked off"`) with a prominent `"Clear list"` button so finished lists are easy to dismiss cleanly.

#### Item Interactions

- **Check / Uncheck:** Tapping anywhere on an item row (`>= 48.dp` height) toggles `isChecked` and persists immediately to `morsel.db`. Checked items move smoothly into the collapsible `"Checked (N)"` section at the bottom with strikethrough text and muted emphasis (never relying on color alone).
- **Occurrence badge (`×N`):** Generated items referenced by `2` or more planned meals display a compact `"×N"` count badge (e.g., `×7` for 7 breakfasts of granola). Single-occurrence and manual items omit the badge to reduce noise.
- **Quick manual add:** Bottom bar with `IncognitoTextInput` (`ImeAction.Done`) + Add button (`48.dp × 48.dp`) lets users add one-off trip items (`isManual = true`, auto-categorized deterministically, `mealCount = 0`).
- **Remove single item:** Swipe end-to-start (plus TalkBack custom action) deletes an individual item with an `"Item removed · Undo"` snackbar.

---

## 3. Organization Engine

### 3.1 Input Scope (`PlannedEntry` Selection)

The shopping list organizer considers all `PlannedEntry` rows where:

- `status == PlannedEntryStatus.PLANNED`, AND
- `plannedDate >= today` (in the device's current `ZoneId`).

Past unresolved plans (`plannedDate < today`), `LOGGED` plans, and `SKIPPED` plans MUST be excluded.

### 3.2 Categories (`ShoppingCategory`)

Every shopping list item belongs to one canonical `@Keep` enum stored by stable string name (never ordinal), ordered in standard grocery-store walk order:

| Enum Name           | Display Label     | Examples                                         |
| ------------------- | ----------------- | ------------------------------------------------ |
| `PRODUCE`           | `Produce`         | Berries, apples, spinach, broccoli, asparagus    |
| `BAKERY_AND_GRAINS` | `Bakery & grains` | Granola, bread, oats, rice, pasta, tortillas     |
| `MEAT_AND_SEAFOOD`  | `Meat & seafood`  | Chicken, salmon, turkey, ground beef, tofu       |
| `DAIRY_AND_EGGS`    | `Dairy & eggs`    | Greek yogurt, milk, cheese, butter, eggs         |
| `FROZEN`            | `Frozen`          | Frozen blueberries, frozen peas, ice cream       |
| `PANTRY`            | `Pantry`          | Olive oil, peanut butter, beans, salsa, nuts     |
| `BEVERAGES`         | `Beverages`       | Black coffee, tea, oat milk, sparkling water     |
| `OTHER`             | `Other`           | Uncategorized items or manual non-food reminders |

### 3.3 Deterministic Local Organizer (`ShoppingListOrganizer`)

All deterministic parsing, deduplication, and categorization MUST live in a pure-Kotlin module (`fyi.morsel.data.shopping.ShoppingListOrganizer`) with zero Android framework dependencies:

1. **Clause splitting:**
   - Splits each `PlannedEntryItem.description` on `,`, `;`, `\n`, `+`, `&`, and word-bounded `" and "` / `" with "` (while protecting common multi-word compounds such as `"mac and cheese"`, `"peanut butter and jelly"`, `"chips and salsa"`, `"bread and butter"`, `"half and half"`).
   - Trims whitespace, strips leading bullet markers (`-`, `*`, `•`) and leading articles (`"a "`, `"an "`, `"some "`).
   - Discards empty fragments; falls back to the trimmed full description if splitting yields no usable tokens.
2. **Normalization & deduplication:**
   - Computes `normalizedName`: lowercase (`Locale.ROOT`), collapsed internal whitespace, stripped trailing punctuation.
   - Groups identical `normalizedName` items across all selected planned meals:
     - Increments `mealCount` once per planned meal (`PlannedEntry`) referencing that item (so the same ingredient appearing twice in one meal counts once for that meal, while appearing across 7 breakfasts yields `mealCount = 7`).
     - Preserves the first-seen clean sentence-cased display label (capitalizing the first character if all lowercase, e.g. `"frozen blueberries"` → `"Frozen blueberries"`).
3. **Category classification:**
   - Applies a deterministic ordered rule table:
     1. Explicit `"frozen ..."` prefix → `FROZEN` (e.g., `"Frozen blueberries"` → `FROZEN`).
     2. Keyword matches across curated word/phrase sets for `PRODUCE`, `DAIRY_AND_EGGS`, `MEAT_AND_SEAFOOD`, `BAKERY_AND_GRAINS`, `PANTRY`, `BEVERAGES`.
     3. Parent `PlannedEntryItem.type == ItemType.DRINK` fallback → `BEVERAGES`.
     4. Default fallback → `OTHER`.
4. **Ordering:**
   - Categories appear in `ShoppingCategory` declaration order (hiding empty categories).
   - Within each category, items sort alphabetically by `normalizedName` (stable, predictable, easy to scan).
5. **Source fingerprint (`sourcePlanFingerprint`):**
   - Computes a deterministic SHA-256 hex digest over the sorted `(plannedEntry.id, plannedEntry.updatedAt.toEpochMilli())` tuples of all active upcoming `PLANNED` entries.
   - Contains zero plaintext meal descriptions; lets the UI detect when planned meals have changed since the list was last generated or updated.

### 3.4 Optional On-Device Gemma AI Organizer (`GemmaShoppingListOrganizer`)

Consistent with [`on-device-ai.md`](./on-device-ai.md) and `GemmaMealPlanParser`:

```kotlin
sealed interface ShoppingListAiResult {
    data class Success(val items: List<OrganizedShoppingItem>) : ShoppingListAiResult
    data object Unavailable : ShoppingListAiResult
    data object Failed : ShoppingListAiResult
}

interface ShoppingListAiOrganizer {
    suspend fun isAvailable(): Boolean
    suspend fun organize(plannedEntries: List<PlannedEntry>): ShoppingListAiResult
}
```

- Shares the existing single-owner `GemmaEngineSession` in `AppContainer` (zero additional model download; runs 100% offline on NPU).
- Sends a compact prompt listing each planned meal's items and occurrence count, instructing Gemma to return strict JSON (`{"items":[{"name":"...","category":"PRODUCE","meal_count":3}]}`) with:
  - Composite meals expanded into practical grocery ingredients when helpful,
  - Duplicates/synonyms merged,
  - `category` restricted to the 8 `ShoppingCategory` names (unknown categories normalize to `OTHER`),
  - `meal_count` clamped to `1..maxPlannedEntries`.
- Uses low temperature (`0.1`) and bounded output tokens (`512`).
- Strict validation: rejects empty/malformed JSON or output with `0` valid items and returns `ShoppingListAiResult.Failed`.
- On `Failed` or `Unavailable`, `ShoppingListViewModel` keeps the existing deterministic list intact and displays a brief non-blocking error message without losing checkmarks.
- In-flight AI organization is cancellable (via Cancel button or navigating away) without blocking UI interaction.

---

## 4. Data Model, Encrypted Schema & Ephemeral Lifecycle

### 4.1 Encrypted Database Schema & Migration (Room v5 → v6)

Added to `MorselDatabase` via an additive, lossless Room migration (`MIGRATION_5_6`) in `MorselDatabaseMigrations.kt`:

#### `shopping_list_state`

Singleton metadata row (`id = 1`) describing the current active list (absent when no active list exists):

| Column                    | SQLite Type | Constraints / Notes                                                    |
| ------------------------- | ----------- | ---------------------------------------------------------------------- |
| `id`                      | `INTEGER`   | `PRIMARY KEY NOT NULL` (always `1`)                                    |
| `source_plan_fingerprint` | `TEXT`      | Nullable SHA-256 hex of source planned entries (zero plaintext)        |
| `source_meal_count`       | `INTEGER`   | `NOT NULL DEFAULT 0` (number of planned meals summarized)              |
| `source_start_date`       | `TEXT`      | Nullable ISO-8601 `YYYY-MM-DD` earliest planned date represented       |
| `source_end_date`         | `TEXT`      | Nullable ISO-8601 `YYYY-MM-DD` latest planned date represented         |
| `organizer_mode`          | `TEXT`      | `NOT NULL DEFAULT 'DETERMINISTIC'` (`'DETERMINISTIC'` or `'GEMMA_AI'`) |
| `generated_at`            | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                          |
| `updated_at`              | `INTEGER`   | `NOT NULL` (UTC epoch millis; refreshed on every check/add/remove)     |

#### `shopping_list_items`

| Column            | SQLite Type | Constraints / Notes                                           |
| ----------------- | ----------- | ------------------------------------------------------------- |
| `id`              | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                          |
| `name`            | `TEXT`      | `NOT NULL` (trimmed display name, `1..200` chars)             |
| `normalized_name` | `TEXT`      | `NOT NULL` (lowercase trimmed deduplication key)              |
| `category`        | `TEXT`      | `NOT NULL DEFAULT 'OTHER'` (`ShoppingCategory` enum name)     |
| `meal_count`      | `INTEGER`   | `NOT NULL DEFAULT 1` (`0` for manual items, `>= 1` generated) |
| `is_checked`      | `INTEGER`   | `NOT NULL DEFAULT 0` (`0` or `1`)                             |
| `is_manual`       | `INTEGER`   | `NOT NULL DEFAULT 0` (`0` = from plans, `1` = user-added)     |
| `position`        | `INTEGER`   | `NOT NULL` (stable order within category)                     |
| `created_at`      | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                 |
| `updated_at`      | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                 |

**Indices:**

- `idx_shopping_list_items_checked_category_pos(is_checked, category, position)`
- `idx_shopping_list_items_normalized_name(normalized_name)`

### 4.2 Merge & Regeneration Semantics (`ShoppingListRepository`)

`ShoppingListRepository` owns all reads, writes, merges, and expiration inside `AppContainer.DatabaseGraph` (so storage resets discard and recreate it atomically with `MorselDatabase`):

1. **Generate / Update from planned meals (single Room transaction):**
   - Reads existing `shopping_list_items`.
   - Builds `previouslyCheckedKeys = existing.filter { it.isChecked }.map { it.normalizedName }.toSet()`.
   - Retains all existing manual items (`isManual == true`, preserving their `isChecked` state) except any manual item whose `normalizedName` now appears in the generated list (avoids duplicates while preserving `isChecked`).
   - Replaces generated items (`isManual == false`) with the newly organized items, setting `isChecked = item.normalizedName in previouslyCheckedKeys`.
   - Upserts `shopping_list_state` with the new `sourcePlanFingerprint`, `sourceMealCount`, date range, `organizerMode`, `generatedAt`, and `updatedAt`.
2. **Toggle checked (`setItemChecked(itemId, checked)`):**
   - Updates `shopping_list_items.is_checked` and `updated_at`, and bumps `shopping_list_state.updated_at` in one transaction so active use refreshes the TTL clock.
3. **Add manual item (`addManualItem(rawName)`):**
   - Validates trimmed non-blank name (`<= 200` chars).
   - If an unchecked item with the same `normalizedName` already exists, returns its ID without duplicating; if a checked item with the same `normalizedName` exists, unchecks it so it returns to the active basket.
   - Otherwise inserts a new `isManual = true` item categorized by `ShoppingListOrganizer.categorize(name)` and creates/updates `shopping_list_state`.
4. **Remove item & Undo (`deleteItem(itemId)` / `restoreItem(item)`):**
   - Deletes a single item and returns the deleted domain snapshot for in-memory Undo (`LogHandoffViewModel` / ViewModel RAM only); if the last item is removed, clears `shopping_list_state` too.
5. **Clear checked (`clearCheckedItems()` / `restoreItems(items)`):**
   - Deletes all rows where `is_checked = 1`, returning them for immediate Undo. If no items remain, also deletes `shopping_list_state`.
6. **Clear list (`clearAll()`):**
   - Deletes all rows from `shopping_list_items` and `shopping_list_state` in a single transaction.

### 4.3 Short-Term Retention & Automatic Expiration

Because shopping list data is not intended to be kept long term:

- **TTL constant:** `SHOPPING_LIST_TTL = Duration.ofDays(14)`.
- **Startup sweep (`AppStartupCoordinator`):** Once encrypted storage reaches `StorageStatus.Ready`, `AppStartupCoordinator` invokes `shoppingListRepository.sweepExpiredList()` off the main thread (alongside `sweepAbandonedDrafts()` and `pruneSignalEvents()`).
  - If `shopping_list_state` exists and `updated_at < clock.instant() - 14 days`, `sweepExpiredList()` executes `clearAll()` in one transaction.
  - Because `PRAGMA secure_delete = ON` is active on `morsel.db`, expired and cleared shopping list rows are overwritten with zeroes on disk immediately.
- **No long-term history:** Clearing or regenerating never archives old shopping lists.

---

## 5. Privacy, Security & Storage Lifecycle Alignment

| Artifact                    | Location (app-private)                                       | Protection & Retention Policy                                              |
| --------------------------- | ------------------------------------------------------------ | -------------------------------------------------------------------------- |
| Active shopping list        | `databases/morsel.db` (`shopping_list_state`, `..._items`)   | SQLCipher 4 AES-256-CBC + HMAC-SHA512, `secure_delete = ON`, 14-day TTL    |
| Undo snapshots & UI state   | **RAM only** (`StateFlow` in `ShoppingListViewModel`)        | Never written to `SavedStateHandle`, disk, or `SharedPreferences`          |
| Manual item text input      | Compose `IncognitoTextInput`                                 | Disables personalized keyboard learning and autofill                       |
| `.morsel` backup/export     | **Excluded**                                                 | Ephemeral shopping list is intentionally omitted from portable backups     |
| `EncryptedStorage.reset()`  | Wiped with `morsel.db`                                       | `DatabaseGraph` recreates `ShoppingListRepository` cleanly after reset     |
| `StrictMode` (debug builds) | All Room queries, organization, and AI calls off main thread | `Dispatchers.IO` for DB, `Dispatchers.Default` for deterministic organizer |
| Manifest & network          | Zero new permissions, zero network calls                     | `verifyReleaseManifestPrivacy` remains unchanged                           |

---

## 6. Accessibility

- Every interactive target (item check rows, manual-add button, `"Update"` banner action, `"Clear checked"`, collapsible `"Checked (N)"` header, TopAppBar actions, confirmation dialog buttons) MUST meet at least `48.dp × 48.dp` touch targets.
- Each shopping item row uses `Modifier.toggleable(value = item.isChecked, role = Role.Checkbox, onValueChange = ...)` with merged descendants so TalkBack announces item name, optional meal count (e.g., `"Granola, for 7 meals, not checked, checkbox"`), and checked state in a single focus stop.
- Checked state MUST pair strikethrough typography, checkbox icon, and placement under `"Checked (N)"`—never color alone.
- Swipe-to-remove MUST expose an equivalent TalkBack `CustomAccessibilityAction` (`"Remove item"`).
- Category section headers MUST be marked with `Modifier.semantics { heading() }`.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) across `LogScreen -> ShoppingListScreen`, checking/unchecking items, collapsing/expanding `"Checked"`, manual add, and `"Clear list"` confirmation.

---

## 7. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `ShoppingListOrganizerTest`:
     - Splits multi-ingredient meal descriptions (commas, `"and"`, `"with"`, `"+"`, `&`) while preserving protected compounds (`"mac and cheese"`, `"peanut butter"`).
     - Deduplicates across multi-day plans (`×7` breakfasts → single `"Granola"` item with `mealCount = 7`) and ignores `LOGGED`, `SKIPPED`, and past (`plannedDate < today`) entries.
     - Categorizes items into the 8 `ShoppingCategory` buckets deterministically (including `"frozen ..."` → `FROZEN` and `ItemType.DRINK` fallback → `BEVERAGES`).
     - Produces stable `sourcePlanFingerprint` hashes that change whenever planned entries are added, edited, logged, or deleted, and contain zero plaintext.
   - `ShoppingListAiResponseParserTest`:
     - Parses valid structured Gemma JSON into `OrganizedShoppingItem`s, normalizes unknown categories to `OTHER`, clamps `meal_count`, and rejects malformed/empty responses cleanly.
   - `ShoppingListRepositoryTest`:
     - Persists and observes items across fresh reads, toggles checkmarks, adds/deduplicates manual items, and supports single-item & clear-checked Undo.
     - Regeneration preserves checked states for matching items and keeps manual items.
     - `sweepExpiredList()` wipes lists idle for `>= 14 days` while preserving lists touched within `14 days`.
   - `ShoppingListViewModelTest`:
     - Auto-generates on first open when upcoming plans exist, detects stale fingerprint drift, runs Update / Organize with Gemma (including fallback on AI failure), toggles items, clears checked/all, and handles empty states.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `MorselDatabaseTest`: verifies lossless `MIGRATION_5_6` preserving all existing tables (`entries`, `items`, `item_photos`, `entry_drafts`, `entry_draft_items`, `saved_places`, `planned_entries`, `planned_entry_items`, `signal_events`) while creating `shopping_list_state`, `shopping_list_items`, and indices; verifies shopping list persistence across DB close/reopen (simulating app close).
   - `EncryptedStorageAndroidTest`: verifies `EncryptedStorage.reset()` wipes `shopping_list_state` and `shopping_list_items`.
   - `ShoppingListScreenTest` (with `composeRule.enableAccessibilityChecks()`):
     - Navigates `LogScreen <-> ShoppingListScreen` via the floating toolbar (`Log` / `Shopping`) and verifies the unchecked item count badge.
     - Verifies grouped categories, checking/unchecking items, collapsible `"Checked (N)"` section, manual add with `IncognitoTextInput`, stale-plan `"Update"` banner, `"Clear checked"`, and `"Clear list"` confirmation dialog.
3. **Static & privacy verification:**
   - `npm run format:check`, `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
