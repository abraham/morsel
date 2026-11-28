# UI Style & Design System Specification

## 1. Purpose, Scope, and Aesthetic Identity

This specification defines the ideal **UI Style & Design System** for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink journaling application targeting `minSdk = 34` (Android 14+).

Morsel's visual identity is a **calm, warm, tactile notebook for everyday eating**—built natively on **Material 3 Expressive** (Jetpack Compose Material 3 `1.5+`). It draws warmth from natural culinary materials (sage herb, warm linen paper, stone, and slate) rather than clinical fitness trackers or neon diet apps.

This specification governs visual design, theming, typography, shape, spacing, motion, component standards, microcopy, and accessibility across every screen in Morsel, preserving all privacy and offline invariants in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`signals.md`](./signals.md), [`goals.md`](./goals.md), [`food-autocomplete.md`](./food-autocomplete.md), and [`on-device-ai.md`](./on-device-ai.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Calm & Editorial, Never Clinical:** A food journal should feel inviting at 7:00 AM and peaceful at 10:00 PM. Surfaces stay warm and quiet; chrome recedes so the user's own meal photos, words, and rhythms take center stage.
2. **Tactile Material 3 Expressive:** Embrace M3 Expressive's buoyant floating toolbars, connected toggle groups, pill/organic shapes, and spring-physics motion—applied with restraint so the app feels alive and crafted without visual noise.
3. **Zero Judgment, Zero Diet-App Visuals:** No red warning banners for eating habits, no streak flames, no guilt-inducing badges, no calorie rings, and no gamified confetti. Data visualizations and goal states use calm tonal color and neutral, factual phrasing.
4. **Content-First Hierarchy:** Every screen has **one** clear primary focal point (the calendar timeline on `LogScreen`, the checklist on `ShoppingListScreen`, the photo/description on `EditorScreen`) and minimal competing chrome.
5. **Accessible & Adaptive by Construction:** Every screen MUST feel effortless on a compact `320×640` handset, a large flagship phone, a foldable, or a tablet—at `100%` or `200%` font scale, in Light or Dark theme, with or without Dynamic Color, and under TalkBack.
6. **100% Offline Visual Assets:** Zero downloadable network fonts, zero remote illustrations, and zero third-party icon CDNs. All typography, vector drawables, and themes bundle inside the APK.

---

## 2. Color System & Tonal Surfaces

### 2.1 Dynamic Color & Warm Sage/Stone Fallback

- **Dynamic Color (default on Android 14+):** `MorselTheme` MUST default to `dynamicColor = true` (`dynamicLightColorScheme` / `dynamicDarkColorScheme`) so Morsel harmonizes seamlessly with the user's Android wallpaper.
- **Signature Fallback Palette ("Warm Sage & Stone"):** When Dynamic Color is disabled (e.g., user preference, previews, or deterministic tests), `MorselTheme` MUST provide a **complete** Material 3 tonal palette—including all five `surfaceContainer*` roles and `outlineVariant`—so warm stone/linen undertones carry through every card, sheet, and progress track instead of falling back to generic neutral grays:

| Token                     | Light Hex | Dark Hex  | Role                                                                |
| ------------------------- | --------- | --------- | ------------------------------------------------------------------- |
| `primary`                 | `#2E5E4E` | `#97D4BC` | Signature herb sage — primary actions, active emphasis, met goals   |
| `onPrimary`               | `#FFFFFF` | `#003829` | Text/icons on `primary`                                             |
| `primaryContainer`        | `#B3F0D8` | `#134B3B` | Soft sage wash — met goal pills, checked highlights, active accents |
| `onPrimaryContainer`      | `#002117` | `#B3F0D8` | Text/icons on `primaryContainer`                                    |
| `secondary`               | `#4C635A` | `#B3CCC0` | Muted eucalyptus — calm progress indicators, secondary controls     |
| `secondaryContainer`      | `#CEE9DC` | `#354B43` | Active floating-toolbar pill, selected filter chips, tonal buttons  |
| `onSecondaryContainer`    | `#092018` | `#CEE9DC` | Text/icons on `secondaryContainer`                                  |
| `tertiary`                | `#3E6374` | `#A6CCE0` | Calm mineral slate — drink accents, at-limit boundaries, plans      |
| `tertiaryContainer`       | `#C2E8FC` | `#254B5B` | Soft slate tint — drink chips, subtle boundary pills                |
| `onTertiaryContainer`     | `#001F2A` | `#C2E8FC` | Text/icons on `tertiaryContainer`                                   |
| `surface` / `background`  | `#FBF9F5` | `#121513` | Warm linen paper (light) / deep forest charcoal (dark)              |
| `onSurface`               | `#191C1A` | `#E1E3DF` | Primary readable ink                                                |
| `onSurfaceVariant`        | `#404945` | `#C0C9C3` | Secondary metadata, timestamps, captions, muted icons               |
| `surfaceContainerLowest`  | `#FFFFFF` | `#0D100E` | Recessed/inactive cards (paused goals, completed items)             |
| `surfaceContainerLow`     | `#F5F3EE` | `#1A1D1B` | Primary content cards (entries, Signals cards, active goals)        |
| `surfaceContainer`        | `#EFEDE8` | `#1E221F` | Grouped containers, planned meal cards                              |
| `surfaceContainerHigh`    | `#E9E7E2` | `#282C29` | Inline autocomplete panels, sheets, floating toolbar container      |
| `surfaceContainerHighest` | `#E3E1DC` | `#333734` | Determinate progress tracks, subtle divider pills                   |
| `outline`                 | `#707974` | `#8A938E` | Outlined input borders, focusable dividers                          |
| `outlineVariant`          | `#C0C9C3` | `#404945` | Hairline card separators, subtle list dividers, no-data dots        |
| `error`                   | `#BA1A1A` | `#FFB4AB` | Destructive actions, validation errors, factual over-limit bars     |
| `errorContainer`          | `#FFDAD6` | `#93000A` | Error banners, over-limit status pills                              |

### 2.2 Surface Layering Rules

- **Tonal separation over drop shadows:** Primary content cards MUST use tonal containers (`surfaceContainerLow` on `surface`) with `0.dp` shadow elevation. Drop shadows are reserved exclusively for floating chrome (`HorizontalFloatingToolbar`, `FloatingActionButtonMenu`, `Snackbar`, dialogs).
- **Hard-coded colors forbidden in UI screens:** Screens and components MUST consume `MaterialTheme.colorScheme.*` tokens—never raw `Color(0xFF...)` literals (the sole exception is pure black `#000000` for the full-screen photo lightbox backdrop and camera viewfinder).
- **Semantic restraint:** `error` / `errorContainer` MUST be used sparingly (delete buttons, failed saves, over-limit factual badges) and MUST NEVER rely on color alone without an explicit text label or distinct shape.

---

## 3. Typography

### 3.1 Type Scale & Editorial Hierarchy

Morsel uses clean, native **Android sans-serif / Roboto Flex** (zero network font fetching) configured through a complete `MorselTypography` scale in [`Type.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/theme/Type.kt) with clear contrast between display headings, body copy, and quiet metadata:

| Role             | Size / Line Height | Weight   | Tracking   | Primary Usage                                                            |
| ---------------- | ------------------ | -------- | ---------- | ------------------------------------------------------------------------ |
| `headlineMedium` | `28.sp / 34.sp`    | SemiBold | `-0.25.sp` | Prominent Signals KPI figures, focused empty-state headers               |
| `headlineSmall`  | `24.sp / 30.sp`    | SemiBold | `0.sp`     | Goals summary counts, stepper numbers, large day anchors                 |
| `titleLarge`     | `22.sp / 28.sp`    | Medium   | `0.sp`     | `TopAppBar` titles, empty-state headlines, sheet titles                  |
| `titleMedium`    | `16.sp / 24.sp`    | Medium   | `0.15.sp`  | Card titles (meal entries, goal titles, Signals card headers)            |
| `titleSmall`     | `14.sp / 20.sp`    | SemiBold | `0.1.sp`   | Section headers (`Active`, `Produce`, `Today`, editor SMART blocks)      |
| `bodyLarge`      | `16.sp / 24.sp`    | Normal   | `0.25.sp`  | Entry descriptions, text-field input, Settings titles                    |
| `bodyMedium`     | `14.sp / 20.sp`    | Normal   | `0.2.sp`   | Card supporting summaries, Signals explanations, Settings subtitles      |
| `bodySmall`      | `12.sp / 16.sp`    | Normal   | `0.3.sp`   | Timestamps, preparation hints, sample sizes (`n = 28`), motivation notes |
| `labelLarge`     | `14.sp / 20.sp`    | Medium   | `0.1.sp`   | Buttons, floating toolbar tabs, form sub-labels, chips                   |
| `labelMedium`    | `12.sp / 16.sp`    | Medium   | `0.4.sp`   | Status badges (`On track`, `At limit`), history captions, overlines      |
| `labelSmall`     | `11.sp / 14.sp`    | Medium   | `0.4.sp`   | Compact count badges (`×7`), cross-type pills (`Drink`)                  |

### 3.2 Typographic Rules

1. **Tabular numerals for data (`tnum`):** All numeric readouts—timestamps (`8:15 AM`), calendar day numbers, Signals percentages, goal ratios (`1/2`), stepper counts, and badges (`×7`)—SHOULD apply `fontFeatureSettings = "tnum"` so columns align cleanly and live updates never shift horizontally.
2. **Dynamic font scaling:** Every font size MUST be expressed in `sp` (never `dp`). Multi-line containers MUST allow wrapping (`maxLines = 2` or unbounded) rather than clipping text at `200%` system font scale.
3. **Sentence case everywhere:** All headings, buttons, chip labels, tabs, and menu items MUST use sentence case (`"Plan meal"`, `"Eat out at most twice per week"`, `"Built-in food suggestions"`), never ALL CAPS or Title Case.
4. **Proper punctuation:** User-facing strings in `strings.xml` MUST use typographic apostrophes (`’`), middle dots (`·`) as inline metadata separators, en-dashes (`–`) for date/time ranges, and single-character ellipses (`…`).

---

## 4. Shape Language (`MorselShapes`)

Morsel uses **soft, organic geometry**—avoiding sharp boxy rectangles while keeping controls structured and scannable:

| Token / Component                    | Shape                                    | Notes                                                        |
| ------------------------------------ | ---------------------------------------- | ------------------------------------------------------------ |
| `shapes.extraSmall`                  | `RoundedCornerShape(8.dp)`               | Small inline pills, cross-type badges, photo count chips     |
| `shapes.small`                       | `RoundedCornerShape(12.dp)`              | Photo thumbnails, inline autocomplete panels, status badges  |
| `shapes.medium`                      | `RoundedCornerShape(16.dp)`              | Outlined text fields, compact nested cards, banners          |
| `shapes.large`                       | `RoundedCornerShape(20.dp)`              | Primary content cards (entries, goals, Signals, empty cards) |
| `shapes.extraLarge`                  | `RoundedCornerShape(28.dp)`              | Modal bottom sheets (top corners), dialogs                   |
| Pills, toolbar, chips, toggle groups | `CircleShape` / M3 connected pill shapes | Floating toolbar, connected toggle buttons, segmented tabs   |

- **Shape morphing on interaction:** M3 Expressive connected `ToggleButton` groups (`All | Food | Drinks`, `At most | At least`, `Daily | Weekly`, `7d | 30d | 90d`) MUST use `ButtonGroupDefaults.connectedLeadingButtonShapes()` / `connectedMiddleButtonShapes()` / `connectedTrailingButtonShapes()` so selected segments subtly morph corners on toggle.
- **Visual distinction for planned vs. logged entries:** Planned meals retain a soft dashed border (`1.dp` `outlineVariant`) or distinct `surfaceContainer` fill so users immediately distinguish future plans from logged history without relying on color alone.

---

## 5. Layout, Spacing & Adaptive Grid

### 5.1 Spacing Scale (`4.dp` Base Grid)

All padding, margins, and gaps MUST adhere to the `4.dp` scale:

- `4.dp` — tight inline spacing (badge gap, compact label-to-control)
- `8.dp` — sibling chips, horizontal icon-to-label gap, compact vertical rhythm
- `12.dp` — vertical spacing between cards in a `LazyColumn`, internal spacing between distinct blocks in a card
- `16.dp` — standard screen horizontal margin and primary card internal padding
- `20.dp` — vertical spacing between major form sections (e.g., SMART sections in `GoalEditorScreen`)
- `24.dp` — empty-state horizontal padding and generous bottom scroll breathing room

### 5.2 Adaptive Width & Edge-to-Edge Geometry

- **Readable measure cap:** On screens wider than `600.dp` (tablets, foldables, landscape), primary lists, forms, and settings columns MUST center content within `MaxContentWidth = 600.dp` ([`Layout.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/common/Layout.kt)) while keeping the scrollable surface full-bleed so touch scrolling works across the entire viewport.
- **Full edge-to-edge:** Every screen MUST draw behind transparent status and navigation bars (`enableEdgeToEdge()`), applying `Scaffold` `innerPadding`, `navigationBarsPadding()`, and `imePadding()` so interactive controls are never obscured by system bars, display cutouts, or the soft keyboard.
- **Bottom chrome alignment invariant:**
  - `MorselFloatingToolbar` (`HorizontalFloatingToolbar`, `64.dp` height, `16.dp` bottom offset above `navigationBarsPadding()`) sits at `Alignment.BottomCenter` (or `BottomStart` paired with the FAB on `LogScreen`).
  - `FloatingActionButtonMenu` (`56.dp` `ToggleFloatingActionButton` with `16.dp` built-in bottom padding) MUST sit inside `Scaffold`'s content `Box` at `Alignment.BottomEnd` with `navigationBarsPadding().padding(bottom = 4.dp)` so its vertical center (`48.dp`) matches `MorselFloatingToolbar` (`16.dp + 32.dp = 48.dp`) to within `<= 2.dp`.
  - Scrollable lists above floating chrome MUST reserve `96.dp` bottom content padding, and `SnackbarHost` MUST sit above floating chrome (`padding(bottom = 84.dp)`).
- **Sticky header z-ordering:** Sticky/pinned strips above `LazyColumn` viewports (such as `ItemTypeFilterBar` and `PinnedGoalsStrip` on `LogScreen`) MUST set `Modifier.zIndex(1f)` so scrolled-off list items never overlap their touch targets or accessibility bounds.

---

## 6. Motion & Haptic Language

### 6.1 M3 Expressive Physics (`MotionScheme.expressive()`)

- `MorselTheme` SHOULD wrap content in **`MaterialExpressiveTheme`** with `motionScheme = MotionScheme.expressive()` so standard Material 3 components (connected button groups, floating toolbar, FAB menu, switches, bottom sheets) inherit unified spring physics automatically.
- **Spatial motion (layout, zoom, expand/collapse):** Use bouncy/gentle spatial springs (`MaterialTheme.motionScheme.defaultSpatialSpec()` or `fastSpatialSpec()`) for:
  - Calendar zoom transitions (Day ↔ Week ↔ Month)
  - `FloatingActionButtonMenu` open/close and `MorselFloatingToolbar` hide/show
  - Collapsible sections (`Checked (N)` on `ShoppingListScreen`, `Paused & completed (N)` on `GoalsScreen`)
  - Meal item check-off movement and autocomplete panel entrance/exit
- **Effects motion (color, alpha, progress):** Use critically damped effects springs (`MaterialTheme.motionScheme.fastEffectsSpec()`) for color fills, status badge updates, and `LinearProgressIndicator` progress changes—no overshoot on opacity or color.
- **Zero ambient distractions:** Never run infinite idle animations, pulsing dots, or looping shimmer/bounce loops on static content. Progress spinners appear only during active async operations (on-device Gemma inference, model downloads, photo import).

### 6.2 Reduced Motion & Haptics

- **Respect system animator scale:** Animations MUST degrade gracefully when Android's `ANIMATOR_DURATION_SCALE` is `0` (reduced motion preference and CI test environments).
- **Subtle tactile confirmation:** High-signal physical actions MAY emit light platform haptics (`LocalHapticFeedback`): calendar zoom snap, checking off a shopping item, pinning a goal, and swipe-to-delete threshold. Never vibrate on routine typing or scrolling.

---

## 7. Component Standards

### 7.1 Top App Bars

- Use clean `TopAppBar` with concise single-line `titleLarge` titles (`maxLines = 1`, `TextOverflow.Ellipsis`).
- Limit visible trailing actions to **`<= 3`** icons (moving secondary actions like `"Clear checked"` / `"Clear list"` into an overflow menu `⋮`) so titles remain legible on `320.dp`-wide handsets.
- Primary create/edit screens (`EditorScreen`, `PlanMealScreen`, `GoalEditorScreen`) place a single high-clarity **`Save`** `TextButton` (`48.dp` min height) in the top-right action slot, disabled cleanly until `canSave` is `true`.

### 7.2 Cards, Photography & Metadata

- **Standard card recipe:** `Card` with `shape = MaterialTheme.shapes.large` (`20.dp`), `containerColor = MaterialTheme.colorScheme.surfaceContainerLow`, `16.dp` padding, `10.dp`–`12.dp` internal vertical gap.
- **Photography-first meal cards:**
  - Meal photos render in Material 3 carousels (`HorizontalMultiBrowseCarousel` in log cards and the item editor, and `HorizontalUncontainedCarousel` in camera capture) with `maskClip` organic corners (`shapes.large` / `shapes.medium` / `shapes.small`) and `ContentScale.Crop`.
  - Full-screen inspection uses pure black backdrop + [`DarkSystemBarsEffect`](../apps/android/app/src/main/java/fyi/morsel/ui/common/SystemBars.kt) and a translucent circular close button (`48.dp × 48.dp`).
- **Inline metadata line:** Pair secondary details with middle dots in `bodySmall` `onSurfaceVariant` (e.g., `8:15 AM · Breakfast · Home made · Tartine`), wrapping cleanly rather than truncating essential context.

### 7.3 Inputs, Autocomplete & Sheets

- **Privacy-preserving text inputs:** Every free-text `OutlinedTextField` MUST be wrapped in [`IncognitoTextInput`](../apps/android/app/src/main/java/fyi/morsel/ui/common/IncognitoTextInput.kt) (`IME_FLAG_NO_PERSONALIZED_LEARNING` + autofill disabled) and use `shape = MaterialTheme.shapes.medium` (`16.dp`).
- **Inline autocomplete:** Uses [`FoodAutocompletePanel`](../apps/android/app/src/main/java/fyi/morsel/ui/common/FoodAutocompletePanel.kt) or `FoodAutocompleteChipStrip` without stealing focus, with `rememberSyncedTextFieldValue` keeping the caret at the end on selection.
- **Modal bottom sheets:** Always use M3 `1.5+` `rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))` (never deprecated `rememberModalBottomSheetState`) with drag handle, `extraLarge` top corners, and generous bottom `navigationBarsPadding()`.

### 7.4 Empty States, Loading & Feedback

- **Empty states:** Centered within `MaxContentWidth`, `24.dp` horizontal padding:
  1. `48.dp` tinted vector icon (`primary` or `onSurfaceVariant`)
  2. `titleLarge` centered headline
  3. Concise `bodyMedium` (`onSurfaceVariant`) 1–2 sentence explanation
  4. At most **1** primary `FilledTonalButton` (`heightIn(min = 48.dp)`) + optional `FlowRow` of starter chips (`GoalsScreen`)
- **Undo over confirmation dialogs:** Deleting a meal entry, planned meal, shopping item, or goal SHOULD act immediately with an Undo `Snackbar` rather than interrupting with a modal dialog. Reserve `AlertDialog` for high-impact or irreversible flows (`Reset Morsel`, clearing unchecked shopping items, discarding unsaved edits).
- **Inline error surfaces:** Recoverable form/action errors render inside a tonal `errorContainer` rounded `Surface` (`12.dp` padding, `bodyMedium` `onErrorContainer`)—never raw exception strings or toast popups.

---

## 8. Voice, Tone & Microcopy

- **Calm & matter-of-fact:** Prefer `"3/2 (max) · This week"` and `"Over limit"` over `"You failed your goal!"`.
- **Direct verbs on actions:** `"Log food"`, `"Plan meal"`, `"Create goal"`, `"Update"`, `"Clear list"`, `"Parse with Gemma"`.
- **Honest privacy clarity:** When a feature is local or optional (e.g., Signals action tracking, On-device AI download, Built-in food suggestions), explain clearly in 1 concise sentence what stays on-device and how to turn it off.
- **Locale-aware formatting:** Always format dates, weekday starts, and 12h/24h times via [`DateTimeFormatting`](../apps/android/app/src/main/java/fyi/morsel/ui/common/DateTimeFormatting.kt) and `LocalLocale.current.platformLocale`; always use Android `<plurals>` for countable nouns (`PluralsCandidate` clean).

---

## 9. Accessibility & Quality Gates

Every screen and shared component MUST satisfy these non-negotiable standards:

1. **Touch targets:** Every clickable element (buttons, chips, switches, icon buttons, autocomplete rows, calendar cells, collapsible section headers) MUST be at least **`48.dp × 48.dp`**.
2. **Contrast:** Text MUST meet WCAG AA (`>= 4.5:1` for normal text, `>= 3.0:1` for large text `>= 18.sp` bold / `24.sp` regular and non-text graphical indicators) in **Light and Dark** themes, both Dynamic Color and Warm Sage fallback.
3. **Never color-alone:** Every status indicator (`On track`, `At limit`, `Over limit`, `Goal met`, checked shopping items, history dots `● / ✓ / — / ·`) MUST pair color with text, iconography, strikethrough, or distinct stroke/fill geometry.
4. **Complete TalkBack semantics:**
   - Merge logical rows/cards (`semantics(mergeDescendants = true)`) when tapping acts on the whole item.
   - Mark section headings with `semantics { heading() }`.
   - Use `LiveRegionMode.Polite` for dynamic banners, zoom-level changes, AI status, and autocomplete availability.
   - Provide explicit `CustomAccessibilityAction` alternatives for every swipe gesture (`SwipeToDismissBox`).
   - Hide background layers with `clearAndSetSemantics {}` when an overlay (`FloatingActionButtonMenu`) covers them.
5. **Automated enforcement:**
   - Every screen-level Compose UI test MUST enable `composeRule.enableAccessibilityChecks()` (Google Accessibility Test Framework) and pass on compact `320×640` (`ci36`).
   - All public screen composables SHOULD include `@PreviewLightDark` previews with `MorselTheme(dynamicColor = false)` to visually inspect the Warm Sage & Stone fallback in both themes.

---

## 10. Phased Adoption Plan (Current Codebase Alignment)

Morsel already implements edge-to-edge insets, `MaxContentWidth`, `MorselFloatingToolbar`, `IncognitoTextInput`, connected M3 Expressive toggle groups, and ATF-checked UI tests. Closing the remaining gap to this ideal design system breaks cleanly into 4 phases:

1. **Phase 1 — Theme & Token Foundation (`ui/theme/`):**
   - Complete the Warm Sage & Stone `surfaceContainerLowest..Highest` and `outlineVariant` tokens in [`Color.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/theme/Color.kt) and [`Theme.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/theme/Theme.kt).
   - Upgrade `MorselTheme` to `MaterialExpressiveTheme` with `MotionScheme.expressive()`, explicit `MorselShapes`, and the full `MorselTypography` scale (including tabular numeral helper `tnum` style).
2. **Phase 2 — Shared Design Primitives (`ui/common/`):**
   - Extract reusable `MorselSpacing` constants, `MorselCard`, `MorselSectionHeader` (with `heading()` semantics), `MorselEmptyState`, and `MorselErrorBanner` so every screen shares identical radii, padding, and hierarchy.
3. **Phase 3 — Screen-by-Screen Alignment:**
   - Apply shared tokens/primitives consistently across `LogScreen` (day/week/month cards), `EditorScreen`, `PlanMealScreen`, `ShoppingListScreen`, `SignalsScreen`, `GoalsScreen`, `GoalEditorScreen`, and `SettingsScreen`, adding subtle haptics and tabular numerals to numeric readouts.
4. **Phase 4 — Visual & Accessibility Verification:**
   - Ensure `@PreviewLightDark` previews exist across all screens, verify Light/Dark + `200%` font scale + compact `ci36` + tablet layouts, and confirm zero ATF, Lint, Detekt, or Spotless issues.
