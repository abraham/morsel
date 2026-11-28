# Goals Specification

## 1. Purpose, Scope, and Principles

This specification defines **SMART Goals** for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging application targeting `minSdk = 34` (Android 14+).

Goals lets users define concrete, measurable **SMART** habits—for example, `"Eat out at most twice per week"`, `"Eat breakfast at least 5 days per week"`, or `"Finish eating before 9:00 PM at least 5 days per week"`—and track calm, deterministic progress directly from their encrypted Morsel log (including the optional **Preparation** tag, stored as `Origin`, defined in [`item-logging.md`](./item-logging.md)).

This specification builds on and preserves every encryption, zero-plaintext-leakage, offline-first, calendar, AI, planning, and analytics invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-notifications.md`](./meal-notifications.md), [`on-device-ai.md`](./on-device-ai.md), [`signals.md`](./signals.md), and [`meal-planning.md`](./meal-planning.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Truly SMART, deterministically measured:** Every goal has an explicit **S**pecific rule, **M**easurable numeric target (`at most` or `at least`), **A**chievable baseline context from the user's own history, optional **R**elevant motivation note, and **T**ime-bound cadence (`Daily` or `Weekly`, with optional end date). Progress is computed purely deterministically from encrypted local records—never via opaque scores or AI guesswork.
2. **Built on explicit log data, zero guessing:** Dining-out and home-cooking goals evaluate the explicit optional **Preparation** flag (`Home made`, `Pre-made`, `Takeout`, `Dining out`; stored as `Origin`) defined in [`item-logging.md`](./item-logging.md)—never silently guessing from GPS coordinates.
3. **Pull-based & calm, zero nagging:** v1 Goals adds **zero notifications** and **zero new permissions**. Progress is visible on demand in `GoalsScreen`, summarized in `SignalsScreen`, and optionally pinned as compact, unobtrusive progress chips on `LogScreen`. Over-limit states use neutral, factual copy (`"3 of 2 max this week"`)—never guilt-tripping language or punitive alerts.
4. **No calorie, macro, or weight goals:** Consistent with [`item-logging.md`](./item-logging.md), Morsel Goals tracks behavioral eating, drinking, timing, preparation, and logging habits only.
5. **100% local, encrypted at rest:** All goal definitions, personal motivation notes, and keywords reside strictly inside SQLCipher-encrypted `databases/morsel.db`. Natural-language goal parsing executes 100% on-device.

---

## 2. Navigation & User Interface

### 2.1 Settings Screen Entry Point (`SettingsScreen`)

[`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) MUST add a **Goals** navigation row linking to `GoalsRoute` (`launchSingleTop = true`):

```text
+--------------------------------------------------+
| <-  Settings                                     |
|--------------------------------------------------|
|  [target] Goals                               >  |
|           2 active goals  (or "No goals yet")    |
|  ──────────────────────────────────────────────  |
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
  - `0` active goals: `"Set weekly or daily habit goals"` (or `"None active"`).
  - `>= 1` active goals: pluralized count (`"2 active goals"`)—never exposing sensitive goal text or failure counts in Settings.
- Tapping the row navigates to `GoalsRoute` (`launchSingleTop = true`).

### 2.2 Goals Screen (`GoalsScreen`)

```text
+--------------------------------------------------+
| <-  Goals                                [ + ]   |
|--------------------------------------------------|
|  Active                                          |
|  ┌────────────────────────────────────────────┐  |
|  │ Eat out at most twice per week        [pin]│  |
|  │ 1 of 2 max this week · 4 days left         │  |
|  │ [███████████───────────]  On track         │  |
|  │ Counts: Dining out, Takeout                │  |
|  │ Last 4 wks:  [✓] [✓] [·] [●]               │  |
|  │ Note: 2 meals this week have no origin tag │  |
|  └────────────────────────────────────────────┘  |
|  ┌────────────────────────────────────────────┐  |
|  │ Eat breakfast at least 5 days/week         │  |
|  │ 4 of 5 days this week · 2 days left        │  |
|  │ [████████████████──]  1 more to meet goal  │  |
|  │ Last 4 wks:  [✓] [—] [✓] [●]               │  |
|  └────────────────────────────────────────────┘  |
|  ──────────────────────────────────────────────  |
|  Paused & completed (1)                      [v] |
+--------------------------------------------------+
```

- **Empty state:** Displays a calm overview of SMART goals with one-tap starter templates (e.g., `"Eat out at most 2×/week"`, `"Home made meals at least 10×/week"`, `"Finish eating by 9:00 PM · 5 days/week"`, `"Eat breakfast · 5 days/week"`) plus a primary **Create goal** button.
- **Per-goal card:**
  - Title, concise progress summary (`"1 of 2 max this week · 4 days left"`), determinate `LinearProgressIndicator`, and calm status pill (`On track`, `Goal met`, `At limit`, `Over limit`, or `Completed`).
  - **Recent period strip:** Compact history of the last `4` weeks (for `WEEKLY` goals) or `7` days (for `DAILY` goals) showing met (`✓`), not met (`—`), no data (`·`), and in-progress current period (`●`), with full TalkBack summary semantics.
  - **Untagged hint (for `ORIGIN` goals only):** When items matching the goal's item-type filter exist in the current period with `origin == null`, shows a subtle non-alarming helper line (e.g., `"2 items this week don’t have an origin tag"`).
  - **Pin to Home toggle (`[pin]`):** Lets the user opt in to pinning a goal as a compact progress chip on `LogScreen` (capped at `3` simultaneously pinned goals so the Home screen stays clean).
  - Tapping a card opens the **Goal detail / edit** screen (`GoalEditorRoute(goalId = goal.id)`), with actions to **Edit**, **Pause / Resume**, **Archive**, or **Delete** (with Undo snackbar).

### 2.3 SMART Goal Editor (`GoalEditorScreen`)

```text
+--------------------------------------------------+
| <-  New goal                            [Save]   |
|--------------------------------------------------|
|  Quick input (optional)                          |
|  ┌────────────────────────────────────────────┐  |
|  │ e.g. Eat out at most twice per week   [->] │  |
|  └────────────────────────────────────────────┘  |
|--------------------------------------------------|
|  Goal type (Specific)                            |
|  [Origin] [Meal timing] [Eating window]          |
|  [Food/drink keyword] [Logging] [Meal plans]     |
|                                                  |
|  Which origins count?                            |
|  [Home made] [Pre-made] [Takeout*] [Dining out*] |
|--------------------------------------------------|
|  Target (Measurable & Achievable)                |
|  [ At most (selected) | At least ]               |  <- M3 connected toggle buttons
|  Target:  [ - ]   2   [ + ]   [ meals | days ]   |
|  Your last 4 weeks: avg 3.2 meals/week           |  <- Live local baseline!
|--------------------------------------------------|
|  Schedule (Time-bound)                           |
|  [  Daily  |  Weekly (selected)  ]               |  <- M3 connected toggle buttons
|  Duration: [ Ongoing | 4 weeks | 90 days | End ] |
|--------------------------------------------------|
|  Details (Relevant)                              |
|  Title: [ Eat out at most twice per week      ]  |  <- Auto-generated, editable
|  Why it matters (optional):                      |
|  [ Save money and cook more at home           ]  |  <- IncognitoTextInput
|                                                  |
|  [Pin progress chip to Home]             [ OFF ] |
+--------------------------------------------------+
```

- **Achievable baseline hint:** Whenever the user picks a goal rule (category + filters + period), `GoalEditorViewModel` computes the user's actual historical average over the past `28 days` (4 weeks) from encrypted `morsel.db` on `Dispatchers.Default` (when `>= 7` days of relevant data exist) and shows `"Your recent average: 3.2 meals/week"` right under the target stepper so the user can choose a realistic step.
- **Auto-generated editable title:** Changing rule fields updates a sensible default title automatically until the user edits the title manually.

### 2.4 Optional Pinned Home Progress Chips (`LogScreen`)

- **Strictly opt-in:** Disabled until the user explicitly pins `1..3` active goals (`pinnedToHome = true`).
- Renders a compact, horizontally scrollable row of Material 3 tonal `AssistChip`s at the top of `LogScreen` (directly below the All/Food/Drinks filter bar when visible), e.g.:
  - `[target] Eat out: 1/2 this week`
  - `[target] Breakfast: 4/5 days`
- Tapping any pinned chip navigates directly to `GoalsRoute` (or `GoalEditorRoute(goalId)`).
- Must never interfere with vertical calendar scrolling or two-finger pinch-to-zoom.

---

## 3. SMART Goal Categories & Deterministic Evaluation (`GoalsEvaluator`)

All goal evaluation MUST live in a pure Kotlin `GoalsEvaluator` with zero Android dependencies, operating on `Goal`, `List<LogEntry>`, `List<PlannedEntry>`, `MealReminderSchedule`, `zoneId: ZoneId`, `locale: Locale`, and `now: Instant`.

### 3.1 Period Boundaries

- **`DAILY` period:** Civil calendar day (`LocalDate`) in `zoneId`, or logical eating day (`04:00–03:59` local) for `EATING_WINDOW` goals (matching [`signals.md`](./signals.md) Section 5.1).
- **`WEEKLY` period:** 7-day calendar week aligned to `WeekFields.of(locale).firstDayOfWeek` (never hard-coded to Sunday or Monday), consistent with [`home-calendar-view.md`](./home-calendar-view.md).
- **Date bounds:** Only entries (using `entry.consumedAt`) and planned entries on dates `>= goal.startDate` and `<= goal.endDate` (when `endDate != null`) contribute to goal evaluation. Once `today > goal.endDate`, the goal automatically displays as `Completed` (never deleted; preserved for history).

### 3.2 Supported v1 Goal Categories (`GoalCategory`)

| `GoalCategory`          | Configurable Rule Parameters                                                                                       | Allowed Units                | How a Period Value Is Counted                                                                                                                                                                                                                                    |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------ | ---------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `ORIGIN`                | `origins: Set<Origin>` (1..4 selected, e.g., `{DINING_OUT}` or `{DINING_OUT, TAKEOUT}`), optional `itemTypeFilter` | `ENTRIES` / `ITEMS` / `DAYS` | Defaults to `ENTRIES` (distinct `LogEntry`s containing `>= 1` matching item with `origin in origins`, so ordering 2 dishes in one restaurant dinner counts as `1` meal out). Also supports `ITEMS` or distinct `DAYS`. Items with `origin == null` do NOT match. |
| `MEAL_SLOT_CONSISTENCY` | `slot: EntrySlot`, optional `maxDriftMinutes: Int?` (e.g., `±30 min` from slot/reminder anchor)                    | `DAYS`                       | Counts distinct logical days with `>= 1` food-containing `LogEntry` assigned to `slot` (explicit `entry.slot` first, else time-window fallback per [`signals.md`](./signals.md)), within `±maxDriftMinutes` if set.                                              |
| `EATING_WINDOW`         | `windowRule`: `BEFORE_CUTOFF(cutoffMinute)` (e.g. `21:00`) OR `MAX_SPAN(maxWindowMinutes)`                         | `DAYS`                       | Across logical eating days (`04:00–03:59`) with `>= 1` food-containing `LogEntry` (or `>= 2` for `MAX_SPAN`), counts days where last `entry.consumedAt < cutoffMinute` or `(last - first) <= maxWindowMinutes`.                                                  |
| `KEYWORD_FREQUENCY`     | `keyword: String` (trimmed, 2..40 chars), `itemTypeFilter: ItemType?` (`FOOD`/`DRINK`/`null`)                      | `ITEMS` / `ENTRIES` / `DAYS` | Case-insensitive word-boundary match against `item.description` across `entries.flatMap { it.items }` (matching `itemTypeFilter` if set), counting matching items, distinct entries, or distinct days.                                                           |
| `LOGGING_HABIT`         | `requirePhoto: Boolean` (`false` = any logged entry, `true` = entry with `>= 1` photo)                             | `ENTRIES` / `DAYS`           | Counts logged `LogEntry`s (or entries with at least one photo), or distinct calendar days with `>= 1` qualifying entry.                                                                                                                                          |
| `PLAN_ADHERENCE`        | `requireUnchanged: Boolean` (`false` = any logged plan, `true` = `loggedAsPlanned == true`)                        | `ENTRIES` / `DAYS`           | Counts `PlannedEntry` rows in the period with `status == LOGGED` (and `loggedAsPlanned == true` if required), or distinct dates with all planned entries logged.                                                                                                 |

### 3.3 Status Semantics (`GoalPeriodStatus`)

For a given period with `actualCount` and `targetCount`:

- **`GoalOperator.AT_MOST`** (e.g., `"Eat out at most 2× per week"`):
  - While the period is **in progress**:
    - `actualCount < targetCount` → `ON_TRACK` (e.g., `"1 of 2 max this week"`)
    - `actualCount == targetCount` → `AT_LIMIT` (e.g., `"2 of 2 max this week · At limit"`)
    - `actualCount > targetCount` → `OVER_LIMIT` (e.g., `"3 of 2 max this week"`)
  - Once the period has **ended**:
    - `actualCount <= targetCount` → `MET`
    - `actualCount > targetCount` → `NOT_MET`
- **`GoalOperator.AT_LEAST`** (e.g., `"Eat breakfast at least 5 days per week"`):
  - While the period is **in progress**:
    - `actualCount >= targetCount` → `MET`
    - `actualCount + remainingDaysInPeriod >= targetCount` (or `unit == ITEMS`) → `ON_TRACK`
    - `unit == DAYS && actualCount + remainingDaysInPeriod < targetCount` → `UNLIKELY` (neutral copy: `"3 of 5 days · 1 day left"`)
  - Once the period has **ended**:
    - `actualCount >= targetCount` → `MET`
    - `actualCount < targetCount` → `NOT_MET`

---

## 4. Natural-Language SMART Goal Input (100% On-Device)

Users MAY type natural-language goal phrases into Quick Input, such as:

- `"eat out at most twice per week"`
- `"takeout max 1 time a week"`
- `"home made meals at least 10 times per week"`
- `"eat breakfast at least 5 days a week"`
- `"finish eating before 9pm at least 5 days per week"`
- `"coffee at most once a day for 30 days"`

### 4.1 Tier 1: Deterministic Local Parser (`GoalTextParser` — Always Available)

Executes locally on `Dispatchers.Default` in `< 5 ms` on every device:

- **Number words & digits:** Parses `once`/`1`, `twice`/`2`, `three times`/`3`, … up to `99`.
- **Operators:**
  - `AT_MOST`: `"at most"`, `"no more than"`, `"max"`, `"maximum"`, `"under"`, `"<= "`, `"limit to"`.
  - `AT_LEAST`: `"at least"`, `"minimum"`, `"min"`, `">= "`, or implicit positive target (`"eat breakfast 5 days a week"`).
- **Periods & optional durations:** `"per day"` / `"a day"` / `"daily"` (`DAILY`), `"per week"` / `"a week"` / `"weekly"` (`WEEKLY`), plus `"for N weeks"` / `"for N days"` (`endDate`).
- **Category extraction:**
  - Preparation keywords: `"eat out"` / `"dining out"` (`{DINING_OUT}`, showing Takeout chip clearly so the user can include it in one tap), `"takeout"` / `"delivery"` (`{TAKEOUT}`), `"home made"` / `"homemade"` / `"cook at home"` (`{HOMEMADE}`), `"pre-made"` / `"premade"` (`{PRE_MADE}`).
  - Eating window: `"finish eating before <time>"` / `"no food after <time>"` / `"eating window under <N> hours"`.
  - Entry slots: `"breakfast"`, `"morning snack"`, `"lunch"`, `"afternoon snack"`, `"dinner"`.
  - Logging / Plans: `"log meals"`, `"log with photo"`, `"follow meal plan"`.
  - Fallback keyword frequency: `"<food/drink term> <operator> <N> <unit> <period>"`.

### 4.2 Tier 2: Optional On-Device Gemma Fallback (NPU Devices with Model Ready)

When [`GemmaModelDownloader`](../apps/android/app/src/main/java/fyi/morsel/data/ai/GemmaModelDownloader.kt) reports `Ready` and Tier 1 returns `ParseConfidence.LOW` or `PARTIAL`:

- Offers `"Parse with Gemma"` using the existing single-owner LiteRT-LM `Engine` (`ThinkingConfig(enableThinking = false)`, `maxOutputToken = 160`, `temperature = 0.1`, text-only ephemeral `Conversation` closed in `finally`).
- Outputs a strict JSON object mapping onto the structured SMART fields, ALWAYS populating `GoalEditorScreen` for user review before saving—never auto-saving and never writing prompts to disk.

---

## 5. Encrypted Database Schema & Migration

All `goals` records MUST reside in SQLCipher-encrypted `databases/morsel.db` (`PRAGMA secure_delete = ON`, `PRAGMA temp_store = MEMORY`, `TRUNCATE` journal mode), added via a lossless Room migration (`MIGRATION_<V>_<V+1>`). (The `entries`, `items`, `origin`, and `entry_drafts` tables are specified in [`item-logging.md`](./item-logging.md) Section 3.)

### 5.1 `goals` Table

| Column               | SQLite Type | Constraints / Notes                                                                                 |
| -------------------- | ----------- | --------------------------------------------------------------------------------------------------- |
| `id`                 | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                                |
| `uuid`               | `TEXT`      | `NOT NULL`, `UNIQUE` (`idx_goals_uuid`)                                                             |
| `title`              | `TEXT`      | `NOT NULL` (trimmed, `1..120` chars)                                                                |
| `motivation_note`    | `TEXT`      | Nullable (`<= 280` chars, optional SMART "Relevant" note)                                           |
| `category`           | `TEXT`      | `NOT NULL` (`GoalCategory` enum name)                                                               |
| `operator`           | `TEXT`      | `NOT NULL` (`'AT_MOST'` or `'AT_LEAST'`)                                                            |
| `target_count`       | `INTEGER`   | `NOT NULL` (`>= 1`)                                                                                 |
| `target_unit`        | `TEXT`      | `NOT NULL` (`'ENTRIES'`, `'ITEMS'`, or `'DAYS'`)                                                    |
| `period`             | `TEXT`      | `NOT NULL` (`'DAILY'` or `'WEEKLY'`)                                                                |
| `origins_csv`        | `TEXT`      | Nullable (sorted comma-separated `Origin` names for `ORIGIN`)                                       |
| `slot_id`            | `TEXT`      | Nullable (`EntrySlot` name for `MEAL_SLOT_CONSISTENCY`)                                             |
| `max_drift_minutes`  | `INTEGER`   | Nullable (optional spread tolerance for `MEAL_SLOT_CONSISTENCY`)                                    |
| `cutoff_minute`      | `INTEGER`   | Nullable (`0..1679` extended logical-day minute for `EATING_WINDOW`)                                |
| `max_window_minutes` | `INTEGER`   | Nullable (for `EATING_WINDOW` span cap)                                                             |
| `keyword`            | `TEXT`      | Nullable (for `KEYWORD_FREQUENCY`)                                                                  |
| `item_type_filter`   | `TEXT`      | Nullable (`'FOOD'` or `'DRINK'`, for `KEYWORD_FREQUENCY`)                                           |
| `require_flag`       | `INTEGER`   | `NOT NULL DEFAULT 0` (`requirePhoto` for `LOGGING_HABIT` / `requireUnchanged` for `PLAN_ADHERENCE`) |
| `start_date`         | `TEXT`      | `NOT NULL` (ISO-8601 `"YYYY-MM-DD"`)                                                                |
| `end_date`           | `TEXT`      | Nullable (ISO-8601 `"YYYY-MM-DD"`, `NULL` for ongoing goals)                                        |
| `status`             | `TEXT`      | `NOT NULL DEFAULT 'ACTIVE'` (`'ACTIVE'`, `'PAUSED'`, `'ARCHIVED'`)                                  |
| `pinned_to_home`     | `INTEGER`   | `NOT NULL DEFAULT 0` (`0` or `1`, max `3` active goals pinned)                                      |
| `created_at`         | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                                       |
| `updated_at`         | `INTEGER`   | `NOT NULL` (UTC epoch millis)                                                                       |

**Indices:**

- `idx_goals_uuid(uuid)` (`UNIQUE`)
- `idx_goals_status_pinned(status, pinned_to_home, updated_at)`

---

## 6. Integrations, Privacy & Storage Lifecycle Alignment

### 6.1 Signals Integration (`signals.md`)

- **Conditional Goals Summary Card in `SignalsScreen`:** Shown only when `>= 1` active goal exists; displays active goals' current-period status and overall period hit rate across the selected window (`7d` / `30d` / `90d`), with a tap target linking straight to `GoalsRoute`.
- **Preparation breakdown in Signals:** When items carry a preparation tag (`origin`, from [`item-logging.md`](./item-logging.md)), `SignalsScreen`'s Places / Habits section MAY also surface a clean `Home made / Pre-made / Takeout / Dining out` split alongside places.
- **Non-PII `SignalEventType` additions** (zero goal titles, keywords, or motivation notes):
  - `GOAL_CREATED`: `entry_source = 'FORM' | 'TEMPLATE' | 'QUICK_INPUT_DETERMINISTIC' | 'QUICK_INPUT_AI'`, `count_value = targetCount`.
  - `GOAL_STATUS_CHANGED`: `entry_source = 'PAUSED' | 'RESUMED' | 'ARCHIVED' | 'DELETED'`.

### 6.2 Privacy, Encryption & Backup Alignment

- **Zero plaintext outside `morsel.db`:** Goal titles, keywords, motivation notes, and progress counts MUST NEVER be stored in `SharedPreferences`, `SavedStateHandle`, logs, or crash reports. Navigation routes pass only opaque `goalId: Long?`.
- **Keyboard & autofill privacy:** Quick Input, Title, Keyword, and `"Why it matters"` inputs MUST apply `IncognitoTextInput`.
- **Zero new permissions / zero network calls / zero notifications:** `verifyReleaseManifestPrivacy` remains unchanged.
- **Storage reset cleanup (`EncryptedStorage.reset()`):** Wiping `morsel.db` removes all `goals` cleanly.
- **Portable `.morsel` export:** `goals` records SHOULD be included in passphrase-encrypted `.morsel` backups when the export schema version increments so users preserve their goals when moving devices.
- **StrictMode compliance:** All database reads/writes and baseline/progress evaluations run off the main thread (`Dispatchers.IO` / `Dispatchers.Default`).

---

## 7. Accessibility

- Every goal progress bar, status pill, recent-period history strip (`✓ / — / · / ●`), and pinned Home chip MUST expose clear TalkBack `contentDescription` / `stateDescription` summarizing the exact counts and status (e.g., `"Eat out at most twice per week: 1 of 2 max this week, on track, 4 days left. Met 2 of last 3 completed weeks."`).
- Status badges (`On track`, `Goal met`, `At limit`, `Over limit`) MUST never rely on color alone; always pair tonal styling with explicit text labels and/or icons.
- All interactive controls (`SettingsScreen` Goals row, `[+]` add button, starter templates, connected `At most | At least` and `Daily | Weekly` toggle buttons, stepper `−`/`+` buttons, `[pin]` toggles, pinned Home chips) MUST meet `48.dp × 48.dp` touch targets and WCAG AA contrast.
- All dates, week boundaries, and times MUST respect `LocalLocale.current.platformLocale` and 12h/24h system clock preferences.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) across `SettingsScreen -> GoalsScreen -> GoalEditorScreen` and pinned Home progress chips.

---

## 8. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `GoalsEvaluatorTest`:
     - Evaluates `ORIGIN` (`AT_MOST` 2×/week for `{DINING_OUT}` vs. `{DINING_OUT, TAKEOUT}`) verifying `ON_TRACK`, `AT_LIMIT`, `OVER_LIMIT`, `MET`, `NOT_MET`, entry-level counting (two `DINING_OUT` items in one `LogEntry` count as `1` occasion under `ENTRIES` and `2` under `ITEMS`, while a mixed `HOMEMADE` + `DINING_OUT` entry matches `{DINING_OUT}`), untagged-item exclusion, and untagged-count hint.
     - Evaluates `MEAL_SLOT_CONSISTENCY`, `EATING_WINDOW` (including `00:30 AM` logical day rollover and DST boundaries), `KEYWORD_FREQUENCY` (word-boundary matching so `"tea"` does not falsely match `"steak"`), `LOGGING_HABIT` (with/without photo requirement), and `PLAN_ADHERENCE`.
     - Verifies locale-aligned weekly boundaries (`Sunday` vs. `Monday` week starts), `startDate`/`endDate` bounds, automatic `Completed` transition after `endDate`, and 28-day achievable baseline computation.
   - `GoalTextParserTest`:
     - Parses `"eat out at most twice per week"`, `"takeout max 1 time a week"`, `"home made meals at least 10 times a week"`, `"eat breakfast 5 days per week"`, `"finish eating before 9pm at least 5 days/week"`, and `"coffee at most once a day for 30 days"`.
     - Returns `ParseConfidence.LOW` without hallucinating on ambiguous phrases.
   - `GoalsViewModelTest` & `GoalEditorViewModelTest`:
     - Create, edit, pause/resume, archive, delete + Undo, pin-to-home cap (`<= 3`), baseline preview refresh, and optional Gemma fallback without auto-saving.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `MorselDatabaseMigrationTest`: verifies lossless migration creating `goals` with its indices while preserving all existing data.
   - `GoalsUiTest` (with `composeRule.enableAccessibilityChecks()`):
     - Navigates `LogScreen -> SettingsScreen -> GoalsScreen`.
     - Creates `"Eat out at most twice per week"` via Quick Input and via structured form, pins it to Home, logs 2 meals tagged `Dining out`, and verifies live updates on both the Home pinned chip and `GoalsScreen`.
     - Verifies delete with Undo, pause/archive, and `SignalsScreen` conditional Goals summary card.
   - `EncryptedStorageAndroidTest`: verifies `EncryptedStorage.reset()` removes all `goals` and verifies no goal text or keywords appear outside encrypted `morsel.db`.
3. **Static & privacy verification:**
   - `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
