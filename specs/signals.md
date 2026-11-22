# Signals Specification

## 1. Purpose, Scope, and Principles

This specification defines the **Signals** feature for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Signals gives users private, deterministic visibility into their eating, drinking, and logging habits—such as how consistently they eat meals, their daily eating window, logging cadence, drink spacing, dining places, and logging behavior—by combining:

1. **Derived log signals** computed directly from encrypted `items`, `item_photos`, and `saved_places`, and
2. **Local action signals** recorded from lightweight, non-PII user interaction events in an encrypted `signal_events` table.

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, and privacy invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`meal-notifications.md`](./meal-notifications.md), and [`on-device-ai.md`](./on-device-ai.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **100% local, zero cloud telemetry:** All event collection, aggregation, and visualization MUST execute entirely on-device. Signals MUST NEVER transmit metrics, events, or usage counts over the network and MUST NOT integrate any third-party analytics SDK.
2. **Encrypted at rest, zero plaintext leakage:** Recorded action events MUST reside inside the SQLCipher-encrypted database (`databases/morsel.db`) and MUST NOT store meal descriptions, photo filenames, place labels, addresses, or GPS coordinates. Unencrypted `SharedPreferences` MUST store only non-sensitive Signals settings.
3. **Purely deterministic & transparent math:** All v1 Signals MUST be computed with deterministic, reproducible statistics (no AI/LLM summarization, no opaque black-box scores). Every metric card MUST clearly communicate its sample size and calculation method, and MUST refuse to compute misleading summaries when insufficient data exists.
4. **Calm, non-judgmental habit reflection:** Consistent with [`item-logging.md`](./item-logging.md), Signals MUST NOT introduce calorie counting, macro targets, hydration volume goals, or guilt-inducing red-alert "broken streak" copy. Metrics describe observed patterns neutrally.
5. **Zero unused telemetry:** Every recorded `SignalEventType` MUST directly power a visible user-facing metric on `SignalsScreen`. Morsel MUST NOT collect hidden behavioral telemetry.
6. **Non-blocking & user-controlled:** Recording action events MUST execute asynchronously off the main thread (`StrictMode`-safe) and MUST NEVER delay or fail a user's save, capture, or notification flow. Users MAY pause action event recording or clear recorded action history at any time without affecting their logged items.

---

## 2. Navigation & User Interface

### 2.1 Settings Screen Entry Point (`SettingsScreen`)

[`SettingsScreen`](../app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) MUST add a **Signals** navigation row linking to `SignalsRoute` (`launchSingleTop = true`):

```text
+--------------------------------------------------+
| <-  Settings                                     |
|--------------------------------------------------|
|  [chart]  Signals                             >  |
|           Meal consistency, rhythm & habits      |
|  ──────────────────────────────────────────────  |
|  [bell]   Meal notifications                  >  |
|           Off                                    |
|  ──────────────────────────────────────────────  |
|  [spark]  On-device AI                        >  |
|           Ready · Gemma 4 E2B                    |
+--------------------------------------------------+
```

- **Supporting summary text:**
  - Concise, non-sensitive summary string (e.g., `"Meal consistency, rhythm & habits"`, or `"Action recording paused"` if the user paused action collection).
  - MUST NOT expose private habit numbers or meal descriptions inside `SettingsScreen` list summaries if not needed, keeping Settings fast and clean.
- Tapping the row navigates to `SignalsRoute` (`launchSingleTop = true`).

### 2.2 Signals Screen (`SignalsScreen`)

```text
+--------------------------------------------------+
| <-  Signals                              [tune]  |
|--------------------------------------------------|
|  [ 7 days | 30 days (selected) | 90 days ]       |  <- M3 connected toggle buttons
|--------------------------------------------------|
|  ┌────────────────────────────────────────────┐  |
|  │ Meal timing consistency                (i) │  |
|  │ Consistent · 78/100                        │  |
|  │                                            │  |
|  │ Breakfast   8:15 AM   ±18 min  [••|••   ]  │  |
|  │ Lunch      12:30 PM   ±25 min  [  •|••• ]  │  |
|  │ Dinner      6:45 PM   ±32 min  [  •|••••]  │  |
|  │                                            │  |
|  │ Weekends trend +40 min later than weekdays │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Daily eating window                    (i) │  |
|  │ 10h 30m median span                        │  |
|  │ First food 8:15 AM · Last food 6:45 PM     │  |
|  │ [     ████████████████████       ] 4a–4a   │  |
|  │ Overnight gap: 13h 30m · Late nights: 2/24 │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Logging rhythm                         (i) │  |
|  │ 24 of 30 days logged (80%)                 │  |
|  │ Current run: 6 days · Longest: 11 days     │  |
|  │ Avg 3.1 meals/day · 72% with photos        │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Food & drink cadence                   (i) │  |
|  │ 74 food · 48 drinks                        │  |
|  │ Avg 2.0 drinks/active day · ~3h 40m apart  │  |
|  │ Morning 45% · Afternoon 35% · Evening 20%  │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Places & dining habits                 (i) │  |
|  │ 64% of items have a place                  │  |
|  │ 1. Home                      38 (48%)      │  |
|  │ 2. Blue Bottle Coffee        12 (15%)      │  |
|  │ 3. Work Cafeteria            10 (13%)      │  |
|  │ Primary place 48% · Out 52%                │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Logging habits                         (i) │  |
|  │ Median log delay: 4 min (84% in the moment)│  |
|  │ Capture: 71% camera · 21% text · 8% notif  │  |
|  │ Reminders: 14 tapped → 11 logged · 9 auto- │  |
|  │            skipped (already ate)           │  |
|  │ On-device AI: 88% kept · 1.9s median       │  |
|  └────────────────────────────────────────────┘  |
+--------------------------------------------------+
```

#### Time-Range Selector

- Uses Material 3 Expressive connected toggle buttons (`ButtonGroupDefaults.connected*` + `ToggleButton`), consistent with Morsel's filter and editor controls:
  - `7 days`
  - `30 days` (default)
  - `90 days`
- Changing the window recalculates all cards immediately off the main thread and persists the selected window in `SignalsPreferencesStore`.
- All date windows are inclusive of today in the user's current `ZoneId` (e.g., `30 days` covers `[today - 29 days, today]`).

#### Empty & Low-Data States

- **No logged items at all:** Displays a calm empty state explaining that Signals populate automatically as the user logs meals and drinks, with no empty charts or `0/100` scores.
- **Per-card minimum sample thresholds:** Individual cards that lack enough data in the selected window MUST display a concise, helpful threshold message (e.g., `"Log at least 3 days of meals to see timing consistency"` or `"Tag places on items to see dining habits"`) rather than rendering misleading statistics or `NaN`/`0` values.
- **Conditional subsections in Logging habits:**
  - The **Reminders** subsection MUST appear only when the user has meal reminders enabled or at least `1` reminder event in the selected window.
  - The **On-device AI** subsection MUST appear only when at least `1` AI prefill event exists in the selected window.
  - If action event collection is paused AND no events exist in the window, the card displays a subtle `"Action recording is paused"` state with a link to re-enable it in Signal settings.

#### Transparency ("How this is calculated")

- Each card includes an info icon button (`48.dp × 48.dp`) that opens a `ModalBottomSheet` explaining in plain language:
  - What data the metric uses (logged items vs. local action events),
  - How the statistic is computed (e.g., median time, MAD spread, logical 4:00 AM day boundary), and
  - Confirmation that all calculations happen locally on-device.

#### Signal Settings Sheet (`[tune]` Action in Top Bar)

Tapping the settings/tune action in `SignalsScreen`'s `TopAppBar` opens a `ModalBottomSheet` with:

1. **Record logging actions** (`Switch`, default `ON`): controls whether `SignalEventCollector` writes new rows to `signal_events`. Turning it off pauses new event recording while keeping derived item metrics active.
2. **Late-night threshold** (hour selector, default `9:00 PM` / `21:00`, selectable `19:00..23:00` in 1-hour steps): adjusts the cutoff used by the **Daily eating window** late-night metric.
3. **Clear recorded actions** (destructive text button with confirmation dialog `"Clear recorded action history?"`): deletes all rows in `signal_events` while leaving all logged `items`, `item_photos`, and `saved_places` completely untouched.

---

## 3. Architecture & Data Model

### 3.1 Two-Layer Hybrid Design

Signals separates data into two complementary sources inside `morsel.db`:

| Layer                  | Source Tables                               | Purpose                                                                                                                               |
| ---------------------- | ------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| **Derived Log Layer**  | `items`, `item_photos`, `saved_places`      | Meal timing consistency, eating window, logging rhythm, food/drink cadence, places & dining habits. Retroactively covers all history! |
| **Action Event Layer** | `signal_events` (new encrypted Room entity) | Ephemeral interaction facts not reconstructible from `items` alone: entry path, undo/edit rates, reminder conversions, AI assist use. |

- Derived metrics react automatically via Room `Flow`s whenever the user adds, edits, or deletes an item—so fixing a backdated meal time immediately updates meal consistency and eating window without drift or stale aggregates.
- Action events are append-only, strictly typed, and decoupled from free-text content so they cannot leak user text.

### 3.2 Encrypted Database Schema & Migration (`MorselDatabase` `version = 3`)

`MorselDatabase` MUST bump from `version = 2` to `version = 3` via a deterministic `MIGRATION_2_3` adding the `signal_events` table.

#### `signal_events`

| Column               | SQLite Type | Constraints / Notes                                                                               |
| -------------------- | ----------- | ------------------------------------------------------------------------------------------------- |
| `id`                 | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                              |
| `event_type`         | `TEXT`      | `NOT NULL` (stable `SignalEventType` enum name, never ordinal)                                    |
| `occurred_at`        | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                                     |
| `utc_offset_minutes` | `INTEGER`   | `NOT NULL` (device local UTC offset in minutes at capture time, e.g., `-360`)                     |
| `item_type`          | `TEXT`      | Nullable (`'FOOD'` or `'DRINK'`)                                                                  |
| `entry_source`       | `TEXT`      | Nullable (stable enum token such as `'CAMERA_FIRST'`, `'TEXT_FIRST'`, `'NOTIFICATION_DEEP_LINK'`) |
| `slot_id`            | `TEXT`      | Nullable (`MealReminderSlot` name such as `'BREAKFAST'`, `'LUNCH'`, `'DINNER'`)                   |
| `duration_ms`        | `INTEGER`   | Nullable (non-negative milliseconds, e.g., log delay or AI inference duration)                    |
| `count_value`        | `INTEGER`   | Nullable (non-negative integer, e.g., attached photo count `0..5`)                                |
| `bool_flag`          | `INTEGER`   | Nullable (`0` or `1`, event-specific boolean semantics defined in Section 4)                      |

**Indices:**

- `idx_signal_events_occurred_at(occurred_at)` — supports fast window queries and retention pruning.
- `idx_signal_events_type_occurred_at(event_type, occurred_at)` — supports targeted event counts.

**Strict Schema Privacy Invariant:**

- `signal_events` MUST NOT contain any free-text column (`description`, `notes`, `label`, `address`, `json`), photo filename, or geographic coordinate.
- Because `signal_events` lives in `databases/morsel.db`, it automatically inherits SQLCipher 4 AES-256-CBC + HMAC-SHA512 encryption, `PRAGMA secure_delete = ON`, `PRAGMA temp_store = MEMORY`, and `TRUNCATE` journal mode.

### 3.3 Retention & Compaction

- To keep `morsel.db` compact over multi-year use, `SignalEventRepository` MUST prune rows from `signal_events` that are:
  1. Older than `365 days` (`occurred_at < now - 365d`), OR
  2. Beyond a rolling cap of `50,000` most recent rows.
- Pruning MUST run off the main thread (`Dispatchers.IO`) opportunistically (at most once per 24 hours, triggered on app startup/background maintenance or after event writes), never blocking UI startup.
- Because `PRAGMA secure_delete = ON` is active, deleted rows are zeroed on disk.

### 3.4 Signals Preferences (`SignalsPreferencesStore`)

Stored in app-private `SharedPreferences` (`morsel_signals_prefs`), accessed strictly off the main thread (`Dispatchers.IO`, matching `SharedPreferencesMealReminderStore` and `SharedPreferencesAiPreferencesStore`):

```kotlin
data class SignalsPreferences(
    val actionCollectionEnabled: Boolean = true,
    val selectedWindowDays: Int = 30,
    val lateNightHour: Int = 21
)
```

- Allowed `selectedWindowDays` values: `7`, `30`, `90` (invalid values normalize to `30`).
- Allowed `lateNightHour` values: `19..23` (invalid values normalize to `21`).
- MUST NEVER store derived metrics, habit scores, meal times, or event counts in `SharedPreferences`.

---

## 4. Action Event Taxonomy & Collector Contract

### 4.1 Event Definitions (`SignalEventType`)

Every event type is persisted using its stable string name:

| `SignalEventType`            | Trigger Site                                 | `item_type`      | `entry_source`                                           | `slot_id` | `duration_ms`                              | `count_value`      | `bool_flag`                               |
| ---------------------------- | -------------------------------------------- | ---------------- | -------------------------------------------------------- | --------- | ------------------------------------------ | ------------------ | ----------------------------------------- |
| `ITEM_SAVED`                 | New item persisted in `EditorViewModel`      | `FOOD` / `DRINK` | `CAMERA_FIRST` / `TEXT_FIRST` / `NOTIFICATION_DEEP_LINK` | `null`    | `max(0, createdAt - consumedAt)` (clamped) | photo count `0..5` | `1` if `location != null`, else `0`       |
| `ITEM_EDITED`                | Existing item saved in `EditorViewModel`     | `FOOD` / `DRINK` | `null`                                                   | `null`    | `null`                                     | photo count `0..5` | `1` if `consumedAt` changed, else `0`     |
| `ITEM_DELETED`               | Item deleted (`LogViewModel` / `Editor`)     | `FOOD` / `DRINK` | `null`                                                   | `null`    | `null`                                     | `null`             | `null`                                    |
| `ITEM_DELETE_UNDONE`         | Undo snackbar tapped                         | `FOOD` / `DRINK` | `null`                                                   | `null`    | `null`                                     | `null`             | `null`                                    |
| `REMINDER_FIRED`             | `MealReminderReceiver` posts notification    | `FOOD`           | `null`                                                   | slot enum | `null`                                     | `null`             | `1` if exact alarm, `0` if inexact        |
| `REMINDER_SUPPRESSED`        | `MealReminderReceiver` skips (90m food rule) | `FOOD`           | `null`                                                   | slot enum | `null`                                     | `null`             | `null`                                    |
| `REMINDER_TAPPED`            | `MainActivity` opens deep-link from notif    | `FOOD`           | `null`                                                   | slot enum | `null`                                     | `null`             | `null`                                    |
| `AI_PREFILL_GENERATED`       | `GemmaPhotoAnalyzer` returns suggestion      | `FOOD` / `DRINK` | `null`                                                   | `null`    | inference latency (ms)                     | photos analyzed    | `1` if auto-prefill, `0` if manual        |
| `AI_PREFILL_CANCELLED`       | In-flight AI job cancelled                   | `FOOD` / `DRINK` | `null`                                                   | `null`    | elapsed ms before cancel                   | `null`             | `1` if cancelled by typing, `0` if button |
| `AI_PREFILL_OUTCOME`         | Item saved after AI prefilled description    | `FOOD` / `DRINK` | `AI_ACCEPTED_UNCHANGED` / `AI_EDITED` / `AI_CLEARED`     | `null`    | `null`                                     | `null`             | `1` if auto-prefill, `0` if manual        |
| `AI_TYPE_SUGGESTION_OUTCOME` | User taps or dismisses Food/Drink AI chip    | `FOOD` / `DRINK` | `null`                                                   | `null`    | `null`                                     | `null`             | `1` if accepted, `0` if dismissed         |

### 4.2 Collector Contract (`SignalEventCollector`)

```kotlin
interface SignalEventCollector {
    fun record(event: SignalEventDraft)
}
```

1. **Fire-and-forget async writes:** `record(...)` launches onto an application-owned `CoroutineScope(SupervisorJob() + ioDispatcher)` so callers on the UI thread return immediately without disk I/O.
2. **Collection gate:** Before writing, checks `SignalsPreferencesStore.read().actionCollectionEnabled` (cached in memory via `StateFlow`); when `false`, `record(...)` is an immediate no-op.
3. **Fail-safe error isolation:** Database exceptions (e.g., locked device, storage full, uninitialized key) MUST be caught and logged without crashing or blocking the primary user action.
4. **Locked-device rule (`AndroidKeyStore` `unlockedDeviceRequired = true`):**
   - `MealReminderReceiver` MAY fire while the device is locked. If `morsel.db` cannot be opened while locked, `REMINDER_FIRED` / `REMINDER_SUPPRESSED` recording MUST be skipped cleanly—Morsel MUST NEVER stage or buffer events in unencrypted files or `SharedPreferences` for later flush.
   - `REMINDER_TAPPED` runs inside `MainActivity` after device unlock, so tap events always record cleanly.
5. **Log-delay clamping:** `ITEM_SAVED.duration_ms` MUST clamp negative values (`consumedAt` set slightly in the future) to `0L` and cap extreme outliers at `30 days` (`2_592_000_000L` ms) to prevent arithmetic overflow.
6. **Deep-link attribution:** When a notification deep link (`EXTRA_OPEN_LOG_FOOD`) launches `CaptureRoute` / `EditorRoute`, the navigation argument carries `entrySource = SignalEntrySource.NOTIFICATION_DEEP_LINK` (an enum token, never plaintext) so the resulting `ITEM_SAVED` event attributes cleanly to the notification flow.

---

## 5. Deterministic Signal Computations (`SignalsCalculator`)

All metric calculations MUST live in a pure Kotlin calculator (`SignalsCalculator`) with zero Android framework dependencies, accepting:

- `items: List<LogItem>` (queried for `[windowStart - 1 day, windowEnd + 1 day]` to cover logical day boundaries cleanly)
- `events: List<SignalEvent>` (queried for `[windowStart, windowEnd]`)
- `reminderSchedule: MealReminderSchedule`
- `savedPlaces: List<SavedPlace>`
- `preferences: SignalsPreferences`
- `zoneId: ZoneId`
- `now: Instant`

### 5.1 Logical Eating Day & Time-Zone Normalization

- Each `consumedAt: Instant` is projected to `ZonedDateTime` in the user's current `zoneId`.
- **Logical eating day (`DAY_ROLLOVER_HOUR = 4` / `04:00` local time):**
  - Entries between `00:00` and `03:59` belong to the **previous** logical eating day for **Daily eating window** and **Late-night eating** calculations, mapped to extended minutes-since-midnight `1440..1679` (`24:00..27:59`).
  - This prevents a `12:30 AM` late-night snack from corrupting "first meal of the day" or looking like an early breakfast.
  - Standard calendar dates (`LocalDate` in `zoneId`) are used for **Logging rhythm** active-day counts so they match the Home calendar screen 1-for-1.
- **Robust statistics:** All timing averages and spreads MUST use **median** and **Median Absolute Deviation (MAD)** (or interquartile range `Q1..Q3`) rather than arithmetic mean/standard deviation, so a single 3:00 PM travel lunch does not distort a whole month's consistency.
  - For a sorted list of values $x_1 \le \dots \le x_n$:
    - $\text{median}(x)$ is the middle value (or average of the two middle values for even $n$, rounded to nearest integer minute).
    - $\text{MAD}(x) = \text{median}(|x_i - \text{median}(x)|)$.

### 5.2 Signal 1: Meal Timing Consistency

Measures how consistently the user eats their main meals (`ItemType.FOOD`) at similar times each day.

#### Slot Assignment

Only `ItemType.FOOD` items are considered. Each logical day's food items are assigned to canonical meal slots using either:

1. **User-configured reminder anchors** (for each of `BREAKFAST`, `LUNCH`, `DINNER` that the user has enabled in `MealReminderSchedule`, with a `±2.5 hour` capture window around the configured time, resolving overlaps by nearest anchor), OR
2. **Default non-overlapping meal windows** (when a slot's reminder is disabled):
   - `Breakfast`: `04:00 – 10:59` (`240..659` min)
   - `Lunch`: `11:00 – 15:29` (`660..929` min)
   - `Dinner`: `15:30 – 22:59` (`930..1379` min)

- **Deduplication per day/slot:** If multiple food entries fall in the same slot on the same logical day (e.g., logging soup and a sandwich 10 minutes apart), take the **earliest** food item in that slot as that day's meal start time so multi-part meals do not inflate variance.
- **Minimum sample threshold:**
  - A slot is **active** only when it has `>= 3` days in the selected window.
  - Overall Meal Timing Consistency requires at least `1` active slot (`>= 3` meal days).

#### Per-Slot & Overall Metrics

For each active slot (`Breakfast`, `Lunch`, `Dinner`):

- `sampleDays: Int` — number of days with a meal in this slot.
- `medianMinuteOfDay: Int` — typical meal time.
- `madMinutes: Int` — typical timing spread (`±X min`).
- `q1MinuteOfDay: Int`, `q3MinuteOfDay: Int` — middle 50% time range for dot/range visualization.
- `slotScore: Int` (`0..100`):
  $$\text{slotScore} = \text{clamp}_{0..100}\left(\text{round}\left(100 - \frac{\max(0, \text{madMinutes} - 10)}{110.0} \times 100\right)\right)$$
  - `MAD <= 10 min` → `100`
  - `MAD == 20 min` → `91`
  - `MAD == 40 min` → `73`
  - `MAD == 65 min` → `50`
  - `MAD >= 120 min` → `0`
- **Overall Consistency Score (`0..100`):** Sample-weighted average of `slotScore` across active main slots (`Breakfast`, `Lunch`, `Dinner`).
- **Consistency Band:**
  - `85..100`: `Very consistent`
  - `65..84`: `Consistent`
  - `40..64`: `Somewhat variable`
  - `0..39`: `Irregular`
- **Weekday vs. Weekend Drift:**
  - Across active slots that have `>= 2` weekday (Mon–Fri) samples and `>= 2` weekend (Sat–Sun) samples, compute the sample-weighted average of `(weekendMedian - weekdayMedian)` in minutes.
  - Surfaced when `|driftMinutes| >= 15` (e.g., `"Weekends trend +40 min later than weekdays"` or `"Weekends trend 25 min earlier than weekdays"`); otherwise `"Weekday and weekend meal times are similar"`.

### 5.3 Signal 2: Daily Eating Window

Measures the span between the user's first and last food item each logical eating day (`04:00–03:59`).

- **Qualifying day:** A logical eating day with `>= 2` `FOOD` items.
- **Minimum sample threshold:** `>= 3` qualifying days in the selected window.
- **Metrics:**
  - `medianFirstFoodMinute: Int` — median of daily first food time.
  - `medianLastFoodMinute: Int` — median of daily last food time.
  - `medianWindowMinutes: Int` — median of daily `(lastFoodMinute - firstFoodMinute)` spans.
  - `medianOvernightGapMinutes: Int` — `max(0, 1440 - medianWindowMinutes)`.
  - `lateNightFoodDays: Int` / `foodActiveDays: Int` — number of logical days (among all days with `>= 1` food item) having at least one `FOOD` item at or after `preferences.lateNightHour:00` (including `00:00..03:59` extended minutes).

### 5.4 Signal 3: Logging Rhythm & Cadence

Measures how regularly the user records items in Morsel.

- **Minimum sample threshold:** `>= 1` item in the selected window.
- **Metrics:**
  - `activeDays: Int` and `windowDays: Int` (`7`, `30`, or `90`), plus `activeDayPercent: Int`.
  - `currentRunDays: Int` — consecutive calendar days ending on `today` (or `today - 1` if nothing is logged yet today, so mornings never show `0` prematurely) with `>= 1` logged item (computed across full history or bounded lookback so a 40-day run isn't artificially clipped in the `7d` view if desired—specifically, compute `longestRunInWindowDays` within the selected window and `currentRunDays` up to the window or 365d, clearly labeled).
  - `longestRunInWindowDays: Int` — longest consecutive run of active days within the selected window.
  - `longestGapDays: Int` — longest span of unlogged days strictly between the user's first logged day in the window and `today` (so a brand-new user who installed 3 days ago isn't penalized with a 27-day "gap").
  - `avgFoodPerActiveDay: Float` and `avgItemsPerActiveDay: Float`.
  - `photoRatePercent: Int` — percentage of items in the window with `photos.isNotEmpty()`.

### 5.5 Signal 4: Food & Drink Cadence

Measures daily food vs. drink counts and drink spacing without imposing hydration volume goals.

- **Minimum sample threshold:** `>= 1` item in the window for counts; `>= 3` drinks for time-of-day distribution; `>= 2` multi-drink days for median drink spacing.
- **Metrics:**
  - `foodCount: Int`, `drinkCount: Int`.
  - `daysWithDrinks: Int`, `avgDrinksPerActiveDay: Float` (drinks divided by active logging days).
  - `medianDrinkSpacingMinutes: Int?` — median gap between consecutive `DRINK` items on the same logical day (computed across all same-day consecutive drink pairs; `null` if fewer than `2` pairs).
  - **Drink time-of-day distribution:** Percentage of `DRINK` items in:
    - `Morning` (`04:00 – 11:59`)
    - `Afternoon` (`12:00 – 17:59`)
    - `Evening` (`18:00 – 03:59`)

### 5.6 Signal 5: Places & Dining Habits

Measures where the user tends to eat and drink using existing `ItemLocation` snapshots and [`PlaceKey`](../app/src/main/java/fyi/morsel/data/PlaceKey.kt).

- **Minimum sample threshold:** Shown whenever `totalItems > 0`; place breakdown requires `>= 1` item with `location != null`.
- **Metrics:**
  - `taggedItemCount: Int`, `taggedPercent: Int` (`taggedItemCount / totalItems`).
  - **Place grouping:** Group all location-tagged items in the window by `location.placeKey()`. Display each group using the most recently logged `location.label` for that key.
  - **Top places:** Up to `5` places sorted by item count descending (ties broken by most recent `consumedAt` descending, then label ascending), each reporting `displayLabel`, `count`, and `shareOfTaggedPercent`.
  - **Primary place vs. out split:**
    - If a `SavedPlace` or logged place has normalized label `"home"`, label the primary bucket `"Home"` vs. `"Other places"`.
    - Otherwise, use the `#1` most-logged place as `"Most frequent place (<label>)"` vs. `"Other places"` (only shown when `>= 2` distinct places exist).

### 5.7 Signal 6: Logging Habits (Action Signals)

Powered by `signal_events` (with a safe fallback for log delay using `createdAt - consumedAt` on `items` if desired, clearly preferring `ITEM_SAVED` events when present):

1. **Log timeliness** (requires `>= 3` `ITEM_SAVED` events, or falls back to `items` in window):
   - `medianLogDelayMinutes: Int` — median of `duration_ms / 60_000`.
   - `inTheMomentPercent: Int` — percentage logged within `<= 15 minutes` of `consumedAt`.
   - `retroactivePercent: Int` — `100 - inTheMomentPercent`.
2. **Capture flow mix** (requires `>= 3` `ITEM_SAVED` events):
   - Breakdown of `CAMERA_FIRST`, `TEXT_FIRST`, and `NOTIFICATION_DEEP_LINK` percentages.
3. **Edit & undo frequency** (subtle supporting stat when `>= 1` `ITEM_EDITED` or `ITEM_DELETE_UNDONE` event exists):
   - Count of items edited after saving and deletes undone.
4. **Reminder responsiveness** (shown only when `REMINDER_FIRED + REMINDER_SUPPRESSED + REMINDER_TAPPED > 0`):
   - `remindersTapped: Int` (`REMINDER_TAPPED`).
   - `loggedFromReminder: Int` (`ITEM_SAVED` with `entry_source == NOTIFICATION_DEEP_LINK`).
   - `remindersAutoSuppressed: Int` (`REMINDER_SUPPRESSED` — already logged food within 90 min).
5. **On-device AI assist** (shown only when `AI_PREFILL_GENERATED > 0`):
   - `aiPrefillsGenerated: Int` (`AI_PREFILL_GENERATED`).
   - `aiKeptPercent: Int` — `(AI_ACCEPTED_UNCHANGED + AI_EDITED) / totalOutcomes` (with breakdown of unchanged vs. edited vs. cleared/cancelled).
   - `medianAiLatencyMs: Long` — median of `AI_PREFILL_GENERATED.duration_ms`.

---

## 6. Privacy, Security & Storage Lifecycle Alignment

| Artifact                  | Location (app-private)                       | Protection & Backup Policy                                                              |
| ------------------------- | -------------------------------------------- | --------------------------------------------------------------------------------------- |
| Action event log          | `databases/morsel.db` (`signal_events`)      | SQLCipher 4 AES-256-CBC + HMAC-SHA512, `secure_delete = ON`, `TRUNCATE`, zero free-text |
| Signals settings          | `SharedPreferences` (`morsel_signals_prefs`) | Only `actionCollectionEnabled`, `selectedWindowDays`, `lateNightHour`; zero habit data  |
| Computed `SignalsUiState` | **RAM only** (`StateFlow` in ViewModel)      | Never persisted to disk, cache, or `SavedStateHandle` IPC Bundles                       |

- **Zero new permissions:** Signals MUST NOT add any Android manifest permission; `verifyReleaseManifestPrivacy` remains unchanged.
- **Zero network calls:** Signals MUST NOT perform any network request.
- **No `SavedStateHandle` leakage:** `SignalsViewModel` MUST NOT place computed metrics, place labels, or meal times into `SavedStateHandle`.
- **Storage reset cleanup (`EncryptedStorage.reset()`):**
  - Wipes `morsel.db` (removing `signal_events`) AND clears `morsel_signals_prefs` alongside `morsel_meal_reminders` and `morsel_ai_prefs`.
- **User-triggered `"Clear recorded actions"`:**
  - Executes `DELETE FROM signal_events` inside Room on `Dispatchers.IO`. Because `PRAGMA secure_delete = ON` is enforced, deleted records are overwritten on disk immediately.
- **Portable `.morsel` export compatibility:**
  - Derived signals transfer automatically whenever a user exports and imports their `.morsel` archive (since all `items`, `item_photos`, and `saved_places` are preserved).
  - Ephemeral `signal_events` are device-local behavioral telemetry and are intentionally excluded from `.morsel` export archives in v1.
- **StrictMode compliance:**
  - All `morsel_signals_prefs` reads/writes, `signal_events` inserts/deletes/prunes, and `SignalsCalculator` computations MUST execute off the main thread (`Dispatchers.IO` for I/O, `Dispatchers.Default` for aggregation).

---

## 7. Accessibility

- Every visual indicator (meal consistency strip/range plot, eating-window bar, drink time-of-day bar, place share bars) MUST provide a concise, meaningful TalkBack `contentDescription` summarizing the exact metric and values in natural language—never silent canvases or raw pixel descriptions.
- Visuals MUST NOT rely on color alone to distinguish slots, consistency bands, or time-of-day segments; always pair with text labels, icons, or distinct positional rows.
- Every interactive control (`SettingsScreen` row, `7d / 30d / 90d` connected toggle buttons, card info buttons, `[tune]` settings action, switches, confirmation buttons) MUST meet at least `48.dp × 48.dp` touch targets and WCAG AA contrast.
- All time displays MUST respect `LocalLocale.current.platformLocale` and 12-hour vs. 24-hour system clock settings via `DateTimeFormatting`.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) across `SettingsScreen -> SignalsScreen`, time-window switching, info bottom sheets, and the Signal settings sheet.

---

## 8. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `SignalsCalculatorTest`:
     - **Meal timing consistency:**
       - Exact median, MAD, Q1/Q3, slot score, composite score, and band transitions (`Very consistent`, `Consistent`, `Somewhat variable`, `Irregular`).
       - Multi-item meal deduplication (earliest item in slot per day wins).
       - Custom enabled `MealReminderSlot` anchors override default meal windows; disabled slots fall back to defaults.
       - Weekday vs. weekend drift detection (positive, negative, and negligible `< 15 min` drift).
       - Suppresses slot/overall score when `< 3` meal days exist.
     - **Daily eating window & logical day rollover:**
       - `00:30 AM` late-night snack attributes to the previous logical eating day (`1470` min) rather than appearing as early breakfast.
       - Correctly calculates median window, overnight gap, and late-night count across configurable `lateNightHour` thresholds (`19..23`) and DST spring-forward / fall-back dates.
     - **Logging rhythm:** Active days, current run (today vs. yesterday grace), longest run in window, longest gap excluding pre-first-log days, and photo attachment rate.
     - **Food & drink cadence:** Daily counts, average drinks per active day, same-day drink spacing median, and morning/afternoon/evening percentages.
     - **Places & dining habits:** `PlaceKey` deduplication (OSM element + labeled coordinates), top-5 ranking with tie-breaking, `"Home"` detection vs. primary place fallback, and untagged handling.
     - **Logging habits (action signals):** Log delay median + `<= 15 min` in-the-moment rate, capture source split, conditional reminder & AI subsections, and graceful behavior when `signal_events` is empty.
   - `SignalEventCollectorTest`:
     - Respects `actionCollectionEnabled = false` (no-op).
     - Clamps negative/huge `duration_ms` values.
     - Isolates DB exceptions without throwing to caller.
     - Pruning enforces both `365 days` age limit and `50,000` row cap.
   - `SignalsViewModelTest`:
     - Window switching (`7d`, `30d`, `90d`) updates UI state and persists preference.
     - Toggling `actionCollectionEnabled`, changing `lateNightHour`, and `"Clear recorded actions"` update state reactively.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `MorselDatabaseMigrationTest`: verifies lossless `MIGRATION_2_3` preserving all existing `items`, `item_photos`, `item_drafts`, and `saved_places` while creating `signal_events` and its indices.
   - `SignalsScreenTest` (with `composeRule.enableAccessibilityChecks()`):
     - Navigates `LogScreen -> SettingsScreen -> SignalsScreen`.
     - Verifies empty state, populated 6-card layout, connected `7d / 30d / 90d` window toggles, card `"How this is calculated"` sheet, and Signal settings sheet (pause toggle, late-night hour, clear recorded actions confirmation).
   - `EncryptedStorageAndroidTest`:
     - Verifies `EncryptedStorage.reset()` removes `signal_events` and clears `morsel_signals_prefs`.
     - Verifies no plaintext meal descriptions or place labels appear in `morsel_signals_prefs`.
3. **Static & privacy verification:**
   - `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
