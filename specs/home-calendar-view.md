# Home Calendar View Specification

## 1. Purpose, Scope, and Principles

This specification defines the target home screen (`LogScreen`) rendering, scrolling, and pinch-to-zoom architecture for **Morsel** (`fyi.morsel`), an offline-first Material 3 Android app targeting `minSdk = 34` (Android 14+).

It supersedes the flat day-grouped timeline layout in [`item-logging.md`](./item-logging.md) Section 4 ("Log Screen (Timeline)") while preserving all existing logging, filtering, photo-handling, location, undo, encryption, and privacy invariants defined in [`item-logging.md`](./item-logging.md) and [`on-device-encryption.md`](./on-device-encryption.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Continuous vertical calendar flow:** Time flows continuously along a single vertical scroll axis across all zoom levels — modeled after Google Calendar's Schedule stream — so browsing history feels fluid rather than page-gated.
2. **Always open on Today in Day view:** Cold launches MUST always open in `DAY` view anchored on `today`. The home screen MUST NOT trap a user in a stale zoom level or an old month from a previous session.
3. **Two-finger pinch-to-zoom with focal-date anchoring:** Pinching out condenses the timeline (`DAY -> WEEK -> MONTH`) and spreading zooms back in (`MONTH -> WEEK -> DAY`), keeping the date under the user's fingers anchored in place across transitions.
4. **Progressive information density:** Zooming out trades per-item detail (photos, full descriptions, locations) for broader temporal context — rich item rows in `DAY`, compact text/icon chips in `WEEK`, and color-and-shape-coded food/drink dots or count pills in `MONTH`.
5. **Full accessibility without multi-touch:** Every zoom transition and date jump reachable via two-finger pinch MUST also be reachable via single-tap controls, TalkBack, Switch Access, and keyboard navigation.
6. **Zero-jank encrypted rendering:** Scrolling and pinch transitions MUST stay responsive on-device with no main-thread disk/database I/O, no plaintext disk caching, and Coil thumbnail decoding restricted strictly to `DAY` view.

---

## 2. Zoom Levels & Temporal Model

### Zoom Levels

```text
CalendarZoomLevel
├── DAY    (Default on launch; Google Calendar Schedule layout with full item rows)
├── WEEK   (Condensed vertical stream of locale-aligned week blocks with compact chips)
└── MONTH  (Continuous vertical stream of 7-column monthly calendar grids with dots/pills)
```

### Chronological Direction & Vertical Ordering

Because Morsel is primarily a retrospective log (most logged items are today and earlier), the vertical scroll axis MUST place **most recent periods at the top**, scrolling **down** into earlier history:

- **`DAY` view:** Day blocks are ordered newest-first (`LocalDate` descending). Within each day, `LogEntry` cards are ordered reverse-chronologically (`entries.consumed_at DESC, entries.created_at DESC, entries.id DESC`), matching [`item-logging.md`](./item-logging.md).
- **`WEEK` view:** Week blocks are ordered newest-week-first. Within each week block, days with entries read newest-first (or consistently top-to-bottom within the week's compact list) so scrolling downward always moves earlier in time.
- **`MONTH` view:** Month cards are ordered newest-month-first (e.g., `November 2026`, then `October 2026`, then `September 2026`). Inside each individual month card, the 7-column calendar grid MUST read naturally left-to-right (in LTR locales) and top-to-bottom from day `1` to the final day of that month.
- **Future-dated entries:** If any `LogEntry` (or `PlannedEntry` per [`meal-planning.md`](./meal-planning.md)) has a date after `today`, its day/week/month MUST render above `today`'s block, and the initial scroll position on launch MUST land on `today` so history fills the viewport downward while future days remain reachable by scrolling up.

### Locale Week Boundaries & Time Zones

- Week start day (`Sunday`, `Monday`, `Saturday`, etc.) MUST follow `java.time.temporal.WeekFields.of(locale).firstDayOfWeek`, never hard-coded to Sunday or Monday.
- All day, week, and month bucketing MUST convert `Instant` via `consumedAt.atZone(zoneId).toLocalDate()`, never via fixed `86_400_000 ms` arithmetic, so DST transitions (23-hour and 25-hour days) and timezone changes bucket accurately.
- Midnight rollovers and device timezone changes while the app is open (`SystemTimeChangedEffect`) MUST recompute `today`, relative labels, and day/week/month groupings immediately without resetting the user's current zoom level or filter.

---

## 3. Home Screen Chrome & Persistent Controls

```text
+--------------------------------------------------+
| November 2026              [21]  [Day v]         |  <- TopAppBar: visible month, Today jump, Zoom control
|--------------------------------------------------|
| [    All    |    Food    |   Drinks   ]          |  <- Connected toggle filter (only when both types exist)
|--------------------------------------------------|
|                                                  |
|   Continuous Vertical Calendar Scroll Area       |  <- Pinch-to-zoom viewport (DAY / WEEK / MONTH)
|   (centered within MaxContentWidth on tablets)   |
|                                                  |
|                                          ( + )   |  <- Expressive FAB Menu (Log food / Log drink)
+--------------------------------------------------+
```

### Top App Bar

1. **Dynamic Month/Year Title:** Displays the month (and year when outside the current calendar year, e.g., `"November"` or `"November 2025"`, formatted via `DateTimeFormatting` locale skeletons) corresponding to the topmost visible calendar item/section. Updates smoothly as the user scrolls across month boundaries.
2. **Jump to Today Action:** A compact calendar icon displaying today's day-of-month numeral (e.g., `[21]`, with `contentDescription = "Jump to today"`).
   - Visible whenever `today` is scrolled out of the visible viewport or when zoomed out (`WEEK` / `MONTH`).
   - Tapping smoothly scrolls to `today` within the active zoom level. If already viewing `today`'s week/month in `WEEK` or `MONTH` view, tapping MAY optionally zoom to `DAY` view on `today` (or stay in the current view if `today` was off-screen, then a second tap zooms to `DAY`).
3. **Explicit Zoom Level Control:**
   - A compact top-bar action (e.g., an outlined chip or menu button displaying the active zoom level — `Day`, `Week`, or `Month` — that opens a 3-item Material 3 dropdown menu, or cycles/selects directly) providing single-tap, zero-pinch access to every zoom level.
   - Switching zoom levels via this control MUST anchor on the topmost visible date (`anchorDate`), using the same focal-date anchoring rules as pinch-to-zoom.

### Persistent Log Controls

- **Type Filter Bar:** Preserves the Material 3 Expressive connected toggle button bar (`All` / `Food` / `Drinks` with `ButtonGroupDefaults` connected shapes, `selectableGroup()`, and `Role.RadioButton` semantics). Shown only when both `FOOD` and `DRINK` items exist or while a filter is active. Filtering MUST apply uniformly across `DAY`, `WEEK`, and `MONTH` views.
- **FAB Menu:** Preserves the Material 3 Expressive `FloatingActionButtonMenu` (**Log food** -> photo-first capture; **Log drink** -> direct editor) across all three zoom levels.
- **Undo Snackbar:** Preserves full-item Undo deletion (`"Meal deleted"` / `"Drink deleted"`) across all zoom levels (e.g., if a user edits and deletes an item launched from `WEEK` view).

---

## 4. Zoom-Level Rendering Specifications

### 4.1 Day View (`CalendarZoomLevel.DAY` — Google Calendar Schedule Style)

`DAY` view renders a continuous vertical Schedule stream modeled after Google Calendar's Schedule view, centered within `MaxContentWidth` on wide screens:

```text
  November 2026                                    <- Month boundary divider (when crossing months)
  ──────────────────────────────────────────────
  ┌──────┐  ┌──────────────────────────────────┐
  │ SAT  │  │ [Thumb +2] Sourdough toast with  │
  │ (21) │  │            avocado and eggs      │
  └──────┘  │            🍴 12:30 PM · Tartine  │
            └──────────────────────────────────┘
            ┌──────────────────────────────────┐
            │ 🥤 Oat milk cortado              │
            │    9:15 AM · Ritual Coffee       │
            └──────────────────────────────────┘
  ──────────────────────────────────────────────
  ┌──────┐  ┌──────────────────────────────────┐
  │ FRI  │  │ [Thumb]    Tonkotsu ramen        │
  │  20  │  │            7:40 PM               │
  └──────┘  └──────────────────────────────────┘
```

- **Month Boundary Dividers:** Full-width subtle section headers (e.g., `"November 2026"`) separate months as the user scrolls past month boundaries.
- **Left Date Gutter (`56.dp` width):**
  - Displays narrow/short weekday label (`SAT`, uppercase or locale-appropriate) above the day-of-month numeral (`21`).
  - For `today`, the day numeral MUST sit inside a filled `MaterialTheme.colorScheme.primary` circle (`onPrimary` text) to match Google Calendar's visual anchor.
  - When a day contains multiple items, the gutter SHOULD visually pin at the top of that day's block while the day's items scroll past (sticky per-day gutter) and push off cleanly when the next day arrives.
- **Right Entry Stack:**
  - Renders one clean `surfaceContainerLow` Material 3 card per `LogEntry` (defined in [`item-logging.md`](./item-logging.md) and [`entry-ui-redesign.md`](./entry-ui-redesign.md)):
    - **Unified top rail:** Slot label (`Breakfast`..`Dinner`), `Food`/`Drink` cue, or `N items` on the start, paired with a right-aligned `tabularNumbers()` timestamp (`12:30 PM`) on the end.
    - **Single-item entry (`items.size == 1`):** `titleMedium` description (up to 3 lines), optional `surfaceContainerHigh` preparation micro-pill (`Origin`), and optional trailing `72.dp` rounded (`14.dp`) encrypted thumbnail (`EncryptedPhotoRequest(fileName, thumbnail = true)`) with `+N` badge.
    - **Multi-item entry (`items.size > 1`):** Stacked child rows with `24.dp` tonal `ic_food`/`ic_drink` badges, `bodyLarge` descriptions, optional preparation micro-pills (`Origin`), and optional trailing `56.dp` rounded (`12.dp`) thumbnails + `+N` badges.
    - **Optional footer:** Hairline-separated single row for `location.label` and/or `today`'s `"+ Add item"` action.
  - When a type filter (`Food` or `Drinks`) is active, entries containing at least one matching item are shown with only their matching child items rendered.
- **Sparse Days & Today Anchor:**
  - Empty past days with zero matching entries MUST be omitted from `DAY` view so the stream stays scannable (just like Google Calendar Schedule).
  - If the log has entries on other days (or under the active filter) but zero entries on `today`, `DAY` view SHOULD render a lightweight `today` gutter row with a subtle muted `"Nothing logged today"` label so `today` remains visually anchored on launch.
- **Interactions:**
  - Tap entry card → navigates to `EditorRoute(entryId = entry.id)`.
  - Swipe end-to-start (plus TalkBack custom action) → deletes the `LogEntry` (and its child items) and triggers the full-entry Undo snackbar. Swipe-to-dismiss MUST be suppressed while a two-finger pinch gesture is active.

### 4.2 Week View (`CalendarZoomLevel.WEEK` — Condensed Weekly Stream)

`WEEK` view condenses the vertical scroll into locale-aligned 7-day week blocks using **compact text/icon chips**:

```text
  This week · Nov 15 – 21                          <- Week section header
  ──────────────────────────────────────────────
  SAT (21)  [🍴 Sourdough toast…] [🥤 Oat milk latte]
  FRI  20   [🍴 Tonkotsu ramen] [🥤 Sparkling water] [+2]
  WED  18   [🍴 Avocado toast] [🥤 Matcha]
  ──────────────────────────────────────────────
  Nov 8 – 14
  ──────────────────────────────────────────────
  SUN  14   [🍴 Pancakes] [🥤 Drip coffee]
```

- **Week Sections:**
  - Includes the current week (`today`'s week) plus every week containing at least one matching item, ordered newest-week-first.
  - Week header displays the locale-formatted range (e.g., `"Nov 15 – 21"`, `"Oct 28 – Nov 3"`, including the year outside the current year), prefixed with `"This week · "` for the current week.
- **Day Rows Inside Each Week:**
  - Days with matching items render as compact rows with a left date label (`SAT 21`, highlighted with `primary` badge for `today`) and a `FlowRow` of compact chips on the right.
  - Empty days within a week are omitted (except an optional lightweight `today` row in the current week when nothing is logged today).
- **Compact Item Chips:**
  - Each chip displays:
    - Leading `ic_food` or `ic_drink` icon (`14.dp`).
    - Single-line truncated item description (`maxLines = 1`, `TextOverflow.Ellipsis`, capped max width so multiple items fit per row).
    - Semantic container color: food uses `primaryContainer` / `onPrimaryContainer` (or subtle tonal outline); drink uses `tertiaryContainer` / `onTertiaryContainer`.
  - **Overflow cap:** To preserve weekly density, a day row MUST cap rendered chips (e.g., maximum `6` chips or `2` wrapped lines) and append a compact `+<N>` overflow chip when more items exist on that day.
  - **No thumbnail decoding:** `WEEK` view MUST NOT load or decode encrypted photo thumbnails, keeping zoom transitions lightweight.
- **Interactions:**
  - Tap an item/entry chip → opens `EditorRoute(entryId = entry.id)`.
  - Tap a day's date label or `+<N>` overflow chip → smoothly zooms into `DAY` view anchored on that `LocalDate`.
  - Swipe-to-delete MUST be disabled in `WEEK` view to prevent accidental deletion on compact chips.

### 4.3 Month View (`CalendarZoomLevel.MONTH` — Continuous Monthly Grids)

`MONTH` view condenses the vertical scroll into continuous 7-column monthly calendar grids with **color-and-shape-coded food/drink dots or count pills**:

```text
  November 2026
   S    M    T    W    T    F    S                 <- Locale first-day-of-week columns
  ──────────────────────────────────────────────
   1    2    3    4    5    6    7
   ■●   ■         ■■●       ■●   ●
   8    9   10   11   12   13   14
        ■●  ■■             3■2●  ■
  15   16   17   18   19   20  (21)                <- Primary circle on Today
  ■●        ■   ■■●       ■●   ■●
  22   23   24   25   26   27   28
  29   30

  October 2026
   S    M    T    W    T    F    S
  ...
```

- **Month Blocks:**
  - Renders a continuous sequence of full `YearMonth` grids from `max(today.yearMonth, latestItemMonth)` down to `earliestItemMonth` (newest month at top, scrolling down into older months).
  - Each month header displays the locale-formatted month and year (`"November 2026"`), followed by narrow weekday headers starting on `WeekFields.of(locale).firstDayOfWeek`.
- **Day Cells (`7` equal columns × `4..6` week rows):**
  - Every in-month day cell MUST maintain a minimum `48.dp` touch target height. Leading/trailing padding slots from adjacent months remain blank (non-interactive) so each calendar date appears in exactly one month grid.
  - Top of cell: day-of-month numeral (circular `primary` badge for `today`; normal `onSurface` for days with items; muted `onSurfaceVariant` at reduced alpha for empty days).
  - Bottom of cell (**Indicator representation**):
    - **1–4 total items:** Renders individual distinct indicators per item (ordered food then drink, or chronological) using **both distinct color AND distinct shape** so food and drink remain distinguishable without relying on color alone:
      - `FOOD`: rounded square (`primary` fill)
      - `DRINK`: circle (`tertiary` fill)
    - **5+ items (or constrained cell width):** Automatically condenses into compact type-colored count pills (e.g., food pill `■ 3`, drink pill `● 4`, or single combined count pill when filtered to one type) so cells never clip or expand row height unevenly.
    - **0 items:** Empty indicator area.
  - **No thumbnail decoding:** `MONTH` view MUST NOT load or decode encrypted photo thumbnails.
- **Interactions:**
  - Tap any day cell that has `>= 1` matching item → smoothly zooms into `DAY` view anchored directly on that `LocalDate`.
  - Tap an empty day cell (`today` with 0 items) → zooms into `DAY` view anchored on `today`.
  - Tap an empty non-today day cell → does not jump to an unrelated date (and exposes `"<Date>, no items"` to TalkBack).

---

## 5. Two-Finger Pinch-to-Zoom Gesture & Transition Mechanics

### Gesture Direction & Mapping

Following standard Android map and photo-gallery zoom conventions:

| Two-Finger Gesture        | `zoomChange` | Level Transition       |
| ------------------------- | ------------ | ---------------------- |
| Pinch together (zoom out) | `< 1.0f`     | `DAY -> WEEK -> MONTH` |
| Spread apart (zoom in)    | `> 1.0f`     | `MONTH -> WEEK -> DAY` |

### Multi-Touch Detection & Gesture Arbitration

The calendar viewport wraps the `LazyColumn` with a dedicated multi-touch `pointerInput` modifier using `awaitEachGesture`:

1. **Single-finger pass-through:** Whenever only `1` pointer is down, the pinch detector MUST NOT consume pointer events, allowing vertical `LazyColumn` scrolling and `DAY`-view horizontal `SwipeToDismissBox` gestures to operate at native responsiveness.
2. **Multi-touch engagement (`pointerCount >= 2`):**
   - Once two or more active pointers exceed the platform `touchSlop` for centroid separation (`calculateZoom()`), the pinch session enters `ActivePinch`:
     - Consumes pointer changes for the duration of the pinch so the underlying `LazyColumn` does not drift vertically and `SwipeToDismissBox` cannot begin or commit a swipe-to-delete mid-pinch.
     - Records the **centroid Y position** (`focalY`) and resolves the **focal date** (`anchorDate: LocalDate`) from the `LazyListState.layoutInfo.visibleItemsInfo` item covering `focalY`.
     - Computes the relative viewport fraction (`focalFraction = (focalY - itemOffset) / viewportHeight`) to preserve visual alignment across the transition.
3. **Interactive Preview & Commit Hysteresis:**
   - Accumulates multiplicative `cumulativeScale` throughout the pinch gesture.
   - Applies a smooth, bounded visual scale + crossfade preview toward the next level (`targetLevel`) while the fingers move:
     - Zooming out toward `WEEK` or `MONTH`: gently scales down the current layer (`1.0f -> 0.88f`) while fading in the target layer preview.
     - Zooming in toward `WEEK` or `DAY`: gently scales up the current layer (`1.0f -> 1.12f`) while fading in the target layer preview.
     - At boundary levels (`DAY` zooming further in, or `MONTH` zooming further out): applies gentle damped rubber-band resistance (`<= 4%` visual stretch) and snaps back on release.
   - **Commit thresholds (with hysteresis):**
     - Commits zoom-out (`DAY -> WEEK` or `WEEK -> MONTH`) when `cumulativeScale <= 0.78f` (or on pointer release when `cumulativeScale <= 0.86f`).
     - Commits zoom-in (`MONTH -> WEEK` or `WEEK -> DAY`) when `cumulativeScale >= 1.28f` (or on pointer release when `cumulativeScale >= 1.16f`).
     - Triggers subtle haptic feedback (`HapticFeedbackType.TextHandleMove` or `SegmentTick`) upon crossing a commit boundary.
     - Each pinch gesture commits at most one zoom level step (`DAY -> WEEK`, `WEEK -> MONTH`, `MONTH -> WEEK`, or `WEEK -> DAY`). After committing a step, further pinch movement within the same gesture is ignored (while continuing to consume pointer events until all fingers lift) so a long continuous pinch never skips across two levels; moving another level requires lifting and starting a new pinch.
   - On pointer release below the commit threshold, animates `cumulativeScale` smoothly back to `1.0f` with a spring curve (`Spring.DampingRatioNoBouncy`, `Spring.StiffnessMediumLow`).

### Focal-Date Scroll Anchoring

When transitioning from `fromLevel` to `toLevel` with `anchorDate`:

1. Resolve the target bucket index in `toLevel`'s item list:
   - `toLevel == DAY`: exact day index matching `anchorDate`; if `anchorDate` has no items in `DAY`, choose the nearest populated day (preferring the closest date within the same week/month, breaking ties toward the more recent date).
   - `toLevel == WEEK`: week section containing `anchorDate`; if absent, nearest populated week section.
   - `toLevel == MONTH`: `YearMonth.from(anchorDate)` section; clamped to `[earliestMonth, latestMonth]`.
2. Scroll the target `LazyListState` to that index (preserving approximate vertical viewport alignment for pinch transitions, or top alignment for explicit Today/tap jumps) **before** the transition settles so the user never sees a flash of the wrong date.
3. **Reduced Motion:** When system animations are disabled (`ANIMATOR_DURATION_SCALE == 0f` or reduced-motion accessibility is active), level transitions MUST complete immediately without animated scale/fade interpolation while still preserving `anchorDate` anchoring.

---

## 6. State Management, Data Projections & Performance

### UI State Shape (`LogViewModel`)

```kotlin
enum class CalendarZoomLevel { DAY, WEEK, MONTH }

data class CalendarDaySection(
    val date: LocalDate,
    val header: DayHeaderLabel,
    val isToday: Boolean,
    val showMonthHeader: Boolean,
    val yearMonth: YearMonth,
    val entries: List<LogEntry>
)

data class CalendarWeekDay(
    val date: LocalDate,
    val isToday: Boolean,
    val entries: List<LogEntry>
)

data class CalendarWeekSection(
    val weekStart: LocalDate,
    val weekEnd: LocalDate,
    val isCurrentWeek: Boolean,
    val days: List<CalendarWeekDay>
)

data class MonthDaySummary(
    val date: LocalDate,
    val isToday: Boolean,
    val foodCount: Int,
    val drinkCount: Int
) {
    val totalCount: Int get() = foodCount + drinkCount
}

data class CalendarMonthSection(
    val yearMonth: YearMonth,
    val firstDayOfWeek: DayOfWeek,
    val leadingEmptyCells: Int,
    val days: List<MonthDaySummary>
)
```

`LogUiState` extends its existing fields with:

- `zoomLevel: CalendarZoomLevel = CalendarZoomLevel.DAY`
- `daySections: List<CalendarDaySection>`
- `weekSections: List<CalendarWeekSection>`
- `monthSections: List<CalendarMonthSection>`
- Existing `selectedFilter: ItemType?`, `showTypeFilter: Boolean`, `hasAnyItems: Boolean`, and `pendingUndo: PendingUndoDelete?`.

`LogViewModel` also tracks `anchorDate: LocalDate` (the topmost visible date, defaults to `today`) outside `LogUiState`, because it changes while scrolling.

### Lifecycle & Persistence Rules

- **Cold launch:** `zoomLevel` MUST always initialize to `CalendarZoomLevel.DAY` and `anchorDate` to `today`. `zoomLevel` MUST NOT be persisted to disk or preferences across cold app launches.
- **Configuration changes / returning from Editor:** `zoomLevel`, `selectedFilter`, and `anchorDate` survive screen rotation and editor navigation inside `LogViewModel` (and optional non-sensitive `SavedStateHandle` keys containing only enum/epoch-day primitives — never descriptions, locations, or photo filenames).

### Performance & Memory Invariants

- **Off-main-thread grouping:** When deriving `daySections`, `weekSections`, and `monthSections` from `entryRepository.observeEntries()`, grouping SHOULD run via `flowOn(Dispatchers.Default)` so large multi-year logs never drop frames on the main thread.
- **Scrolling never re-projects:** Updating `anchorDate` while scrolling MUST NOT recompute sections, balances, or goals, or emit a new `LogUiState`.
- **Project only on data changes:** Sections, balances, and goals MUST be derived only when entries, plans, overrides, the type filter, or the date/zone/locale change. Zoom, undo, AI status, and shopping count updates MUST reuse the same section list instances.
- **All zoom levels stay projected:** `daySections`, `weekSections`, and `monthSections` are built together because pinch previews and zoom transitions show two levels at once. Lists use stable `LazyColumn` keys (`"day_${date}"`, `"week_${weekStart}"`, `"month_${yearMonth}"`).
- **Parse each item once:** Balance parsing on the Log screen goes through `CachingMealBalanceParser`, which is held in memory by `LogViewModel` and never written to disk.
- **Compose stability:** `CalendarZoomLevel`, `CalendarDaySection`, `CalendarWeekDay`, `CalendarWeekSection`, `MonthDaySummary`, `CalendarMonthSection`, and `java.time.YearMonth` / `java.time.DayOfWeek` MUST be stable (added to [`app/compose-stability.conf`](../apps/android/app/compose-stability.conf) where needed) so Compose skips unchanged rows during scroll and pinch animations.
- **Encrypted photo memory hygiene:** Only `DAY` view loads photos. Its `220.dp × 160.dp` carousel uses `EncryptedPhotoRequest(fileName, thumbnail = false)`, because the `320 px` thumbnail is too small for it; Coil MUST decode the photo at its displayed size, never at full size. Do not store a third, medium-sized copy for this: it would save only about `7 ms` of background work per photo (measured on an emulator). `WEEK` and `MONTH` views perform zero photo I/O or bitmap decoding.
- **Locale-safe formatting (Detekt compliance):** All new calendar formatting helpers (`formatMonthYear`, `formatWeekRange`, `formatShortWeekday`, `formatNarrowWeekday`, `formatDayOfMonth`) MUST live in [`DateTimeFormatting`](../apps/android/app/src/main/java/fyi/morsel/ui/common/DateTimeFormatting.kt) using Android's `DateFormat.getBestDateTimePattern` skeletons and cached `DateTimeFormatter` instances — never hard-coded `DateTimeFormatter.ofPattern` calls.

---

## 7. Empty States, Filtering & Edge Cases

| Scenario                                              | Required Behavior                                                                                                                          |
| ----------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ |
| First-run empty log (0 items total)                   | Stay in `DAY` view showing the centered `EmptyLogState`; hide zoom selector, Today jump, and type filter until at least 1 item exists.     |
| Active filter matches 0 items (`Food` or `Drinks`)    | Show `EmptyFilteredLogState` with **Show all** button while keeping the filter bar visible; switching zoom levels preserves filter.        |
| Items exist on past days, none logged today           | Open in `DAY` view at `today` with a subtle muted `Today` anchor row above the most recent past day; Today badge highlighted in all views. |
| Future-dated items exist (`consumedAt > today`)       | Render future blocks above `today`; cold start scrolls directly to `today` so past history fills the screen downward.                      |
| Pinch starts over a `SwipeToDismissBox` row in `DAY`  | Suppress swipe-to-dismiss as soon as a second pointer touches down; never trigger delete during or at the end of a pinch.                  |
| Item edited or deleted after opening from `WEEK` view | Returning to `LogScreen` updates `WEEK` chips (and `DAY`/`MONTH` data) immediately and displays the type-aware **Undo** snackbar.          |
| Midnight rollover or timezone change while app open   | Recompute `today`, section headers, and day/week/month buckets without losing the active `zoomLevel` or `selectedFilter`.                  |
| DST spring-forward / fall-back days                   | Group strictly by `consumedAt.atZone(zoneId).toLocalDate()`; 23-hour and 25-hour days remain single calendar days.                         |
| Very long history (e.g., 3+ years, 5,000+ items)      | `LazyColumn` virtualizes all three views cleanly; `MONTH` view renders ~36 grid items with lightweight integer counts, zero bitmaps.       |
| Tablet / landscape / split-screen                     | Center `DAY` and `WEEK` content within `MaxContentWidth` while keeping full-width scroll; `MONTH` grid maintains readable cell bounds.     |

---

## 8. Accessibility & Internationalization

- **Zero-pinch parity:** TalkBack, Switch Access, and keyboard users MUST be able to switch between `Day`, `Week`, and `Month` via the top-bar zoom selector and jump to `Today` via the Today action button without performing any multi-touch gesture.
- **Color-independent food/drink cues:**
  - `DAY` and `WEEK` pair color accents with explicit `ic_food` / `ic_drink` vector icons and text labels.
  - `MONTH` differentiates food and drink using **both distinct shapes (rounded square vs. circle) and distinct theme colors (`primary` vs. `tertiary`)**, meeting WCAG 2.1 SC 1.4.1 (Use of Color) across light, dark, and dynamic color schemes.
- **Touch targets & semantics:**
  - Every interactive element (item rows, Week chips/day headers, Month day cells, zoom control, Today button) MUST meet the `48.dp` minimum touch target size.
  - Month headers, Week range headers, and Day gutters MUST carry `semantics { heading() }`.
  - Month day cells MUST merge into clear accessibility descriptions announcing the date, whether it is today, and item counts (e.g., `"November 21, Today, 2 meals, 1 drink"` or `"November 19, no items"`).
  - Zoom level transitions MUST announce the new active view politely (`LiveRegionMode.Polite` or `paneTitle` / accessibility announcement, e.g., `"Week view"` / `"Month view"` / `"Day view"`).
- **Internationalization & RTL:**
  - Respect `WeekFields.of(locale).firstDayOfWeek` for Week sections and Month grids.
  - Format all dates, month names, week ranges, and weekday headers via `DateTimeFormatting` skeletons.
  - All user-visible strings and plurals MUST reside in `strings.xml` with full RTL mirroring support.

---

## 9. Privacy & Security Alignment

- **Zero new permissions or network activity:** The home calendar view operates 100% locally on the encrypted SQLCipher database and in-memory Coil thumbnail cache.
- **No plaintext IPC leakage:** Any `SavedStateHandle` / `rememberSaveable` state used by the home view MUST hold only non-sensitive UI navigation state (`CalendarZoomLevel`, `ItemType?`, `LocalDate` epoch day, `fabMenuExpanded`) — never item descriptions, locations, or photo paths.
- **StrictMode compliance:** All database reads and heavy bucketing remain strictly off the main thread in debug and release builds.

---

## 10. Required Verification & Compliance Checks

A conforming implementation MUST verify these behaviors through automated tests:

1. **Grouping & Calendar Projection Unit Tests (`LogViewModelTest`, `DateTimeFormattingTest`):**
   - Verify `DAY` reverse-chronological grouping, month boundary flags, and Today anchor when today has no items.
   - Verify `WEEK` bucketing respects locale first-day-of-week (e.g., `Locale.US` Sunday-start vs. `Locale.UK`/`Locale.GERMANY` Monday-start) and crosses month/year boundaries accurately.
   - Verify `MONTH` grid generation (leading empty cells, leap-year February, 4/5/6-row months, continuous months back to earliest item, food vs. drink counts).
   - Verify DST transition dates, timezone changes, midnight rollovers, future-dated items, and `All`/`Food`/`Drinks` filtering across all three zoom levels.
   - Verify cold-start initialization always begins at `CalendarZoomLevel.DAY` anchored on `today`.
2. **Pinch State-Machine Unit Tests:**
   - Verify scale thresholds and hysteresis (`DAY -> WEEK -> MONTH` on pinch-out, `MONTH -> WEEK -> DAY` on spread-in, spring-back below threshold, boundary clamping at `DAY` and `MONTH`).
   - Verify focal-date resolution and nearest-populated-date fallback when zooming into an empty date.
3. **Compose UI & Accessibility Instrumented Tests (`MealLoggingUiTest` / `HomeCalendarUiTest`):**
   - Verify two-finger `pinch` gestures transition `DAY -> WEEK -> MONTH` and back `MONTH -> WEEK -> DAY` while keeping the focal date visible.
   - Verify top-bar zoom selector switches cleanly across all three levels without multi-touch.
   - Verify tapping a populated Month day cell zooms to `DAY` view on that date, tapping a Week item chip opens the Editor, and tapping **Jump to today** scrolls back to `today`.
   - Verify multi-touch pinch over a `DAY` item row does not trigger swipe-to-delete.
   - Run Google Accessibility Test Framework (`enableAccessibilityChecks()`) across `DAY`, `WEEK`, and `MONTH` views (including contrast, touch target size `>= 48.dp`, and content descriptions).
4. **Static Analysis & Build Checks:**
   - Pass `./gradlew spotlessCheck lintDebug detektMain detektTest detektDebugAndroidTest testDebugUnitTest verifyReleaseManifestPrivacy assembleDebug assembleRelease` and `npm run format:check`.
