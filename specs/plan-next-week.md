# Plan Next Week Specification

## 1. Purpose, Scope, and Principles

This specification defines **Plan Next Week** for **Morsel** (`fyi.morsel`), an offline-first, hardware-encrypted Material 3 Android food-and-drink journaling application.

Most people eat in repeating weekly rhythms—consistent weekday breakfasts, a few go-to lunches, and rotating dinners. Planning 21 meals one form at a time is slow; **Plan Next Week** pre-populates the upcoming 7-day week directly from the user's **previous week** (what they actually logged, plus any remaining planned meals) and lets them quickly tweak, swap, repeat across weekdays, clear, or balance any entry slot before saving the whole week in one atomic action.

This specification aligns with and preserves every encryption, privacy, terminology, uniqueness, meal-balance, shopping-list, UI, and routing invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`glossary.md`](./glossary.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`meal-balance.md`](./meal-balance.md), [`food-autocomplete.md`](./food-autocomplete.md), [`item-text-parser.md`](./item-text-parser.md), [`ui-style.md`](./ui-style.md), and [`routing.md`](./routing.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Start From Real Life, Not a Blank Grid:** Pre-fill next week automatically from the previous week's logged and planned meals so the user edits exceptions instead of typing everything from scratch.
2. **Low-Friction Tweaks in 1–2 Taps:** Editing a single entry slot, repeating a breakfast across Mon–Fri, swapping Tuesday's and Thursday's dinners, or clearing an eating-out night MUST happen inline without leaving the weekly planner.
3. **Preserve Existing Work:** If the user already planned some meals for next week before opening **Plan Next Week**, those existing `PLANNED` entries MUST take precedence over last week's seed—never silently overwriting meals the user already scheduled.
4. **Unique Entry Slots per Day:** Enforces Morsel's unique `(plannedDate, slot)` invariant from [`meal-planning.md`](./meal-planning.md) and [`item-logging.md`](./item-logging.md) across all 7 days atomically, with full single-action **Undo**.
5. **Proactive Meal Balance & Seamless Shopping List Handoff:** Shows live inline Healthy Eating Plate highlights and per-day balance hints while tweaking the week, and transitions cleanly into [`ShoppingListRoute`](./shopping-list.md) once the week is saved.
6. **100% Offline, Encrypted & Zero Schema Churn:** Reuses existing `entries`, `planned_entries`, and `planned_entry_items` tables in SQLCipher-encrypted `morsel.db` with **zero Room migrations**, zero new permissions, and zero plaintext in navigation arguments or `SavedStateHandle`.

---

## 2. Target Week & Base Seeding Rules

### 2.1 Locale-Aware Week Boundaries

Week boundaries MUST follow the device locale's first day of week (`WeekFields.of(locale).firstDayOfWeek`, matching `CalendarProjector.weekStart` and `GoalsEvaluator`):

- `currentWeekStart = CalendarProjector.weekStart(today, firstDayOfWeek)`
- **Default target week:** `nextWeekStart = currentWeekStart.plusWeeks(1)` covering the 7 consecutive civil dates `nextWeekStart .. nextWeekStart.plusDays(6)`.
- **Target week navigation:** Users MAY step the target week selector (`< Nov 30 – Dec 6 >`) across a bounded range from `currentWeekStart` (to plan the remaining days of the current week) up to `currentWeekStart.plusWeeks(4)`.
- **Custom start date:** Tapping the date range opens a Material 3 `DatePicker` that sets the first of the 7 planned days, from `today` up to `currentWeekStart.plusWeeks(4)`. It does not have to be the locale's first day of the week.
  - Stepping afterwards moves by 7 days and keeps the chosen weekday. Stepping back is possible while the 7 days still include `today` or a later day.
  - Changing the start date with manual edits MUST ask before replacing them, and MUST bring the new first day into view in both the day strip and the list.
  - Seeding (`targetDate` minus 7 or 14 days) and saving (only the 7 shown days) work the same for any start date.
- **Past days:** If the target range starts before `today`, past days (`date < today`) are shown read-only (or skipped from editable target slots) so users only plan `today` and future days (`date >= today`).
- **Base source selector (optional quick switch):**
  - **Previous week (default):** `sourceWeekStart = targetWeekStart.minusWeeks(1)` (7 days prior, matching weekday-to-weekday: Monday → Monday, Saturday → Saturday).
  - **2 weeks ago:** `targetWeekStart.minusWeeks(2)` (useful after a travel or holiday week).
  - **Start blank:** Clears all non-locked target slots to start fresh.

### 2.2 Per-Slot Seed Precedence (`NextWeekPlanSeedBuilder`)

Pure-Kotlin deterministic builder (`fyi.morsel.data.NextWeekPlanSeedBuilder`, zero Android dependencies) resolving each `(targetDate, slot)` for `targetDate in targetWeekStart..targetWeekStart.plusDays(6)` and `slot in EntrySlot.entries`:

Let `sourceDate = targetDate.minusWeeks(sourceWeeksBack)` (default `sourceWeeksBack = 1`). For each `(targetDate, slot)`, pick the **first** non-empty source:

| Priority | Seed Source (`WeekSlotSeedSource`) | Condition                                                                                                                                                                     | Carried Data                                                                                                      |
| -------- | ---------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| 1        | `EXISTING_TARGET_PLAN`             | An active `PlannedEntry` (`status == PLANNED`) already exists for `(targetDate, slot)`                                                                                        | Exact `existingPlan.id`, `items` (`type`, `description`), and `plannedTime`                                       |
| 2        | `PREVIOUS_WEEK_LOGGED`             | A logged `LogEntry` exists on `sourceDate` with explicit `entry.slot == slot`                                                                                                 | All child `LogItem`s mapped to `PlannedItemInput(type, description)`; `plannedTime = null` (uses slot/reminder)   |
| 3        | `PREVIOUS_WEEK_PLANNED`            | A `PlannedEntry` exists on `sourceDate` for `slot` with `status == PLANNED` or `status == LOGGED` (never `SKIPPED`)                                                           | All `plan.items` mapped to `PlannedItemInput(type, description)`; preserves `plan.plannedTime`                    |
| 4        | `PREVIOUS_WEEK_INFERRED`           | _(Main entry slots only: `BREAKFAST`, `LUNCH`, `DINNER`)_ An unslotted `LogEntry` (`slot == null`) with `>= 1` `FOOD` item falls inside that slot's default local-time window | Child items mapped to `PlannedItemInput(type, description)` (helps users who didn't tag explicit slots last week) |
| 5        | `EMPTY`                            | None of the above matched                                                                                                                                                     | Empty slot (ready to fill or leave blank)                                                                         |

### 2.3 Seed Hygiene Rules

- **Never copy skipped plans:** A `PlannedEntry` with `status == SKIPPED` in the previous week MUST NOT be carried forward as a seed (respecting that the user skipped it).
- **Never copy sensitive/ephemeral logged metadata:** Photos (`ItemPhoto`), geographic locations (`EntryLocation`), and `Preparation` tags (`Homemade`, `Takeout`, etc.) MUST NOT be copied into planned meal drafts—only item `type` (`FOOD`/`DRINK`) and trimmed `description`.
- **Same-weekday alignment:** Day-of-week alignment is strictly civil-date arithmetic (`targetDate.minusWeeks(sourceWeeksBack)`), immune to DST transitions and time-zone travel.
- **Empty previous week fallback:** If the previous week has zero logged or planned meals (e.g., a brand-new user), the screen opens cleanly with an empty 7-day grid and a subtle helper banner (`"Nothing logged last week yet — tap any slot to start planning"`), with **Recent meals** and **Food autocomplete** one tap away in the slot editor sheet.

---

## 3. Navigation & User Interface

### 3.1 Route Definition & Entry Points

Add one type-safe route to [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt):

```kotlin
@Serializable
data class PlanNextWeekRoute(
    val targetWeekStartIso: String? = null
)
```

- **Zero plaintext in route arguments:** Only an optional ISO civil date (`YYYY-MM-DD`, normalized to `weekStart` in the ViewModel; defaults to `nextWeekStart` when `null`).
- **Entry points:**
  1. **`LogScreen` FAB menu:** Add **Plan next week** alongside **Plan meal**, **Log drink**, and **Log food** (or a prominent **Plan next week** action chip at the top of `PlanMealScreen` and inside `LogScreen`'s FAB menu).
  2. **`WeekCalendarView`:** Future week headers include a compact **"Plan week"** button opening `PlanNextWeekRoute(targetWeekStartIso = week.weekStart.toString())`.
  3. **`PlanMealScreen`:** Subtle top-bar or header shortcut (`"Plan a full week"`) for users who open single-meal planning when they actually want to set up the whole week.
  4. **`ShoppingListScreen`:** Empty-state secondary CTA (`"Plan next week"`) alongside `"Plan a meal"`.

### 3.2 Plan Next Week Screen (`PlanNextWeekScreen`)

```text
+--------------------------------------------------+
| <-  Plan next week                  [Save (14)]  |
|--------------------------------------------------|
|  <  [📅 Nov 30 – Dec 6]  >  [Base: Last week ▾]  |
|--------------------------------------------------|
|  [Mon 30] [Tue 1] [Wed 2] [Thu 3] [Fri 4] [Sat]  |  <- Sticky day-jump strip
|     3        3       2       3       2      1    |     with meal count / plate dot
|==================================================|
|  MONDAY, NOV 30           (●) Roughly balanced   |  <- Day header + DayBalanceStrip
|  +--------------------------------------------+  |
|  | Breakfast                          [⇄] [×] |  |
|  | [Granola], [blueberries], [greek yogurt]   |  |  <- HighlightedFoodText + MiniPlate
|  | 🥤 Black coffee                · from last wk |
|  | ────────────────────────────────────────── |  |
|  | Lunch                              [⇄] [×] |  |
|  | [Chicken] grain bowl                       |  |
|  | ────────────────────────────────────────── |  |
|  | Dinner                             [⇄] [×] |  |
|  | [Salmon], [brown rice], [broccoli]         |  |
|  | ────────────────────────────────────────── |  |
|  | + Add snack                                |  |  <- Expands Morning / Afternoon snack
|  +--------------------------------------------+  |
|                                                  |
|  TUESDAY, DEC 1              Light on whole gr…  |
|  +--------------------------------------------+  |
|  | Breakfast                          [⇄] [×] |  |
|  | ...                                        |  |
+--------------------------------------------------+
```

### 3.3 Fast Editing Interactions

Every edit happens directly in-place inside `PlanNextWeekScreen`—never pushing another full screen:

1. **Tap any slot (filled or empty) → `EditWeekSlotSheet` (`ModalBottomSheet`):**
   - Header shows weekday, date, and entry slot (e.g., `"Tuesday · Dinner"`).
   - **Item composer:** Reuses Morsel's compact item fields with `Food`/`Drink` toggle, `IncognitoTextInput`, live **Food Autocomplete** (`ItemTextPipeline` `ACTIVE_CLAUSE_ONLY`), **Reuse recent** chips, and **+ Add another item**.
   - **Live Meal Balance preview:** Renders `LiveMealBalancePreview` beneath items when Meal Balance highlights are enabled.
   - **Optional time override:** Compact time chip (`"6:00 PM (default)"`) opening a Material 3 `TimePicker`.
   - **"Apply to other days" quick repeater:** Collapsible or single-row weekday pills (`M T W T F S S`) plus one-tap **`Weekdays`** (`Mon–Fri`) and **`All 7 days`** chips! Applying Monday's edited breakfast to Mon–Fri updates all 5 weekday Breakfast slots in one tap.
   - **Actions:** Primary **Done** button (updates the in-memory weekly draft immediately) and **Clear slot** destructive text button.
2. **One-tap Clear (`×` icon button, `48.dp × 48.dp`):**
   - Clears that `(date, slot)` immediately and shows a `Snackbar` (`"Cleared Tuesday dinner · Undo"`) so accidental clears recover in one tap.
3. **Two-tap Swap (`⇄` icon button or slot overflow menu):**
   - Tapping **Swap** on a slot enters a lightweight **Swap mode** banner at the top of the screen: `"Tap another slot to swap with Tuesday Dinner   [Cancel]"`.
   - Tapping any other slot (same day or another day, filled or empty) immediately swaps both slots' items (and planned times if custom) and exits swap mode with a polite TalkBack announcement (`"Swapped Tuesday dinner and Thursday dinner"`).
   - Pressing Back or **Cancel** exits swap mode cleanly without modifying anything.
4. **Snack Slots Without Clutter:**
   - Each day card always displays the 3 **Main Entry Slots** (`Breakfast`, `Lunch`, `Dinner`) plus any **Snack Slot** (`Morning snack`, `Afternoon snack`) that currently has items.
   - A compact **`+ Add snack`** button at the bottom of the day card lets the user add `Morning snack` or `Afternoon snack` (hidden once both snacks are populated).
5. **Base Source Switcher (`Base: Last week ▾` dropdown menu):**
   - `Last week` (default)
   - `2 weeks ago`
   - `Start blank`
   - `Reset edits` (restores current base seed)
   - If the user has already made manual edits to the draft, switching the base source prompts a brief confirmation dialog (`"Replace your current edits?"`) before overwriting.
6. **Subtle Provenance Hints:**
   - Slots seeded from last week show a quiet muted caption (e.g., `"From last week"` or `"Already planned"`) that disappears once edited, so the user always knows which slots are untouched carry-overs versus newly changed meals.

### 3.4 Save, Undo & Shopping List Handoff

- **Top bar `Save (N)` button:** Enabled whenever the draft differs from the persisted state of `targetWeek` (or has `>= 1` unsaved seeded slot to write). If `N == 0` and existing plans were cleared, reads **`Save changes`**.
- **Atomic save (`PlannedEntryRepository.replaceWeekPlan`):**
  - Runs in a single Room transaction across `[targetWeekStart .. targetWeekStart.plusDays(6)]`:
    1. Snapshots all existing active `PLANNED` entries in `[editableStartDate .. targetWeekEnd]` (for atomic Undo).
    2. Deletes active `PLANNED` entries in `[editableStartDate .. targetWeekEnd]` (leaving `LOGGED` and `SKIPPED` rows untouched!).
    3. Inserts one `PlannedEntry` (with shared `batchId`) per non-empty slot in the finalized weekly draft, enforcing unique `(plannedDate, slot)`.
  - Emits a single `PendingPlanUndo.WeekPlanReplaced` handoff via `LogHandoffViewModel` and pops back cleanly:
    - Snackbar: `"Planned 14 meals for Nov 30 – Dec 6 · Undo"` (and if tapping **Undo**, atomically deletes the new `batchId` and restores the exact `previousTargetPlans` snapshot!).
- **Optional Shopping List handoff:**
  - Directly after saving from `PlanNextWeekScreen` (or via a compact `"Save & shop"` secondary button / post-save snackbar action), users can jump straight to `ShoppingListRoute` to generate/refresh their grocery list from the newly planned week.

---

## 4. Data & Architecture

### 4.1 Pure-Kotlin Models (`fyi.morsel.data`)

```kotlin
enum class WeekSlotSeedSource {
    EXISTING_TARGET_PLAN,
    PREVIOUS_WEEK_LOGGED,
    PREVIOUS_WEEK_PLANNED,
    PREVIOUS_WEEK_INFERRED,
    USER_EDITED,
    EMPTY
}

data class WeekSlotDraft(
    val date: LocalDate,
    val slot: EntrySlot,
    val items: List<PlannedItemInput> = emptyList(),
    val plannedTime: LocalTime? = null,
    val source: WeekSlotSeedSource = WeekSlotSeedSource.EMPTY
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

data class WeekPlanDraft(
    val targetWeekStart: LocalDate,
    val sourceWeeksBack: Int?, // 1 = last week, 2 = 2 weeks ago, null = blank
    val days: List<WeekDayDraft>
)

data class WeekDayDraft(
    val date: LocalDate,
    val isEditable: Boolean,
    val slots: Map<EntrySlot, WeekSlotDraft>
)

data class WeekPlanSaveResult(
    val batchId: String,
    val savedCount: Int,
    val removedCount: Int,
    val previousPlans: List<PlannedEntry>
)
```

All immutable UI/domain models (`WeekSlotSeedSource`, `WeekSlotDraft`, `WeekDayDraft`, `WeekPlanDraft`, `PlanNextWeekUiState`) MUST be registered in [`compose-stability.conf`](../apps/android/app/compose-stability.conf).

### 4.2 Repository API (`PlannedEntryRepository`)

Add two atomic transactional methods to [`PlannedEntryRepository`](../apps/android/app/src/main/java/fyi/morsel/data/PlannedEntryRepository.kt):

1. `suspend fun replaceWeekPlan(startDate: LocalDate, endDate: LocalDate, entries: List<WeekSlotDraft>, batchId: String = UUID.randomUUID().toString()): WeekPlanSaveResult`
   - Validates `startDate <= endDate`, `(endDate - startDate) <= 6 days`, non-empty validated items on every entry, and distinct `(date, slot)` pairs.
   - Snapshots existing `PLANNED` entries in `[startDate..endDate]`, deletes them via a new DAO query `deletePlannedInDateRange(startDateIso, endDateIso)` (strictly `WHERE status = 'PLANNED'`), and inserts the new `PlannedEntry` + `PlannedEntryItem` rows sharing `batchId`.
2. `suspend fun undoReplaceWeekPlan(batchId: String, previousPlans: List<PlannedEntry>)`
   - In one transaction: deletes `batchId` entries and restores every entry in `previousPlans` via `restorePlannedEntry` logic.

### 4.3 ViewModel (`PlanNextWeekViewModel`)

- Loads `[sourceWeekStart .. targetWeekEnd]` entries and planned entries once off the main thread (`Dispatchers.Default` / `Dispatchers.IO`).
- Computes initial `WeekPlanDraft` via `NextWeekPlanSeedBuilder.build(...)`.
- Evaluates live per-slot and per-day `MealBalanceCalculator` summaries off the main thread (`Dispatchers.Default`) whenever the draft changes and `MealBalancePreferences.highlightsEnabled` is `true` (sharing `MealBalanceEngine` / `FoodCatalogRegistry`).
- Reuses `FoodAutocompleteRepository` inside `EditWeekSlotSheet` for debounced offline suggestions (`FoodAutocompleteSurface.MEAL_PLAN`).
- Tracks `hasUnsavedChanges` against the persisted target week state and guards back navigation with a standard discard dialog.

---

## 5. Adaptive Layout, Accessibility & Privacy

- **Responsive width:** Centers content within `widthIn(max = MaxContentWidth)` (`600.dp`) on tablets/foldables while keeping the full viewport scrollable.
- **Sticky day strip:** Horizontally scrollable `LazyRow` of 7 day pills (`>= 48.dp × 48.dp` each) that smoothly scrolls the `LazyColumn` to the tapped day (snapping instantly when `isReducedMotionEnabled()` is `true`).
- **Accessibility (ATF enforced):**
  - Every slot tap target, clear (`×`), swap (`⇄`), add-snack button, weekday pill, and day-strip button MUST meet `>= 48.dp × 48.dp`.
  - Swap mode exposes a polite live-region announcement (`LiveRegionMode.Polite`) when entering swap mode and when completing a swap.
  - Day headers declare `Modifier.semantics { heading() }`.
  - `EditWeekSlotSheet` wraps all text fields in `IncognitoTextInput`.
- **Privacy invariants:**
  - Zero network calls, zero new permissions, zero plaintext in `PlanNextWeekRoute` or `SavedStateHandle`.
  - Unsaved weekly edits stay strictly in memory and are discarded cleanly on back confirmation.

---

## 6. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `NextWeekPlanSeedBuilderTest`:
     - Seeds Monday–Sunday from previous week's logged slotted entries.
     - Falls back to previous week's active/logged `PlannedEntry` when a day hasn't happened yet (e.g., planning on Friday for next week).
     - Excludes `SKIPPED` previous-week plans.
     - Preserves existing `PLANNED` entries already scheduled in the target week (`EXISTING_TARGET_PLAN` beats previous week).
     - Infers main entry slots from unslotted `FOOD` entries when no explicit slot exists.
     - Respects `firstDayOfWeek` (`DayOfWeek.SUNDAY` vs `DayOfWeek.MONDAY`) and marks past days non-editable when planning the current week.
     - Never copies photos, locations, or preparation tags.
   - `PlannedEntryRepositoryTest`:
     - `replaceWeekPlan` atomically writes all new slots, clears emptied target slots, preserves `LOGGED`/`SKIPPED` rows in the range, and enforces unique `(plannedDate, slot)`.
     - `undoReplaceWeekPlan` deletes the batch and restores the exact prior `PLANNED` snapshot.
   - `PlanNextWeekViewModelTest`:
     - Editing a slot, applying a slot across `Mon–Fri` / `All 7 days`, swapping two slots across different days, clearing with Undo, switching base (`Last week` / `2 weeks ago` / `Start blank`), choosing a start date and stepping from it, live Meal Balance recomputation, discard-dirty tracking, and atomic save.
2. **Instrumented Compose UI & accessibility tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `PlanNextWeekScreenTest`:
     - Renders seeded meals from previous week with inline balance highlights.
     - Opens `EditWeekSlotSheet`, edits text, repeats across `Mon–Fri`, and verifies all 5 weekdays update.
     - Swaps two slots via swap mode and clears a slot with Undo.
     - Picks a start date, shows the new first day, and confirms before replacing edits.
     - Saves the week and verifies `PlannedEntry` rows persist in Room.
3. **Static & build verification:**
   - `./gradlew testDebugUnitTest compileDebugAndroidTestKotlin spotlessCheck detektMain detektTest detektDebugAndroidTest lintDebug verifyReleaseManifestPrivacy assembleDebug assembleRelease`
   - `npm run format:check`

---

## 7. Phased Implementation Roadmap

1. **Phase 1 — Seed Builder & Atomic Week Persistence:**
   - Add `WeekSlotSeedSource`, `WeekSlotDraft`, `WeekDayDraft`, `WeekPlanDraft`, `WeekPlanSaveResult`, and `NextWeekPlanSeedBuilder`.
   - Add `PlannedEntryDao.deletePlannedInDateRange` and `PlannedEntryRepository.replaceWeekPlan` / `undoReplaceWeekPlan`.
   - Add `NextWeekPlanSeedBuilderTest` and repository unit tests.
2. **Phase 2 — `PlanNextWeekScreen`, ViewModel & Inline Slot Sheet:**
   - Add `PlanNextWeekRoute` in `MorselRoutes.kt`, `PlanNextWeekViewModel`, `PlanNextWeekDestination`, `PlanNextWeekScreen` (sticky day strip, 7-day cards with live `HighlightedFoodText` + `DayBalanceStrip`, swap mode, clear + Undo), and `EditWeekSlotSheet` (autocomplete, reuse recent, multi-day repeater, live `LiveMealBalancePreview`, time picker).
   - Register new immutable models in `compose-stability.conf` and add strings in `strings.xml`.
   - Add `PlanNextWeekViewModelTest` and `PlanNextWeekScreenTest` (with ATF checks).
3. **Phase 3 — Entry Points, Shopping List Handoff & Routing Docs:**
   - Wire entry points from `LogScreen`, `WeekCalendarView`, `PlanMealScreen`, and `ShoppingListScreen`, plus atomic `PendingPlanUndo.WeekPlanReplaced` Undo and optional `"Build shopping list"` handoff.
   - Update [`specs/routing.md`](./routing.md) and [`specs/glossary.md`](./glossary.md).
