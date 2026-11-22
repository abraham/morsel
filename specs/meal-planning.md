# Meal Planning Specification

## 1. Purpose, Scope, and Principles

This specification defines the **Meal Planning** feature for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Meal Planning lets users plan upcoming meals ahead of time—for a single day, a multi-day span (for example, `"granola, frozen blueberries, and greek yogurt"` for **Breakfast** over the **next 7 days**), or recurring weekdays—view those plans directly inside the continuous Home calendar, and turn them into real logged meals in one tap or via the camera/editor flow when eaten.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, calendar, notification, AI, and analytics invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-notifications.md`](./meal-notifications.md), [`on-device-ai.md`](./on-device-ai.md), and [`signals.md`](./signals.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Plans are intentions, not logged meals:** Planned meals live in their own encrypted `planned_meals` table and NEVER count as eaten in `items`, NEVER trigger Meal Notification 90-minute food suppression, and NEVER distort meal-timing or eating-window statistics in Signals until the user explicitly logs them.
2. **Fast multi-day planning with zero clutter:** Planning the same meal across `"Next 7 days"` or `"Mon–Fri"` MUST take just a few taps—or a single natural-language sentence parsed locally on-device—and immediately show an editable preview before saving.
3. **Minimalist food-first v1 scope:** v1 meal planning focuses on **Food** (`ItemType.FOOD`) using the five canonical meal slots (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`). No recipes, grocery lists, calorie targets, or complex recurrence-exception graphs are introduced.
4. **Seamless calendar integration:** Planned meals appear inline on today and future days above `today` in the Home calendar (`DAY`, `WEEK`, and `MONTH` views) with a distinct visual treatment, while cold launch continues to anchor on `today`.
5. **One-tap logging or photo-first check-off:** Checking off a planned meal supports both instant 1-tap logging (with Undo) and `"Log with photo / edit"` (opening the standard capture/editor flow prefilled from the plan).
6. **Encrypted at rest, private on lock screen & keyboard:** All planned meals reside in SQLCipher-encrypted `morsel.db`, description inputs use incognito keyboard/autofill protection, `SavedStateHandle` MUST NOT hold plaintext plan descriptions, and meal notifications MUST NEVER reveal planned meal text on the lock screen.

---

## 2. Domain Model & Lifecycle

### 2.1 Meal Slots (`MealSlot`)

Meal Planning reuses the five canonical meal slots defined in [`meal-notifications.md`](./meal-notifications.md), sharing their stable enum identifiers and chronological display order:

| Slot ID           | Display Label     | Default Display Time (`24h`) |
| ----------------- | ----------------- | ---------------------------- |
| `BREAKFAST`       | `Breakfast`       | `08:00`                      |
| `MORNING_SNACK`   | `Morning snack`   | `10:30`                      |
| `LUNCH`           | `Lunch`           | `12:00`                      |
| `AFTERNOON_SNACK` | `Afternoon snack` | `15:30`                      |
| `DINNER`          | `Dinner`          | `18:00`                      |

- When a user has configured a custom reminder time for a slot in `MealReminderSchedule`, that configured time SHOULD be used as the default suggested time for new plans in that slot (still overridable per plan).
- `MealSlot` MUST be persisted by stable string name, never enum ordinal.

### 2.2 Planned Meal Entity (`PlannedMeal`)

Each planned occurrence for a specific calendar date is materialized as an explicit `PlannedMeal` row:

```text
PlannedMeal
├── id: Long                    (local autoincrement PK)
├── uuid: String                (stable UUIDv4 generated on creation)
├── batchId: String?            (shared opaque UUID for multi-day batch Undo on creation)
├── plannedDate: LocalDate      (ISO-8601 "YYYY-MM-DD", device calendar date)
├── slot: MealSlot              (BREAKFAST | MORNING_SNACK | LUNCH | AFTERNOON_SNACK | DINNER)
├── plannedTime: LocalTime?     (optional HH:mm wall-clock time; falls back to slot default for ordering)
├── description: String         (required, trimmed, non-blank)
├── status: PlannedMealStatus   (PLANNED | LOGGED | SKIPPED)
├── loggedItemId: Long?         (nullable FK to items.id ON DELETE SET NULL; set when status == LOGGED)
├── loggedAsPlanned: Boolean?   (nullable; true if logged description matched plan, false if edited)
├── createdAt: Instant          (UTC epoch millis)
└── updatedAt: Instant          (UTC epoch millis)
```

### 2.3 Status State Machine (`PlannedMealStatus`)

```text
                ┌──── 1-tap Log / Save prefilled Editor ────▶ LOGGED (linked to loggedItemId)
                │                                                │
    PLANNED ────┤                                                ▼ (Undo / Delete linked item)
                │                                             PLANNED (or remains LOGGED if item edited)
                └──── Skip ─────────────────────────────────▶ SKIPPED (Undo restores PLANNED)
```

### 2.4 Domain Invariants

1. **Description:** `description.trim()` MUST be non-empty (`<= 500` characters).
2. **Date representation:** `plannedDate` MUST be stored as a civil `LocalDate` (`"YYYY-MM-DD"`), NOT a UTC epoch timestamp, so traveling across time zones or DST transitions never shifts Tuesday's breakfast onto Monday or Wednesday.
3. **Materialized per-day rows (no recurrence-exception complexity):**
   - Creating a multi-day plan (e.g., `"Next 7 days"` or `"Mon–Fri for 2 weeks"`) generates one independent `PlannedMeal` row per selected `LocalDate` (capped at `30` dates per batch creation to prevent accidental runaway inserts).
   - All rows created in one action share an opaque `batchId` (UUIDv4) solely to support immediate **batch Undo** (`"Planned 7 breakfasts · Undo"`).
   - Afterward, editing, logging, skipping, or deleting any planned card affects **only that day's row** cleanly and predictably.
4. **Multiple items per slot allowed:** A user MAY plan more than one item in the same `(plannedDate, slot)` (for example, an entree and a side) without overwriting an existing plan.
5. **Single-link integrity:**
   - When `status == LOGGED`, `loggedItemId` points to the created `LogItem.id` (`ON DELETE SET NULL` so deleting a logged item later does not break referential integrity).
   - If the user taps **Undo** on the `"Meal logged"` snackbar immediately after checking off a planned meal, Morsel MUST delete the newly created `LogItem` and revert the `PlannedMeal` back to `status = PLANNED`, `loggedItemId = null`, `loggedAsPlanned = null` atomically in a single Room transaction.
   - If the user deletes the linked `LogItem` later from the log, `loggedItemId` becomes `NULL` and the planned meal remains archived (`LOGGED`) rather than resurrecting an old planned card.
6. **Past unlogged planned meals:**
   - Planned meals with `status == PLANNED` on `today` render prominently in `today`'s block.
   - Planned meals with `status == PLANNED` from **yesterday** (`today.minusDays(1)`) remain visible in yesterday's block with a subtle `"Log"` / `"Skip"` prompt so users can catch up in the morning.
   - Unresolved `PLANNED` meals older than `1` day (`plannedDate < today.minusDays(1)`) MUST NOT clutter past days in the Home calendar (they stay queryable for Signals as unresolved/missed plans and are hidden from historical timeline rows).

---

## 3. Navigation & User Interface

### 3.1 Entry Points (`LogScreen` & FAB Menu)

1. **Home FAB Menu:** [`LogScreen`](../app/src/main/java/fyi/morsel/ui/log/LogScreen.kt)'s `FloatingActionButtonMenu` adds a third menu item:
   - **Plan meal** (`Icons` calendar/event-note vector) → opens `PlanMealRoute(initialDate = null, initialSlot = null)`.
   - **Log drink** → unchanged.
   - **Log food** → unchanged.
2. **Future-day quick plan:** When viewing a future date (`date > today`) in `DAY` view (reached by scrolling up past `today` or tapping a future date in `WEEK` / `MONTH` view), the day's section header or empty future-day card includes a compact `"+ Plan"` action opening `PlanMealRoute(initialDate = date)`.
3. **Edit existing plan:** Tapping a `PLANNED` card's overflow/edit affordance (or tapping the card body) opens a lightweight action sheet / editor to **Log now**, **Log with photo / edit**, **Edit plan**, **Skip**, or **Delete**.

### 3.2 Inline Rendering on Home Calendar (`DAY`, `WEEK`, `MONTH`)

Consistent with [`home-calendar-view.md`](./home-calendar-view.md):

- **Chronological ordering:** Future dates with `PLANNED` meals appear **above `today`** (newest future date at the top, scrolling down through upcoming days → `today` → past logged history). Cold launch ALWAYS scrolls to and anchors on `today` so history and today's meals are immediately visible, while scrolling up reveals upcoming planned days.
- **Type filter interaction:** Because v1 planned meals are `FOOD`, they are visible when the Home filter is `All` or `Food`, and hidden when filtered to `Drinks`.

#### `DAY` View (Schedule Stream)

```text
  ┌──────┐  ┌ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┐
  │ SUN  │  │ [Planned] Breakfast · 8:00 AM      │
  │  22  │  │ Granola, frozen blueberries, and   │
  └──────┘  │ greek yogurt                       │
            └ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┘
  ────────────────────────────────────────────────
  ┌──────┐  ┌ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┐
  │ SAT  │  │ [Planned] Lunch · 12:00 PM     [✓] │  <- 1-tap Log button on Today
  │ (21) │  │ Roasted chicken grain bowl         │
  └──────┘  │ [Log with photo]         [Skip]    │
            └ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ─ ┘
            ┌────────────────────────────────────┐
            │ [Thumb] Granola, frozen blueberr…  │  <- Already logged today!
            │         🍴 8:12 AM                 │
            └────────────────────────────────────┘
```

- **Distinct visual treatment:** Planned cards MUST be unmistakably distinguishable from logged meals without relying on color alone:
  - Dashed outline border (`1.dp` dashed `outlineVariant` / `secondary` tint) and subtle `surfaceContainerLow` background.
  - Explicit `"Planned"` pill badge + slot label (`"Planned · Breakfast"`).
  - Once a `PlannedMeal` transitions to `LOGGED`, the planned card disappears from `DAY` view and is replaced seamlessly by the newly created solid `LogItem` card (preventing duplicate cards for the same meal).
- **Actions on `today` (and yesterday catch-up) planned cards:**
  - **Primary 1-tap `Log` check button (`48.dp × 48.dp`):** Immediately creates the `LogItem` (`consumedAt = clock.instant()` for `today`, or `plannedDate` at `plannedTime ?: slot.defaultTime` for yesterday catch-up), marks the plan `LOGGED` (`loggedAsPlanned = true`), and shows `"Meal logged · Undo"` snackbar.
  - **`Log with photo` / card tap:** Opens `CaptureRoute(itemType = FOOD, plannedMealId = plan.id)` (or direct `EditorRoute` if photo capture is unavailable/skipped) with `description` prefilled from `plan.description`. Saving the editor marks the `PlannedMeal` `LOGGED`, sets `loggedItemId`, and computes `loggedAsPlanned = (savedDescription.trim().equals(plan.description.trim(), ignoreCase = true))`.
  - **`Skip` action:** Marks the plan `SKIPPED` and shows `"Planned meal skipped · Undo"` snackbar.
- **Actions on future (`plannedDate > today`) planned cards:**
  - Do NOT show the `"Log"` checkmark on future days (prevents accidental early logging of next Thursday's breakfast).
  - Tapping opens the **Edit planned meal** screen/sheet (edit description, date, slot, time, or delete with Undo).
  - Swipe end-to-start (plus TalkBack custom action) deletes the planned meal with `"Planned meal removed · Undo"` snackbar (suppressed during pinch-to-zoom).

#### `WEEK` View & `MONTH` View

- **`WEEK` view:** Future weeks containing planned meals render above the current week. Planned meals render as outlined/dashed compact chips prefixed with a calendar/plan icon (`"Planned: Breakfast — Granola…"`), clearly distinct from solid filled logged chips. Tapping a future day opens `DAY` view anchored on that date.
- **`MONTH` view:** Future dates with planned meals show a hollow/outlined indicator ring (distinct from the solid filled food/drink dots of logged items) so users can see planned days at a glance across the month. Tapping any day in `MONTH` view jumps to `DAY` view on that date (or opens quick-plan if the future day has no items yet).

### 3.3 Plan Meal Screen (`PlanMealScreen`)

```text
+--------------------------------------------------+
| <-  Plan meal                           [Save]   |
|--------------------------------------------------|
|  Quick input (optional)                          |
|  ┌────────────────────────────────────────────┐  |
|  │ e.g. Granola and yogurt for breakfast next │  |
|  │ 7 days                                [->] │  |
|  └────────────────────────────────────────────┘  |
|  Parsed: Breakfast · Nov 22 – Nov 28 (7 days)    |  <- Live parsed summary
|--------------------------------------------------|
|  What are you planning to eat?                   |
|  ┌────────────────────────────────────────────┐  |
|  │ Granola, frozen blueberries, and greek     │  |  <- IncognitoTextInput
|  │ yogurt                                     │  |
|  └────────────────────────────────────────────┘  |
|  Reuse recent:                                   |  <- Horizontal chip row
|  [Granola, frozen…] [Avocado toast] [Ramen]      |
|--------------------------------------------------|
|  Meal                                            |
|  [Breakfast] [Morning snack] [Lunch]             |  <- FilterChip / single-select group
|  [Afternoon snack] [Dinner]                      |
|  Time: 8:00 AM (optional · tap to change)        |
|--------------------------------------------------|
|  When                                            |
|  [  Span  |  Weekdays  |  Single day  ]          |  <- M3 connected toggle buttons
|                                                  |
|  (When "Span" selected:)                         |
|  Quick picks: [Today] [Tomorrow] [Next 7 days]   |
|  Start: Sun, Nov 22     Days: [ - ]  7  [ + ]    |  <- 1..30 days (or end-date picker)
|                                                  |
|  (When "Weekdays" selected:)                     |
|  [S] [M*] [T*] [W*] [T*] [F*] [S]                |  <- Locale firstDayOfWeek order
|  For: [ 1 week | 2 weeks | 4 weeks ]             |
|                                                  |
|  Preview: 7 breakfasts · Nov 22 – Nov 28         |
+--------------------------------------------------+
```

#### Scheduling Modes

Uses Material 3 Expressive connected toggle buttons (`ButtonGroupDefaults.connected*` + `ToggleButton`):

1. **Span (default):**
   - Quick preset chips: `Today` (`1 day` starting today), `Tomorrow` (`1 day` starting tomorrow), `Next 3 days`, `Next 7 days` (defaulting start date to `today` if the selected slot hasn't passed yet, or `tomorrow` if `"Next 7 days"` starts tomorrow—always explicitly shown and editable!).
   - Start date selector (Material 3 `DatePickerDialog`, allowing `today` onward) + day count stepper (`1..30` days).
2. **Weekdays:**
   - 7 circular day-of-week toggle buttons ordered by `WeekFields.of(locale).firstDayOfWeek` (`48.dp × 48.dp` targets) with quick `"Weekdays (Mon–Fri)"` preset.
   - Duration selector: `1 week`, `2 weeks`, `4 weeks` (materializing matching dates from `startDate` onward, capped at `30` dates).
3. **Single day:**
   - Direct date selection (`Today`, `Tomorrow`, or Material 3 `DatePickerDialog`).

- **Save button behavior:**
  - Enabled when `description.trim().isNotEmpty()` and `resolvedDates.isNotEmpty()`.
  - Displays the count clearly when planning multiple days (e.g., `"Save (7)"` or preview text `"Saves 7 planned meals: Nov 22 – Nov 28"`).
  - Returns to `LogScreen` showing an Undo snackbar (`"Planned 7 meals · Undo"` or `"Meal planned · Undo"`); tapping **Undo** deletes all rows with that `batchId`.

### 3.4 Reuse Recent Meals

- Queries up to `12` distinct most-recent food descriptions across `items` (`type = 'FOOD'`) and `planned_meals` (case-insensitive deduplication preserving the most recent casing, ordered by recency) on `Dispatchers.IO`.
- Displayed as a horizontally scrollable row of compact `SuggestionChip`s beneath the description field (plus an optional `"More recent…"` sheet if needed).
- Tapping a chip fills `description` (and, if the user hasn't manually changed `slot`, infers the slot from the reused meal's historical slot/time).

---

## 4. Natural-Language Quick Input (100% On-Device)

Users MAY type a natural-language planning phrase such as:

- `"granola, frozen blueberries, and greek yogurt for breakfast next 7 days"`
- `"chicken salad for lunch Mon-Fri"`
- `"oatmeal tomorrow breakfast at 7:30am"`
- `"pasta for dinner Friday"`

### 4.1 Tier 1: Deterministic Local Parser (`MealPlanTextParser` — Always Available)

Runs synchronously/on `Dispatchers.Default` in `< 5 ms` on **every device** (no NPU or model required):

```kotlin
data class ParsedMealPlanDraft(
    val description: String?,
    val slot: MealSlot?,
    val plannedTime: LocalTime?,
    val schedule: PlannedScheduleSpec?,
    val confidence: ParseConfidence // HIGH, PARTIAL, LOW
)
```

Supported patterns (case-insensitive, English v1 with clean separation for future locale packs):

- **Meal slots:** `breakfast`, `morning snack`, `lunch`, `afternoon snack`, `dinner` (and common aliases like `supper`).
- **Relative spans:** `today`, `tomorrow`, `next N days` / `for N days` / `for the next N days` (`1..30`), `this week`, `next week`.
- **Weekdays:** `weekdays` (`Mon–Fri`), `weekends` (`Sat–Sun`), individual day names (`Monday`/`Mon` … `Sunday`/`Sun`), lists (`Mon, Wed, Fri`), and ranges (`Mon-Fri`, `Monday through Friday`), with optional `"for N weeks"` (`1..4`).
- **Explicit times:** `at 8am`, `at 7:30 am`, `at 18:30`.
- **Description extraction:** Strips matched slot/date/time clauses and connector filler (`"is going to be"`, `"are going to be"`, `"for"`, `"every"`, `"on"`), trims punctuation, and preserves the food description cleanly (e.g., `"Granola, frozen blueberries, and greek yogurt"`).

**Start-date rule for `"next N days"`:**

- If the user says `"next 7 days"` for `Breakfast`:
  - If the current local time is **before or within 1 hour of** that slot's time (e.g., before `09:00` for `08:00` Breakfast), starts on **`today`** (`today .. today + 6`).
  - If that slot has already passed today (e.g., it's `11:30 PM` when planning Breakfast for the next 7 days), starts on **`tomorrow`** (`tomorrow .. tomorrow + 6`).
  - The resolved start and end dates MUST always be displayed explicitly in the live preview so the user can adjust the start date in one tap if they prefer otherwise.

### 4.2 Tier 2: Optional On-Device Gemma Fallback (NPU Devices with Model Ready)

When [`GemmaModelDownloader`](../app/src/main/java/fyi/morsel/data/ai/GemmaModelDownloader.kt) reports `Ready` and Tier 1 returns `ParseConfidence.LOW` or `PARTIAL`:

- Offers an explicit `"Parse with Gemma"` chip (or runs on tapping the Quick Input submit arrow) using the existing single-owner LiteRT-LM `Engine` (`ThinkingConfig(enableThinking = false)`, `maxOutputToken = 160`, `temperature = 0.1`, text-only ephemeral `Conversation` closed in `finally`).
- **System prompt contract:** Passes today's civil date (`YYYY-MM-DD`), weekday, and device time (never past meals or user history!) and requests a single JSON object `{description, slot, time, mode, startDate, dayCount, weekdays, weekCount}`.
- **Mandatory user confirmation:** Parsed output ALWAYS populates the structured `PlanMealScreen` fields for visual inspection and editing—it MUST NEVER auto-save without the user tapping **Save**.
- **Zero plaintext disk leakage:** Prompts and responses stay strictly in memory, matching [`on-device-ai.md`](./on-device-ai.md).

---

## 5. Encrypted Database Schema & Migration

All planned meals MUST reside in SQLCipher-encrypted `databases/morsel.db` (`PRAGMA secure_delete = ON`, `PRAGMA temp_store = MEMORY`, `TRUNCATE` journal mode).

### 5.1 `planned_meals` Table

Added via an additive, lossless Room migration (`MIGRATION_<V>_<V+1>` from the current `MorselDatabase` version at implementation time, preserving all existing `items`, `item_photos`, `item_drafts`, `saved_places`, and `signal_events` rows):

| Column              | SQLite Type | Constraints / Notes                                                                       |
| ------------------- | ----------- | ----------------------------------------------------------------------------------------- |
| `id`                | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                      |
| `uuid`              | `TEXT`      | `NOT NULL`, `UNIQUE` (`idx_planned_meals_uuid`)                                           |
| `batch_id`          | `TEXT`      | Nullable, indexed (`idx_planned_meals_batch_id`)                                          |
| `planned_date`      | `TEXT`      | `NOT NULL` (ISO-8601 `"YYYY-MM-DD"`)                                                      |
| `slot`              | `TEXT`      | `NOT NULL` (`'BREAKFAST'`, `'MORNING_SNACK'`, `'LUNCH'`, `'AFTERNOON_SNACK'`, `'DINNER'`) |
| `planned_time`      | `TEXT`      | Nullable (ISO-8601 `"HH:mm"`)                                                             |
| `description`       | `TEXT`      | `NOT NULL`                                                                                |
| `status`            | `TEXT`      | `NOT NULL DEFAULT 'PLANNED'` (`'PLANNED'`, `'LOGGED'`, `'SKIPPED'`)                       |
| `logged_item_id`    | `INTEGER`   | Nullable, `FOREIGN KEY(logged_item_id) REFERENCES items(id) ON DELETE SET NULL`           |
| `logged_as_planned` | `INTEGER`   | Nullable (`0` or `1`)                                                                     |
| `created_at`        | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                             |
| `updated_at`        | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                             |

**Indices:**

- `idx_planned_meals_uuid(uuid)` (`UNIQUE`)
- `idx_planned_meals_date_status(planned_date, status)` — fast Home calendar projection and notification slot lookup.
- `idx_planned_meals_batch_id(batch_id)` — fast batch Undo deletion.
- `idx_planned_meals_logged_item_id(logged_item_id)` — supports Room FK indexing and item-delete handling.

### 5.2 Privacy & Storage Reset Alignment

- **Keyboard & autofill privacy:** Description inputs in `PlanMealScreen` (both Quick Input and Description fields) MUST apply Morsel's `IncognitoTextInput` modifier (`KeyboardOptions` incognito flags + `autofill = None`).
- **No `SavedStateHandle` plaintext:** `PlanMealViewModel` MUST NOT persist meal descriptions in `SavedStateHandle` IPC Bundles. Navigation arguments (`PlanMealRoute`, `CaptureRoute`, `EditorRoute`) pass only opaque IDs (`plannedMealId: Long?`, `initialDate: String?`, `initialSlot: MealSlot?`), never plaintext meal descriptions!
- **Storage reset cleanup:** `EncryptedStorage.reset()` wipes `morsel.db`, automatically removing all `planned_meals`.
- **Zero new permissions / zero network calls:** `verifyReleaseManifestPrivacy` remains unchanged.

---

## 6. Integrations with Meal Notifications & Signals

### 6.1 Meal Notifications Integration (`meal-notifications.md`)

1. **Strict lock-screen privacy preserved:**
   - Notifications posted by `MealReminderNotifications` MUST continue to use **generic copy only** (e.g., `"Time to log your breakfast."`) and `NotificationCompat.VISIBILITY_PRIVATE`.
   - Planned meal descriptions MUST NEVER appear in notification titles, bodies, or action labels (protecting privacy on lock screens, smartwatches, and notification history).
2. **Smart suppression unchanged:**
   - `ItemDao.hasFoodConsumedBetween(...)` continues to query ONLY `items` (`type = 'FOOD'`). Having a `PLANNED` breakfast MUST NOT suppress the breakfast reminder.
3. **Deep-link check-off & prefill:**
   - When the user taps a Meal Notification (`MealReminderNotifications.EXTRA_OPEN_LOG_FOOD` carrying `slot: MealReminderSlot`), `MainActivity` / `MorselApp` checks `PlannedMealRepository.getNextPlannedForDateAndSlot(today, slot)` off the main thread.
   - If a `PLANNED` meal exists for that slot today:
     - Launches `CaptureRoute(itemType = FOOD, plannedMealId = plan.id)` (or `EditorRoute(plannedMealId = plan.id)` if no camera/photo store), displaying a non-intrusive top banner on capture/editor: `"Planned for Breakfast: Granola, frozen blueberries, and greek yogurt"` with a 1-tap **`Log now`** shortcut (skips photo and saves immediately) alongside taking a photo or editing the prefilled description.
   - If no `PLANNED` meal exists for that slot today, behavior is 100% identical to existing [`meal-notifications.md`](./meal-notifications.md).

### 6.2 Signals Integration (`signals.md`)

When both Meal Planning and [`Signals`](./signals.md) are implemented:

1. **New non-PII `SignalEventType` entries** (zero meal descriptions stored):
   - `MEAL_PLAN_CREATED`: `item_type = 'FOOD'`, `slot_id = slot`, `count_value = batchSize (1..30)`, `entry_source = 'FORM' | 'QUICK_INPUT_DETERMINISTIC' | 'QUICK_INPUT_AI' | 'REUSE_RECENT'`.
   - `PLANNED_MEAL_LOGGED`: `item_type = 'FOOD'`, `slot_id = slot`, `entry_source = 'ONE_TAP' | 'EDITOR_WITH_PHOTO' | 'NOTIFICATION_DEEP_LINK'`, `bool_flag = 1 if loggedAsPlanned else 0`.
   - `PLANNED_MEAL_SKIPPED`: `item_type = 'FOOD'`, `slot_id = slot`.
2. **Plan Follow-Through Signal Card (conditional in `SignalsScreen`):**
   - Shown only when `>= 1` planned meal falls on `plannedDate <= today` within the selected window (`7d` / `30d` / `90d`).
   - Deterministic metrics computed from `planned_meals` (requires `>= 3` resolved/past planned meals for percentages):
     - **Followed through:** `loggedCount / totalPastOrResolvedPlanned` (`%` logged, broken down into **As planned** vs. **Changed**).
     - **Skipped / unlogged:** count and share shown neutrally (no red/warning styling).
     - **Most consistent planned slot:** e.g., `"Breakfast plans logged 6/7 days"`.

---

## 7. Accessibility

- Planned meal cards MUST clearly announce their planned status in TalkBack semantics (e.g., `"Planned Breakfast, 8:00 AM: Granola, frozen blueberries, and greek yogurt"`), distinct from logged items, and MUST NOT rely on dashed borders or color alone.
- All interactive controls (`Plan meal` FAB menu item, 1-tap `Log` check button, `Log with photo`, `Skip`, Quick Input submit button, `Reuse recent` chips, meal slot chips, connected `Span | Weekdays | Single day` toggle buttons, day-of-week circles, day-count `−`/`+` steppers) MUST meet `48.dp × 48.dp` touch targets and WCAG AA contrast.
- Future planned cards in `DAY` view MUST expose custom accessibility actions (`"Log meal"`, `"Log with photo"`, `"Skip"`, `"Delete planned meal"` as appropriate for today vs. future dates).
- All dates, weekday orders, and times MUST respect `LocalLocale.current.platformLocale` and 12h/24h system clock preferences.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) across all new UI flows.

---

## 8. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `MealPlanTextParserTest`:
     - Parses `"granola, frozen blueberries, and greek yogurt for breakfast next 7 days"` into exact description, `MealSlot.BREAKFAST`, and 7 consecutive dates.
     - Verifies `"next 7 days"` starts on `today` when before/near slot time and `tomorrow` after slot time has passed.
     - Parses weekday expressions (`"Mon-Fri"`, `"weekdays for 2 weeks"`, `"Mon, Wed, Fri"`), single dates (`"tomorrow"`, `"Friday"`), explicit times (`"at 7:30am"`, `"at 18:00"`), and all 5 slots.
     - Caps batch length at `30` dates and returns `ParseConfidence.LOW` without hallucinating on ambiguous input.
   - `PlannedMealScheduleCalculatorTest`:
     - Generates exact `LocalDate` lists for `Span`, `Weekdays` (across locale week starts and month/year boundaries), and `SingleDay` modes.
   - `PlanMealViewModelTest`:
     - Creates single and multi-day batches, persists `batchId`, enforces blank-description validation, supports Reuse Recent selection, and integrates optional Gemma fallback without auto-saving.
   - `LogViewModelPlanningTest`:
     - Future planned meals project above `today` in `DAY`, `WEEK`, and `MONTH` views while initial anchor stays on `today`.
     - 1-tap `Log` atomically creates `LogItem` and marks `PlannedMeal` `LOGGED`; Undo reverts both atomically.
     - `Skip` and `Delete` with Undo restore `PLANNED` cleanly.
     - Yesterday unlogged plans appear for catch-up; plans older than 1 day are hidden from historical timeline rows.
     - `Drinks` filter hides planned meals; `All` and `Food` show them.
   - `EditorViewModelPlanningTest`:
     - Prefills description from `plannedMealId`, marks `LOGGED` with accurate `loggedAsPlanned` (`true` when unchanged, `false` when edited), and leaves plan `PLANNED` if editor is discarded.
   - `MealPlanSignalsTest`:
     - Verifies plan follow-through metrics (as-planned vs. edited vs. skipped) and confirms `PLANNED` rows never alter meal-timing consistency or eating-window metrics.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `MorselDatabaseMigrationTest`: verifies lossless migration adding `planned_meals` and indices while preserving all existing tables and enforcing `ON DELETE SET NULL` on `logged_item_id`.
   - `MealPlanningUiTest` (with `composeRule.enableAccessibilityChecks()`):
     - End-to-end flow: FAB → `Plan meal` → enter `"Granola, frozen blueberries, and greek yogurt"` for Breakfast over Next 7 days → Save → verify Undo snackbar, today's planned card, and future days above today in `DAY`, `WEEK`, and `MONTH` views.
     - 1-tap `Log` converts today's planned card into a logged food item; Undo restores the planned card.
     - `Log with photo / edit` prefills `EditorScreen` and marks the planned meal logged upon save.
     - Notification deep-link with a matching planned meal prefills capture/editor without putting plan text in the notification.
   - `EncryptedStorageAndroidTest`: verifies `EncryptedStorage.reset()` removes all `planned_meals` and verifies `SavedStateHandle` / navigation routes carry only opaque IDs, never plaintext descriptions.
3. **Static & privacy verification:**
   - `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
