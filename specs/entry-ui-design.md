# Entry UI Specification

## 1. Purpose, Scope, and Design Principles

This specification defines the visual design, layout anatomy, component structure, typography, accessibility, and verification requirements for **logged and planned entries** (`LogEntry` and `PlannedEntry`) in **Morsel** (`fyi.morsel`).

It governs the two surfaces where users read and interact with entries most frequently:

1. **Day Timeline Entry Cards** ([`DayEntryCards.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt)): single-item one-off cards, slotted and multi-item meal cards, and planned meal cards.
2. **Entry Editor & Detail Screen** ([`EditorScreen.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt)): creating, reading, and editing single-item and multi-item entries.

This specification builds on Morsel's Material 3 Expressive design system in [`ui-style.md`](./ui-style.md) and preserves every functional, privacy, encryption, accessibility, offline, and device-support invariant in [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-planning.md`](./meal-planning.md), [`food-autocomplete.md`](./food-autocomplete.md), [`on-device-ai.md`](./on-device-ai.md), [`routing.md`](./routing.md), and [`device-support.md`](./device-support.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Editorial clarity at a glance:** Logged entries sit on warm, unwashed paper surfaces (`surfaceContainerLow`) with `titleMedium` primary descriptions, consistent top-right tabular timestamps (`tnum`), and a uniform left text rail across every entry in a day.
2. **Intentional color accents on neutral surfaces:** Food (`primary`) and Drink (`tertiary`) distinctions live in compact tonal icon badges and top-rail icons rather than full-card color washes, keeping text contrast high and meal photography natural.
3. **Structured, scannable metadata:** Time, entry slot, preparation tags, and locations occupy dedicated visual slots so place names and preparation tags stay readable without crowding a single truncated line.
4. **Content-first editor with calm tonal grouping:** Photos (when present) and the meal description take immediate priority inside clean `MorselCard` containers; shared occasion details (`Entry slot`, `Time`, `Location`) live together in one grouped card; and single-line horizontal chip strips prevent multi-row chip sprawl.
5. **Fast, low-friction capture:** Core actions—switching Food/Drink, picking **Preparation** (`Origin`) or **Entry slot**, tapping `+ Add item`, and typing directly into the focused description field on new entries—remain one tap away.

---

## 2. Timeline Entry Cards (`DayEntryCards.kt`)

### 2.1 Surface, Shape & Accent Rules

| Property               | Specification                                                                                                                                              |
| ---------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Logged card container  | `MaterialTheme.colorScheme.surfaceContainerLow` (`0.dp` shadow elevation). Full-card translucent container washes MUST NOT be applied.                     |
| Planned card container | `MaterialTheme.colorScheme.surfaceContainer` with a `1.dp` dashed `outlineVariant` border (`20.dp` corner radius).                                         |
| Card shape             | `MaterialTheme.shapes.large` (`20.dp`).                                                                                                                    |
| Card internal padding  | `16.dp` horizontal, `14.dp` top, `14.dp` bottom (`6.dp` bottom when a `48.dp` `+ Add item` button is present; `10.dp` bottom on actionable planned cards). |
| Food tonal badge       | `24.dp` rounded-`8.dp` `Surface` in `primaryContainer` with a `14.dp` `ic_food` icon tinted `onPrimaryContainer` (multi-item rows and planned cards).      |
| Drink tonal badge      | `24.dp` rounded-`8.dp` `Surface` in `tertiaryContainer` with a `14.dp` `ic_drink` icon tinted `onTertiaryContainer` (multi-item rows and planned cards).   |
| Single-item type icon  | `16.dp` `ic_food` (`primary`) or `ic_drink` (`tertiary`) inline in the top rail.                                                                           |
| Swipe-to-delete reveal | End-to-start `SwipeToDismissBox` clipped to `shapes.large`, `errorContainer` fill with an `onErrorContainer` delete icon (`20.dp` horizontal padding).     |

### 2.2 Unified 3-Zone Card Anatomy

Every logged entry card follows one predictable reading path: a **top rail** with a right-aligned tabular timestamp, a **left-aligned content body** with an optional **trailing photo column**, and an **optional quiet footer**.

#### Variant A — Single-Item Entry (`items.size == 1`)

Every card opens with a compact **Top Rail** (`EntryTopRail`) so the tabular timestamp stays pinned to the top-end corner without colliding with trailing thumbnails or multi-line descriptions:

```text
┌──────────────────────────────────────────────────────────┐
│  🍽 Food                                        12:30 PM │  ← Unified top rail (type cue | tnum time)
│                                                          │
│  Sourdough avocado toast with       ┌──────────┐         │  ← Left text starts at 16dp
│  poached egg and chili flakes       │  72×72   │         │  ← Trailing photo preserves left margin
│                                     │  photo   │         │
│  [Home made]                        │     [+2] │         │  ← Optional 8dp tonal origin pill
│  ──────────────────────────────────────────────────────  │  ← Hairline only when footer exists
│  📍 Home                                                 │  ← Dedicated un-truncated location row
└──────────────────────────────────────────────────────────┘
```

Without a photo or location (such as a quick drink), the card stays compact and airy:

```text
┌──────────────────────────────────────────────────────────┐
│  ☕ Drink                                        8:15 AM │  ← Tertiary slate icon + label | tnum time
│                                                          │
│  Oat milk cortado                                        │  ← titleMedium (16sp Medium)
│  [Takeout]                                               │  ← Optional 8dp tonal origin pill
└──────────────────────────────────────────────────────────┘
```

**Top Rail Rules across all logged card variants:**

- **Slotted entry (`slot != null`):** Leading entry slot title (`Breakfast`, `titleSmall`, `onSurface`)—paired with a `16.dp` Food/Drink icon when `items.size == 1`—and a trailing tabular timestamp (`labelMedium.tabularNumbers()`, `onSurfaceVariant`).
- **Unslotted single-item (`slot == null && items.size == 1`):** Leading `16.dp` tinted Food (`primary`) or Drink (`tertiary`) icon + type label (`Food` / `Drink`, `labelMedium`, `onSurfaceVariant`), and a trailing tabular timestamp.
- **Unslotted multi-item (`slot == null && items.size >= 2`):** Leading pluralized item count (`2 items`, `labelMedium`, `onSurfaceVariant`), and a trailing tabular timestamp.

#### Variant B — Multi-Item Entry (`items.size >= 2`)

```text
┌──────────────────────────────────────────────────────────┐
│  Breakfast                                       8:15 AM │  ← titleSmall (onSurface) | tnum time
│                                                          │
│  [🍽]  Granola with Greek yogurt    ┌────────┐           │  ← 24dp tonal badge | bodyLarge | 56dp photo
│        and fresh berries            │ 56×56  │           │
│        [Home made]                  └────────┘           │
│        ········································          │  ← Inset hairline divider (34dp start inset)
│  [☕]  Iced oat milk latte                               │  ← 24dp slate badge | bodyLarge
│        [Takeout]                                         │
│  ──────────────────────────────────────────────────────  │  ← Footer divider (when location or Today +Add)
│  📍 Ritual Coffee Roasters                   + Add item  │  ← Location and Today action share one row
└──────────────────────────────────────────────────────────┘
```

#### Variant C — Planned Meal Card (`PlannedDayEntryCard`)

```text
┌ - - - - - - - - - - - - - - - - - - - - - - - - - - - - -┐  ← 1dp dashed outlineVariant, surfaceContainer
│  [Planned]  Lunch                               12:30 PM │  ← secondaryContainer pill + titleSmall | tnum time
│                                                          │
│  [🍽]  Chicken grain bowl with roasted sweet potato      │  ← 24dp Food badge | bodyLarge
│  [☕]  Sparkling lime water                              │  ← 24dp Drink badge | bodyLarge
│  ──────────────────────────────────────────────────────  │  ← Rendered on Today / non-future plans only
│  [ ✓ Log ]   [ 📷 Log with photo ]                 Skip  │  ← Unified FlowRow action bar
└ - - - - - - - - - - - - - - - - - - - - - - - - - - - - -┘
```

### 2.3 Timeline Card Spacing & Detail Rules

- **Consistent left rail:** Because thumbnails sit on the trailing (`end`) side, every card's primary text starts `16.dp` from the card start edge (and child item descriptions inside multi-item cards align uniformly at `16.dp + 24.dp + 10.dp = 50.dp`, with `34.dp`-inset hairline dividers between child rows).
- **Single-item slotted cards:** A slotted entry with `1` item uses the slot top rail (`[🍽] Breakfast` ——— `8:15 AM`) together with the `titleMedium` description and `72.dp` rounded (`14.dp`) trailing thumbnail. Entries with `2+` items render `MultiItemChildRow`s with `24.dp` `ItemTypeBadge`s, `bodyLarge` descriptions, and `56.dp` rounded (`12.dp`) trailing thumbnails.
- **No duplicate type icon on single-item cards:** Single-item cards identify Food vs. Drink via the `16.dp` icon in `EntryTopRail` and do not repeat a second badge beside the description.
- **Preparation pill (`OriginPill`):** Rendered only when `item.origin != null`, using `Surface(shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.surfaceContainerHigh)` with `labelSmall` (`onSurfaceVariant`), `8.dp` horizontal padding, and `3.dp` vertical padding.
- **Combined footer (`EntryCardFooter`):**
  - Rendered only when `location != null` or (`isToday && (slot != null || items.size > 1)`).
  - When both a location and Today's `+ Add item` action are present, they share a single horizontal row: `location` receives `weight(1f)` (`maxLines = 1`, `TextOverflow.Ellipsis`) and `+ Add item` sits on the trailing end with a `48.dp` minimum touch target.
- **Planned card action bar (non-future plans only):**
  - Uses a `FlowRow` below a hairline divider so actions wrap gracefully on compact `320.dp` widths and at `200%` font scale without clipping:
    - Primary: `FilledTonalButton` (`48.dp` min height) with `Icons.Filled.Check`, concise `"Log"` label, and slot-scoped semantic `contentDescription` (`"Log planned Lunch"`).
    - Secondary: `OutlinedButton` (`48.dp` min height) with `ic_camera` and `"Log with photo"`.
    - Tertiary: `TextButton` (`48.dp` min height) labeled `"Skip"`.
- **Tabular numerals:** All timestamps (`8:15 AM`) and photo count badges (`+2`) MUST apply `.tabularNumbers()`.

---

## 3. Entry Editor & Detail Screen (`EditorScreen.kt`)

### 3.1 Top App Bar

- **Navigation icon:** Back arrow wired to `handleBack` (invoking the unsaved-changes discard dialog when `uiState.hasUnsavedChanges` is true, mirroring `BackHandler`).
- **Title:** Single-line contextual `titleLarge` title (`New meal`, `Edit meal`, `Log drink`, `Edit drink`, `New entry`, `Edit entry`).
- **Actions:**
  - Edit mode only: `Delete` `IconButton` (`48.dp`).
  - Primary CTA: `FilledTonalButton` pill (`48.dp` min height, `8.dp` trailing padding) labeled `"Save"`, enabled whenever `uiState.canSave` is true.

### 3.2 Calm 3-Zone Editorial Layout

The scrollable editor body (`MaxContentWidth = 600.dp`, `16.dp` horizontal padding, `8.dp` vertical padding, `12.dp` spacing between sections) groups controls into **three calm tonal sections** using [`MorselCard`](../apps/android/app/src/main/java/fyi/morsel/ui/common/MorselComponents.kt) (`surfaceContainerLow`, `20.dp` corners):

```text
┌──────────────────────────────────────────────────────────┐
│ ←  Edit meal                               🗑   [ Save ] │  ← TopAppBar w/ FilledTonalButton Save pill
├──────────────────────────────────────────────────────────┤
│  (Optional) Planned Meal Banner / Error Banner           │
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │  ← Zone 1: Per-Item Card (MorselCard)
│  │  (Multi-item only: Item 1                       ×) │  │
│  │  [ 🍽 Food | ☕ Drink ]                            │  │  ← Connected M3 Expressive toggle group
│  │                                                    │  │
│  │  Photos (2/5)                                      │  │  ← Carousel ONLY when photos exist
│  │  ┌────────┐  ┌────────┐                            │  │     (96×96, 14dp corners, 48dp remove)
│  │  │photo 1×│  │photo 2×│                            │  │
│  │  └────────┘  └────────┘                            │  │
│  │  [ ✨ Describe photo ]                             │  │  ← Inline PhotoAnalysisBar (when available)
│  │                                                    │  │
│  │  ┌──────────────────────────────────────────────┐  │  │  ← Paper-filled OutlinedTextField
│  │  │ Avocado toast with poached egg and chili     │  │  │     (surfaceContainerLowest fill,
│  │  │ flakes                                       │  │  │      shapes.medium 16dp)
│  │  └──────────────────────────────────────────────┘  │  │
│  │  (Inline FoodAutocompletePanel / ChipStrip)        │  │
│  │                                                    │  │
│  │  [ 📷 Take photo ]  [ 🖼 Choose photo ]            │  │  ← Quiet photo actions (when < 5 photos)
│  │                                                    │  │
│  │  Origin                                            │  │
│  │  [Home made] [Pre-made] [Takeout] [Dining out] →   │  │  ← Single-line horizontal LazyRow
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│                 [ + Add another item ]                   │  │  ← OutlinedButton (48dp min height)
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │  ← Zone 2: EditorOccasionDetailsCard
│  │  Meal                                              │  │
│  │  [Breakfast] [Morning snack] [Lunch] [Dinner] →    │  │  ← Single-line horizontal LazyRow
│  │  ────────────────────────────────────────────────  │  │  ← Hairline divider (outlineVariant 45%)
│  │  🕒  Eaten at                                   ›  │  │  ← Tappable 56dp row (stacked overline
│  │      Today, 12:30 PM                               │  │     + tnum value, merged semantics)
│  │  ────────────────────────────────────────────────  │  │  ← Hairline divider
│  │  📍  Location                                  ×   │  │  ← Tappable 56dp row (Location overline
│  │      Ritual Coffee Roasters                        │  │     + place label/address + clear button)
│  │      Valencia Street, San Francisco                │  │
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  Created Nov 22, 12:30 PM · Edited Nov 22, 12:34 PM      │  ← Zone 3: Quiet tnum metadata footer
└──────────────────────────────────────────────────────────┘
```

### 3.3 Zone-by-Zone Editor Specification

#### Zone 1 — Per-Item Card (`MorselCard` + `EditorItemFields`)

1. **Unified single-item & multi-item container:** Every item renders inside a `MorselCard` (`surfaceContainerLow`, `20.dp` corners, `16.dp` padding, `12.dp` vertical spacing). Multi-item entries include a subtle `Item N` header (`titleSmall`, `onSurfaceVariant`) and a `48.dp` trailing remove `IconButton`.
2. **Food / Drink connected toggle (`ItemTypeSelector`):** Uses M3 Expressive connected `ToggleButton` shapes (`ButtonGroupDefaults.connectedLeadingButtonShapes()` / `connectedTrailingButtonShapes()`), `Role.RadioButton` semantics, and `48.dp` touch target height. When on-device AI suggests switching type, `ItemTypeSuggestionBanner` renders directly underneath.
3. **Conditional photo strip (`EditorPhotoCarousel`) & AI bar (`PhotoAnalysisBar`):**
   - **When `photoFileNames.isNotEmpty()`:** Renders a quiet `Photos (N/5)` caption (`labelSmall.tabularNumbers()`, `onSurfaceVariant`) above a horizontal `LazyRow` of `96.dp × 96.dp` rounded (`14.dp`) thumbnails with tap-for-fullscreen encrypted lightbox and a `48.dp` accessible top-end remove target (`24.dp` visual dark circle). `PhotoAnalysisBar` (`Describe photo` / `Analyzing photo…`) sits directly underneath so the photo strip, AI status, and description field stay visible above the soft keyboard on compact `320×640` screens.
   - **When `photoFileNames.isEmpty()`:** The top photo block is omitted so the description field sits immediately near the top of the card.
4. **Paper-surface description field:** `OutlinedTextField` uses `shape = MaterialTheme.shapes.medium` (`16.dp`), `surfaceContainerLowest` container color, `outlineVariant` unfocused border, `bodyLarge` text, and `minLines = if (showHeader) 2 else 3`. It wraps input in `IncognitoTextInput`, syncs caret position via `rememberSyncedTextFieldValue`, auto-focuses once on new single-item entries, and renders inline `FoodAutocompleteChipStrip` / `FoodAutocompletePanel` below.
5. **Quiet photo actions (`EditorPhotoActions`):** Renders `Take photo` (when `canAddFromCamera`) and `Choose photo` (`AssistChip`s, `48.dp` min height) in a `FlowRow` directly beneath the description field whenever `canAddPhoto` is true, plus any inline `photo_import_error` message.
6. **Single-line Preparation strip (`OriginSelector`):** Renders the 4 optional single-select preparation `FilterChip`s (`Home made`, `Pre-made`, `Takeout`, `Dining out`, `48.dp` min height) in a single-line horizontally scrollable `LazyRow` (`8.dp` spacing).

#### Zone 2 — Grouped Occasion & Details Card (`EditorOccasionDetailsCard`)

One `MorselCard` (`surfaceContainerLow`, `20.dp` corners) groups the entry's shared occasion metadata, separated by `outlineVariant.copy(alpha = 0.45f)` hairline dividers:

1. **Entry slot (`EntrySlotSelector`):** Quiet `Entry slot` label (`labelMedium`, `onSurfaceVariant`) above a single-line horizontally scrollable `LazyRow` (`16.dp` horizontal `contentPadding`, `8.dp` spacing) of the 5 `EntrySlot` `FilterChip`s (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`, `48.dp` min height).
2. **Time row:** Full-width clickable row (`minHeight = 56.dp`, merged semantics carrying `consumedAtCd`) with a leading `20.dp` `ic_schedule` icon, stacked contextual overline (`Eaten at` / `Drunk at` / `Time`, `labelMedium`, `onSurfaceVariant`) above the tabular date/time (`bodyLarge.tabularNumbers()`, `onSurface`), and a trailing chevron. Tapping opens the DatePicker → TimePicker sequence.
3. **Location row:** Full-width clickable row (`minHeight = 56.dp`) with a leading `20.dp` `Icons.Filled.Place` icon (`primary` when attached, `onSurfaceVariant` when unset), stacked `Location` overline (`labelMedium`, `onSurfaceVariant`) above either `"Add location"` (`bodyLarge`, `onSurfaceVariant`, with trailing chevron) or `location.label` (`bodyLarge`, `onSurface`, `maxLines = 2`) + optional `location.address` (`bodySmall`, `onSurfaceVariant`, `maxLines = 2`) and a trailing `48.dp` remove `IconButton` (`contentDescription = "Remove location"`).

#### Zone 3 — Quiet Metadata Footer (Edit Mode Only)

When `uiState.isEditMode && createdAt != null && updatedAt != null`, a single `bodySmall.tabularNumbers()` line (`onSurfaceVariant`, `4.dp` horizontal padding) displays `Created <datetime> · Edited <datetime>`.

---

## 4. Accessibility, Adaptive & Privacy Invariants

1. **Touch targets (ATF compliance):** Every interactive element (entry cards, `+ Add item`, planned card `Log` / `Log with photo` / `Skip`, photo remove targets, `Food`/`Drink` toggles, `Origin` and `Meal` chips, photo action chips, Time and Location rows, and the Save pill) MUST maintain `>= 48.dp × 48.dp` touch targets and pass `composeRule.enableAccessibilityChecks()` on compact `320×640` displays.
2. **Contrast (`>= 4.5:1` WCAG AA):** Neutral `surfaceContainerLow` cards keep text contrast high across Light, Dark, and Dynamic Color themes. All text and icon pairings MUST use paired Material 3 tokens (`onSurface` on `surfaceContainerLow`, `onPrimaryContainer` on `primaryContainer`, `onTertiaryContainer` on `tertiaryContainer`, `onSurfaceVariant` on `surfaceContainerHigh`).
3. **200% font scale & compact `320.dp` width:**
   - Timeline entry cards keep top-rail timestamps single-line (`maxLines = 1`, `softWrap = false`) while leading labels ellipsize cleanly via `weight(1f)`.
   - Planned card actions live inside a `FlowRow` so buttons wrap cleanly at `200%` font scale without clipping.
   - Editor Time and Location rows stack their `labelMedium` overline above their `bodyLarge` value so neither label nor value truncates at `200%` font scale.
4. **RTL support:** All horizontal layouts use `start`/`end` padding and natural Compose `Row` mirroring so trailing thumbnails and top-end timestamps mirror cleanly in RTL locales.
5. **TalkBack semantics:**
   - Entry cards expose a clear reading order (slot/type → time → descriptions + preparation tags → photo count → location) and preserve custom `Delete` and `Add item` accessibility actions.
   - Trailing thumbnails expose `clearAndSetSemantics { contentDescription = photoDescription }` (`"Meal photo"`, `"Meal photo, plus 2 more"`, etc.).
6. **Encryption & privacy hygiene:**
   - All photos load strictly via in-memory `EncryptedPhotoRequest`s in `DAY` view and `EditorScreen` only, using `thumbnail = true` only where the `320 px` thumbnail is large enough (zero disk cache, zero thumbnail decoding in `WEEK` / `MONTH` views).
   - `EditorScreen` preserves `IncognitoTextInput`, encrypted `EntryDraftRepository` drafts, zero plaintext in `SavedStateHandle`, and `DarkSystemBarsEffect` on the full-screen photo lightbox.

---

## 5. Verification Requirements

| Layer                     | Test / Check                                                                                                                                                                                                                                                                                                                                                                                                                                      | Coverage                                                                                                                                |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------- |
| **Compose Previews**      | `@PreviewLightDark` in [`DayEntryCards.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt) and [`EditorScreen.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt)                                                                                                                                                                                                                                 | Light and Dark visual inspection of one-off, photo-backed (`+2`), multi-item, planned, new, and edit states.                            |
| **Instrumented UI (ATF)** | [`MealLoggingUiTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/MealLoggingUiTest.kt), [`EditorScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/editor/EditorScreenTest.kt), [`PlanMealScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/plan/PlanMealScreenTest.kt), [`FoodAutocompleteUiTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/autocomplete/FoodAutocompleteUiTest.kt) | End-to-end single-item, multi-item, photo badge, location, AI description, autocomplete, and planned-card flows under ATF checks.       |
| **200% Font Scale (ATF)** | [`UiStyleAccessibilityTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/theme/UiStyleAccessibilityTest.kt) (`dayEntryCards_darkThemeAt200PercentFontScale_passesAtf`, `editorScreen_lightThemeAt200PercentFontScale_passesAtf`)                                                                                                                                                                                                       | Verifies `SwipeableDayEntryCard`, `PlannedDayEntryCard`, and `EditorScreen` in Light and Dark themes at `200%` font scale on `320×640`. |
| **Static & Build Checks** | `./gradlew spotlessCheck detektMain detektTest detektDebugAndroidTest lintDebug testDebugUnitTest verifyReleaseManifestPrivacy`                                                                                                                                                                                                                                                                                                                   | Formatting, static analysis, zero unused resources/warnings, JVM unit tests, and release manifest privacy invariants.                   |
