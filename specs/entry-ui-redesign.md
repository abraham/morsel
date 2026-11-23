# Entry UI Redesign Specification

## 1. Purpose, Scope, and Problem Statement

This specification defines a modern, calm, editorial redesign for how a **logged or planned entry** (`LogEntry` and `PlannedEntry`) is rendered and edited in **Morsel** (`fyi.morsel`).

It covers the two surfaces where users read and interact with entries most frequently:

1. **Day Timeline Entry Cards** ([`DayEntryCards.kt`](../app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt)): single-item one-off cards, slotted/multi-item meal cards, and planned meal cards.
2. **Entry Editor & Detail Screen** ([`EditorScreen.kt`](../app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt)): creating, reading, and editing single-item and multi-item entries.

It builds directly on Morsel's Material 3 Expressive design system in [`ui-style.md`](./ui-style.md) and preserves every functional, privacy, encryption, accessibility, offline, and device-support invariant in [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-planning.md`](./meal-planning.md), [`food-autocomplete.md`](./food-autocomplete.md), [`on-device-ai.md`](./on-device-ai.md), [`routing.md`](./routing.md), and [`device-support.md`](./device-support.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### 1.1 Diagnosis — Why the Current Entry UI Feels Messy & Hard to Read

Audit of the current [`DayEntryCards.kt`](../app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt) and [`EditorScreen.kt`](../app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt) reveals seven concrete readability defects:

1. **Muddy full-card color tinting:** Stacking `primaryContainer.copy(alpha = 0.42f)` / `tertiaryContainer.copy(alpha = 0.42f)` over `surfaceContainerLow` washes out food photography, lowers text contrast, and breaks the warm-paper surface hierarchy defined in [`ui-style.md`](./ui-style.md).
2. **Two conflicting card layouts in the same timeline:** Single-item one-off cards place metadata (`12:15 PM · Home made · Cafe`) _underneath_ the description, while slotted/multi-item cards place metadata (`Breakfast · 8:15 AM · Home`) _above_ the items. Timestamps jump vertically from card to card instead of forming a scannable column.
3. **Jagged left text alignment from leading thumbnails:** Placing a `56.dp` thumbnail on the leading (`start`) edge shifts text `68.dp` right on photo entries while non-photo entries start at `12.dp`, breaking vertical eye tracking down a day.
4. **Middle-dot metadata soup:** Combining time, slot, origin, and location into a single `maxLines = 1` dot-separated string truncates place names and origins on compact phones and flattens visual hierarchy.
5. **Bloated card footers & scattered planned actions:** Every slotted Today card reserves a full-width `48.dp` bottom row solely for `+ Add item`, and Today's planned cards split actions across three regions (top-right checkmark icon button + bottom-left `Log with photo` + bottom-right `Skip`).
6. **Flat, ungrouped editor wall:** `EditorScreen` stacks 10+ controls directly on bare `surface` with no tonal grouping, wraps 9+ unselected chips across multi-row `FlowRow`s (`Origin` + `Meal`), and renders `"Photos (0/5)"` plus two chips _above_ the description field even when no photos are attached.
7. **Heavy multi-item editor chrome:** Multi-item meals wrap each item in a hard-bordered `OutlinedCard` repeating a full-width `Food | Drink` toggle, empty photo chrome, and 4 `Origin` chips—turning a two-item meal (e.g., toast + coffee) into multiple screens of scrolling.

### 1.2 Design Goals

1. **Editorial clarity at a glance:** Warm unwashed paper cards (`surfaceContainerLow`), crisp typography (`titleMedium` descriptions), consistent right-rail tabular timestamps (`tnum`), and laser-aligned left text margins across every entry in a day.
2. **Intentional color accents, never washed surfaces:** Distinguish Food (`primary`) vs. Drink (`tertiary`) via compact tonal icon badges—keeping card backgrounds neutral so meal photos and text remain crisp.
3. **Structured, scannable metadata:** Separate time, meal slot, origin tags, and locations into dedicated, predictable visual slots instead of one truncated string.
4. **Content-first editor with calm tonal grouping:** Photos (when present) and the meal description take immediate visual priority inside clean `MorselCard` containers; optional metadata (`Meal`, `Time`, `Location`) lives together in one structured `"Details"` card, and horizontal single-row chip strips eliminate multi-row `FlowRow` sprawl.
5. **Zero extra taps for core workflows:** Fast 1-tap Food/Drink switching, 1-tap `Origin` and `Meal` selection, 1-tap `+ Add item`, and immediate description focus on new entries MUST be preserved.

---

## 2. Timeline Entry Cards (`DayEntryCards.kt`)

### 2.1 Surface, Shape & Accent Rules

| Property               | Specification                                                                                                                                                 |
| ---------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Card container color   | `MaterialTheme.colorScheme.surfaceContainerLow` (`0.dp` shadow elevation). Full-card translucent container washes MUST be removed.                            |
| Planned card container | `MaterialTheme.colorScheme.surfaceContainer` with `1.dp` dashed `outlineVariant` border (`20.dp` corner radius).                                              |
| Card shape             | `MaterialTheme.shapes.large` (`20.dp`).                                                                                                                       |
| Card internal padding  | `16.dp` horizontal, `14.dp` vertical (`12.dp` spacing between major zones).                                                                                   |
| Food tonal icon badge  | `28.dp` (one-off) / `24.dp` (multi-item child) rounded-`10.dp` `Surface` in `primaryContainer` with `16.dp`/`14.dp` `ic_food` tinted `onPrimaryContainer`.    |
| Drink tonal icon badge | `28.dp` (one-off) / `24.dp` (multi-item child) rounded-`10.dp` `Surface` in `tertiaryContainer` with `16.dp`/`14.dp` `ic_drink` tinted `onTertiaryContainer`. |
| Swipe-to-delete reveal | End-to-start `SwipeToDismissBox` clipped to `shapes.large`, `errorContainer` fill with `onErrorContainer` delete icon (`20.dp` end padding).                  |

### 2.2 Unified 3-Zone Card Anatomy

Every logged entry card shares the same predictable reading path: **left-aligned content column**, **top-right tabular timestamp**, **trailing photo column**, and an **optional quiet footer**.

#### Variant A — Single-Item One-Off Entry (`slot == null && items.size == 1`)

Every card begins with a crisp, ultra-compact **Top Rail** (`20.dp` min height) so the right-rail timestamp (`tnum`) is always pinned to the exact top-right corner with zero collision against trailing thumbnails or long descriptions:

```text
┌──────────────────────────────────────────────────────────┐
│  🍽 Food                                        12:30 PM │  ← Unified top rail (type cue | tnum time)
│                                                          │
│  Sourdough avocado toast with       ┌──────────┐         │  ← Left text ALWAYS starts at 16dp
│  poached egg and chili flakes       │  72×72   │         │  ← Trailing photo NEVER shifts text
│                                     │  photo   │         │
│  [Home made]                        │     [+2] │         │  ← Clean tonal origin tag (if set)
│  ──────────────────────────────────────────────────────  │  ← Hairline only when footer exists
│  📍 Home                                                 │  ← Clean un-truncated place line
└──────────────────────────────────────────────────────────┘
```

Without a photo or location (e.g., a quick drink), the card collapses gracefully into a sleek, airy two-line row with zero wasted vertical chrome:

```text
┌──────────────────────────────────────────────────────────┐
│  ☕ Drink                                        8:15 AM │  ← Tertiary slate icon + label | tnum time
│                                                          │
│  Oat milk cortado                                        │  ← titleMedium (16sp Medium)
│  [Takeout]                                               │  ← Optional 8dp tonal origin pill
└──────────────────────────────────────────────────────────┘
```

**Top Rail Rules across all card variants:**

- **Slotted entry (`slot != null`):** Leading meal slot title (`Breakfast`, `titleSmall`, `onSurface`) — paired with a `16.dp` Food/Drink icon when `items.size == 1` — and trailing tabular timestamp (`labelMedium.tabularNumbers()`, `onSurfaceVariant`).
- **Unslotted single-item (`slot == null && items.size == 1`):** Leading `16.dp` tinted Food (`primary`) or Drink (`tertiary`) icon + concise type label (`Food` / `Drink`, `labelMedium`, `onSurfaceVariant`), and trailing tabular timestamp.
- **Unslotted multi-item (`slot == null && items.size >= 2`):** Leading item count overline (e.g., `2 items`, `labelMedium`, `onSurfaceVariant`), and trailing tabular timestamp.

#### Variant B — Slotted or Multi-Item Entry (`slot != null || items.size > 1`)

```text
┌──────────────────────────────────────────────────────────┐
│  Breakfast                                       8:15 AM │  ← titleSmall (onSurface) | tnum time
│                                                          │
│  [🍽]  Granola with Greek yogurt    ┌────────┐           │  ← 24dp tonal badge | bodyLarge Medium | 56dp photo
│        and fresh berries            │ 56×56  │           │
│        [Home made]                  └────────┘           │
│        ········································          │  ← subtle inset hairline (outlineVariant 30%)
│  [☕]  Iced oat milk latte                               │  ← 24dp slate badge | bodyLarge Medium
│        [Takeout]                                         │
│  ──────────────────────────────────────────────────────  │  ← footer divider (when location or Today +Add)
│  📍 Ritual Coffee Roasters                   + Add item  │  ← Location + Today action share 1 clean row
└──────────────────────────────────────────────────────────┘
```

#### Variant C — Planned Meal Card (`PlannedDayEntryCard`)

```text
┌ - - - - - - - - - - - - - - - - - - - - - - - - - - - - -┐  ← 1dp dashed outlineVariant, surfaceContainer
│  [Planned]  Lunch                               12:30 PM │  ← secondaryContainer pill + titleSmall | tnum time
│                                                          │
│  [🍽]  Chicken grain bowl with roasted sweet potato      │  ← 24dp Food badge | bodyLarge
│  [☕]  Sparkling lime water                              │  ← 24dp Drink badge | bodyLarge
│  ──────────────────────────────────────────────────────  │  ← Only rendered on Today / non-future plans
│  [ ✓ Log ]   [ 📷 Photo ]                          Skip  │  ← Single unified action bar (3 clear priorities)
└ - - - - - - - - - - - - - - - - - - - - - - - - - - - - -┘
```

### 2.3 Timeline Card Spacing & Detail Rules

- **Consistent left rail:** Because thumbnails sit on the trailing (`end`) side, every card's primary text starts at `16.dp` from the card start edge (or `16.dp + 24.dp + 10.dp = 50.dp` consistently across all child items inside a multi-item card).
- **Single-item slotted card optimization:** When an entry has a `slot` (`Breakfast`) and only `1` item, it renders the Slot top rail (`Breakfast` ——— `8:15 AM`) and uses the richer **`72.dp` trailing thumbnail** + `titleMedium` description (avoiding unnecessary shrinking just because a slot is set). Once `items.size >= 2`, child rows use `24.dp` tonal type badges and `56.dp` trailing thumbnails.
- **No redundant type badge on single-item cards:** On single-item cards (both slotted and unslotted), the `16.dp` Food/Drink icon in the top rail (paired with `Breakfast` or `Food`/`Drink`) identifies the item type cleanly without repeating a second icon next to the description.
- **Origin pill styling:** Only rendered when `item.origin != null`. Uses `Surface(shape = MaterialTheme.shapes.extraSmall, color = MaterialTheme.colorScheme.surfaceContainerHigh)` with `labelSmall` (`onSurfaceVariant`), `8.dp` horizontal padding, `3.dp` vertical padding.
- **Footer compaction:**
  - If `location == null` and `!(isToday && (slot != null || items.size > 1))`, **no footer and no divider** are rendered.
  - When both `location != null` and Today's `+ Add item` are present, they share a single horizontal row (`location` gets `weight(1f)` with `maxLines = 1, TextOverflow.Ellipsis`; `+ Add item` stays compact on the trailing end with `48.dp` minimum touch height).
- **Planned card unified action bar (non-future plans only):**
  - Primary action: `FilledTonalButton` (`48.dp` min height) with leading `Icons.Filled.Check` and concise `"Log"` label (semantic contentDescription retains slot context, e.g., `"Log Lunch"`).
  - Secondary action: `OutlinedButton` or tonal chip button (`48.dp` min height) with leading camera/photo icon and `"Photo"` label (`contentDescription = "Log with photo"`).
  - Tertiary action: `TextButton` (`48.dp` min height) `"Skip"` aligned to the trailing end.
  - At `200%` font scale or compact `320.dp` width, the action bar MUST use `FlowRow` (or wrap gracefully) so buttons never clip or overlap.
- **Typography & tabular numerals:** All timestamps (`8:15 AM`) and photo count badges (`+2`) MUST apply `.tabularNumbers()`.

---

## 3. Entry Editor & Detail Screen (`EditorScreen.kt`)

### 3.1 Top App Bar

- **Navigation icon:** Back arrow (`handleBack` with existing unsaved-changes discard `BackHandler` and dialog).
- **Title:** Concise `titleLarge` title matching existing context (`New meal`, `Edit meal`, `Log drink`, `Edit drink`, `New entry`, `Edit entry`).
- **Actions:**
  - Edit mode only: `Delete` `IconButton` (`48.dp`, `onSurfaceVariant` tint).
  - Primary CTA: **`FilledTonalButton`** (or **`Button`** pill when `canSave == true`, disabled tonal state when `!canSave`, `48.dp` min touch target, `8.dp` trailing padding) labeled `"Save"`, replacing the low-emphasis `TextButton` so the completion action is unmistakably clear.

### 3.2 Calm 3-Zone Editorial Layout

Instead of dumping 10+ ungrouped controls directly on `surface`, the scrollable body (`MaxContentWidth = 600.dp`, `16.dp` horizontal padding, `16.dp` vertical spacing between sections) is organized into **three calm tonal sections** using `MorselCard` (`surfaceContainerLow`, `20.dp` corners, `16.dp` internal padding):

```text
┌──────────────────────────────────────────────────────────┐
│ ←  Edit meal                               🗑   [ Save ] │  ← TopAppBar w/ pill Save CTA
├──────────────────────────────────────────────────────────┤
│  (Optional) Planned Meal Banner / Error Banner           │
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │  ← Zone 1: Item Card (MorselCard)
│  │  [ 🍽 Food | ☕ Drink ]                (Item 1  ×) │  │  ← Compact connected toggle + remove
│  │                                                    │  │
│  │  ┌──────────┐  ┌──────────┐  ┌──────────┐          │  │  ← Photo carousel ONLY when
│  │  │ photo 1 ×│  │ photo 2 ×│  │  + Add   │          │  │     photos exist (112×112, 16dp)
│  │  └──────────┘  └──────────┘  └──────────┘          │  │
│  │  [ ✨ Describe photo ]                             │  │  ← Inline Gemma CTA (when available)
│  │                                                    │  │
│  │  ┌──────────────────────────────────────────────┐  │  │  ← Crisp paper-filled text field
│  │  │ Avocado toast with poached egg and chili     │  │  │     (surfaceContainerLowest fill,
│  │  │ flakes                                       │  │  │      shapes.medium 16dp)
│  │  └──────────────────────────────────────────────┘  │  │
│  │  (Inline FoodAutocompletePanel / ChipStrip)        │  │
│  │                                                    │  │
│  │  Origin                                            │  │
│  │  [Home made] [Pre-made] [Takeout] [Dining out] →   │  │  ← Single-line LazyRow (no 2-row wrap!)
│  │                                                    │  │
│  │  (When 0 photos:) [ 📷 Take photo ] [ 🖼 Gallery ] │  │  ← Quiet photo pills at card bottom
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│           [ + Add another item ]                         │  │  ← Clean tonal/outlined pill button
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │  ← Zone 2: Occasion & Details Card
│  │  Meal                                              │  │
│  │  [Breakfast] [Morning snack] [Lunch] [Dinner] →    │  │  ← Single-line LazyRow (no 3-row wrap!)
│  │  ────────────────────────────────────────────────  │  │  ← Hairline divider
│  │  🕒  Eaten at                   Today, 12:30 PM ›  │  │  ← Tappable 48dp+ list row (tnum)
│  │  ────────────────────────────────────────────────  │  │  ← Hairline divider
│  │  📍  Ritual Coffee Roasters                    ×   │  │  ← Tappable 48dp+ place row (+ clear)
│  │      Valencia Street, San Francisco                │  │
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  Created Nov 22, 12:30 PM · Edited Nov 22, 12:34 PM      │  ← Zone 3: Quiet tnum metadata footer
└──────────────────────────────────────────────────────────┘
```

### 3.3 Zone-by-Zone Editor Specification

#### Zone 1 — Per-Item Card (`MorselCard`, `surfaceContainerLow`, `20.dp` corners)

1. **Unified single-item & multi-item container:**
   - Both single-item and multi-item entries wrap each item in the same clean tonal `MorselCard` (`surfaceContainerLow`, `20.dp` corners, `16.dp` padding) instead of bare controls for 1 item and hard-bordered `OutlinedCard`s for 2+ items.
   - Multi-item entries show a subtle `Item N` label (`labelMedium`, `onSurfaceVariant`) and a `48.dp` trailing remove `IconButton` in the card header row.
2. **Compact Food / Drink Segmented Pill:**
   - Retains M3 Expressive connected `ToggleButton` shapes (`ButtonGroupDefaults.connectedLeadingButtonShapes()` / `connectedTrailingButtonShapes()`), `Role.RadioButton`, and `48.dp` touch target height, while tightening internal spacing so it feels crisp rather than oversized.
   - If Gemma suggests switching type (`suggestedItemType != null`), the `ItemTypeSuggestionBanner` appears cleanly directly below the toggle.
3. **Photo-First ONLY When Photos Exist (Zero Empty-State Bloat):**
   - **When `photoFileNames.isNotEmpty()`:**
     - Displays an editorial horizontal photo strip (`LazyRow`, `10.dp` spacing) immediately above the description field.
     - Thumbnails grow from `96.dp` to **`112.dp × 112.dp`** (`RoundedCornerShape(16.dp)`), preserving tap-for-fullscreen encrypted lightbox and the `48.dp` accessible top-end remove target (`24.dp` visual circle).
     - When `canAddPhoto == true` (`< 5` photos), displays a quiet photo count caption (`Photos 2/5`, `labelSmall.tabularNumbers()`, `onSurfaceVariant`) and keeps **Take photo** / **Choose photo** compactly aligned beneath the strip (or as trailing icon/text chips), never cluttering empty items.
   - **When `photoFileNames.isEmpty()`:**
     - The top photo block is **omitted completely** so the description input starts immediately near the top of the screen—keeping `"Log drink"` and text-first `"Log food"` ultra-fast and visually calm.
     - **Take photo** (when `canAddFromCamera`) and **Choose photo** appear as a quiet, single-line chip/button row at the bottom of the item card when `canAddPhoto == true`.
4. **Paper-Surface Description Input:**
   - `OutlinedTextField` uses `shape = MaterialTheme.shapes.medium` (`16.dp`), `unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest`, `focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest`, and `unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant` so the writing area reads as crisp stationery nestled inside the `surfaceContainerLow` card.
   - `minLines = if (isSingleEntry) 3 else 2` (compact enough to keep the rest of the card visible above the keyboard while expanding smoothly as the user types).
   - Preserves `IncognitoTextInput`, `rememberSyncedTextFieldValue`, initial auto-focus on new single-item entries, inline `FoodAutocompletePanel` / `FoodAutocompleteChipStrip`, and `PhotoAnalysisBar`.
5. **Single-Line Horizontal `Origin` Strip:**
   - Replace `FlowRow` with a horizontally scrollable `LazyRow` (`8.dp` spacing, edge-to-edge within card padding via `contentPadding`) of the 4 `Origin` `FilterChip`s (`Home made`, `Pre-made`, `Takeout`, `Dining out`), each `48.dp` min height.
   - Eliminates 2-row wrapping on compact `320.dp` screens while preserving 1-tap toggling and clear selected state.

#### Zone 2 — Grouped "Occasion & details" Card (`MorselCard`, `surfaceContainerLow`, `20.dp` corners)

Replaces the three scattered bare sections (`Meal`, `Eaten at`, `Location`) with **one cohesive tonal card** separated by hairline `HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))`:

1. **Meal Slot Row:**
   - Quiet section label (`Meal`, `labelMedium`, `onSurfaceVariant`) above a **single-line horizontally scrollable `LazyRow`** of the 5 `EntrySlot` `FilterChip`s (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`, `48.dp` min height).
   - Auto-scrolls or starts cleanly at `Breakfast`, eliminating the 2–3 row `FlowRow` chip wall.
2. **Time Row (`Eaten at` / `Drunk at` / `Time`):**
   - Full-width clickable row (`minHeight = 52.dp`, `clickable` with merged semantics and existing `consumedAtCd` content description).
   - Leading `20.dp` `ic_schedule` icon (`onSurfaceVariant`), contextual label (`Eaten at` / `Drunk at` / `Time`, `bodyMedium`, `onSurfaceVariant`), and trailing tabular value (`Today, 12:30 PM`, `labelLarge.tabularNumbers()`, `primary` or `onSurface`) with subtle chevron/affordance.
   - Tapping opens the existing DatePicker → TimePicker sequence.
3. **Location Row:**
   - Full-width clickable row (`minHeight = 52.dp`) inside the same Details card—no nested `OutlinedCard`!
   - Leading `20.dp` `Icons.Filled.Place` icon (`primary` when attached, `onSurfaceVariant` when unset).
   - **Unset:** `"Add location"` (`bodyLarge`, `onSurfaceVariant`).
   - **Attached:** `location.label` (`bodyLarge`, `onSurface`, `maxLines = 2`) with optional `location.address` subtitle (`bodySmall`, `onSurfaceVariant`, `maxLines = 2`), plus a trailing `48.dp` `Close` `IconButton` (`contentDescription = "Remove location"`).

#### Zone 3 — Quiet Metadata Footer (Edit Mode Only)

- Rendered below the Details card when `uiState.isEditMode && createdAt != null && updatedAt != null`:
  - `bodySmall.tabularNumbers()`, `onSurfaceVariant`, `padding(horizontal = 4.dp)`:
  - `"Created Nov 22, 12:30 PM · Edited Nov 22, 12:34 PM"`.

---

## 4. Accessibility, Adaptive & Privacy Invariants

All changes MUST uphold Morsel's strict non-negotiable standards:

1. **Touch Targets (ATF Compliance):** Every interactive element (entry cards, `+ Add item`, planned card `Log` / `Photo` / `Skip`, photo remove badges, `Food`/`Drink` toggles, `Origin` & `Meal` chips, Time & Location rows, Save pill) MUST maintain `>= 48.dp × 48.dp` touch targets and pass `composeRule.enableAccessibilityChecks()` on `320×640` (`ci36`).
2. **Contrast (`>= 4.5:1` WCAG AA):** Removing the `42%` color washes improves text contrast across both Light and Dark themes (and Dynamic Color). All text/icon pairings MUST use paired Material 3 tokens (`onSurface` on `surfaceContainerLow`, `onPrimaryContainer` on `primaryContainer`, `onTertiaryContainer` on `tertiaryContainer`, `onSurfaceVariant` on `surfaceContainerHigh`).
3. **200% Font Scale & Compact `320.dp` Width:**
   - Timeline entry cards: when font scale causes the top rail or footer to tighten, the timestamp stays single-line with `maxLines = 1` (`softWrap = false`) while the leading label gets `weight(1f)` and `TextOverflow.Ellipsis`.
   - Planned card action bar: uses `FlowRow` so `Log`, `Photo`, and `Skip` wrap cleanly onto two lines at `200%` font scale without clipping.
   - Editor Details Time row: stacks label above value gracefully (or wraps cleanly) if text overflows at `200%` font scale so neither label nor timestamp is truncated.
4. **RTL Support:** All horizontal layouts MUST use `start`/`end` padding and natural Compose `Row` mirroring so trailing thumbnails and right-rail timestamps mirror cleanly to the left in RTL locales.
5. **TalkBack Semantics:**
   - Single-item and multi-item cards MUST keep clear reading order (slot/type → time → item descriptions + origins → photo count → location) and preserve custom `Delete` and `Add item` accessibility actions.
   - Trailing thumbnails keep their existing `clearAndSetSemantics { contentDescription = photoDescription }` (`"Meal photo"`, `"Meal photo, plus 2 more"`, etc.).
6. **Zero Privacy / Encryption Regressions:**
   - All thumbnails remain strictly in-memory `EncryptedPhotoRequest(fileName, thumbnail = true)` in `DAY` view and `EditorScreen` only (zero disk cache, zero thumbnail decoding in `WEEK` / `MONTH` views).
   - `EditorScreen` keeps `IncognitoTextInput`, encrypted `EntryDraftRepository` persistence, zero plaintext in `SavedStateHandle`, and `DarkSystemBarsEffect` on the full-screen photo lightbox.

---

## 5. Compatibility & Test Impact Notes

Existing UI tests ([`MealLoggingUiTest`](../app/src/androidTest/java/fyi/morsel/ui/MealLoggingUiTest.kt), [`EditorScreenTest`](../app/src/androidTest/java/fyi/morsel/ui/editor/EditorScreenTest.kt), [`FoodAutocompleteUiTest`](../app/src/androidTest/java/fyi/morsel/ui/autocomplete/FoodAutocompleteUiTest.kt), [`UiStyleAccessibilityTest`](../app/src/androidTest/java/fyi/morsel/ui/theme/UiStyleAccessibilityTest.kt)) rely on specific visible strings and semantics that SHOULD be preserved (or deliberately updated in lockstep):

- **Preserved strings & content descriptions:**
  - `"Save"`, `"Delete meal"`, `"Delete drink"`, `"Delete entry"`, `"Food"`, `"Drink"`, `"What did you eat?"`, `"What did you drink?"`, `"Home made"`, `"Pre-made"`, `"Takeout"`, `"Dining out"`, `"Breakfast"`..`"Dinner"`, `"Eaten at"`, `"Drunk at"`, `"Time"`, `"Add location"`, `"Remove location"`, `"Take photo"`, `"Choose photo"`, `"Describe photo"`, `"Add item"`, `"Add another item"`, `"Item 2"`, `"Meal photo, plus N more"`.
- **Expected test considerations:**
  - Moving `Origin` and `Meal` chips from `FlowRow` to horizontal `LazyRow` keeps `Home made` and `Breakfast` immediately visible at index `0`; chips further right (`Dining out`, `Dinner`) may require `performScrollTo()` in horizontal list tests if off-screen on `320.dp` devices.
  - Planned card button copy (`Log` / `Photo` / `Skip`) should keep semantic accessibility labels (`Log Breakfast`, `Log with photo`, `Skip`) matching [`PlanMealScreenTest`](../app/src/androidTest/java/fyi/morsel/ui/plan/PlanMealScreenTest.kt) and `MealLoggingUiTest` (verify existing planned-card UI tests during implementation).

---

## 6. Phased Implementation Plan

### Phase 1 — Timeline Entry Cards ([`DayEntryCards.kt`](../app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt))

1. Remove the `primaryContainer`/`tertiaryContainer` `42%` full-card tint wash; render all logged entries on clean `surfaceContainerLow` (`20.dp` `shapes.large`, `16.dp` padding).
2. Implement the unified 3-zone anatomy (`EntryCardHeader`, `EntryItemBody` with `titleMedium` description, `28.dp`/`24.dp` tonal type badges, `72.dp`/`56.dp` **trailing** thumbnails with `tabularNumbers()` `+N` pill, `OriginTag` tonal pills, and combined `EntryCardFooter` for location + Today's `+ Add item`).
3. Modernize `PlannedDayEntryCard` with the unified header rail and single bottom action bar (`FlowRow` with `FilledTonalButton` Log, Photo, Skip).
4. Add `@PreviewLightDark` previews covering: photo-free one-off drink, photo-backed one-off meal (`+2`), multi-item Breakfast with location + `+ Add item`, and Today's planned meal.

### Phase 2 — Entry Editor Screen ([`EditorScreen.kt`](../app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt))

1. Upgrade TopAppBar `Save` to a filled/tonal pill button (`48.dp` min height).
2. Wrap each item in `MorselCard` (`surfaceContainerLow`, `20.dp`) with compact `Food | Drink` toggle, conditional photo-first `112.dp` carousel (hidden when empty), paper-filled `surfaceContainerLowest` description field, single-line `LazyRow` `Origin` strip, and quiet bottom photo actions when empty.
3. Combine `Meal` (single-line `LazyRow`), `Time` (tabular clickable list row), and `Location` (clickable list row with inline clear) into one grouped `MorselCard` with hairline dividers, plus quiet `tabularNumbers()` created/edited footer.
4. Add/refresh `@PreviewLightDark` previews for new single-item, photo-backed edit, and multi-item edit states.

### Phase 3 — Verification & Spec Sync

1. Run `spotlessCheck`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `lintDebug`, and `testDebugUnitTest`.
2. Run instrumented ATF suites on `ci36` (`320×640`): `MealLoggingUiTest`, `EditorScreenTest`, `FoodAutocompleteUiTest`, `PlanMealScreenTest`, and `UiStyleAccessibilityTest` (verifying Light & Dark at `100%` and `200%` font scale).
3. Update [`item-logging.md`](./item-logging.md) and [`home-calendar-view.md`](./home-calendar-view.md) entry-card bullet descriptions to match the finalized layout.
