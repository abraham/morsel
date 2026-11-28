# First-Time Onboarding Flow Specification

## 1. Purpose, Scope, and Principles

This specification defines the **First-Time Onboarding Flow** for **Morsel** (`fyi.morsel`), an offline-first, hardware-encrypted Material 3 Android food-and-drink journaling application targeting `minSdk = 34` (Android 14+).

First-time onboarding introduces Morsel's privacy model, shows how inline **Healthy Eating Plate** meal-balance highlights work before the user logs their first meal, offers strictly opt-in meal reminders without surprise permission dialogs, and gives the user a calm, fast bridge into their first log or meal plan.

This specification aligns with and preserves every encryption, privacy, UI, navigation, notification, meal-balance, planning, AI, and device-support invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`ui-style.md`](./ui-style.md), [`routing.md`](./routing.md), [`meal-balance.md`](./meal-balance.md), [`meal-notifications.md`](./meal-notifications.md), [`item-logging.md`](./item-logging.md), [`meal-planning.md`](./meal-planning.md), [`on-device-ai.md`](./on-device-ai.md), and [`device-support.md`](./device-support.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Calm, Fast & Respectfully Skippable:** The entire onboarding flow MUST take under 30 seconds to complete (4 focused steps), with a clear **Skip** action available on every step and full **Back** navigation. Skipping immediately lands on `LogRoute` with safe privacy-first defaults.
2. **Zero Account, Zero Cloud, Zero Diet-App Friction:** Morsel MUST NOT ask for an account, email, name, weight, height, age, gender, calorie target, or dietary restriction during onboarding. Copy stays warm, factual, and judgment-free per [`ui-style.md`](./ui-style.md).
3. **Upgrade-Safe (Never Interrupt Existing Users):** Users upgrading from an earlier version of Morsel who already have any logged entry, planned entry, goal, or enabled reminder MUST automatically bypass onboarding without ever seeing it.
4. **Show, Don't Just Tell:** Rather than generic marketing slides, onboarding uses Morsel's real, live Compose components (e.g., an interactive sample meal rendered with [`HighlightedFoodText`](../apps/android/app/src/main/java/fyi/morsel/ui/balance/MealBalanceComponents.kt) and [`MiniPlateIndicator`](../apps/android/app/src/main/java/fyi/morsel/ui/balance/MealBalanceComponents.kt)) so the user immediately understands the app's visual language.
5. **Strictly Contextual Permissions — Zero Cold Prompts:** Onboarding MUST NOT trigger `CAMERA`, `ACCESS_COARSE_LOCATION`, `POST_NOTIFICATIONS`, or `SCHEDULE_EXACT_ALARM` permission dialogs automatically on launch. `POST_NOTIFICATIONS` is requested ONLY if the user actively toggles a meal reminder on during Step 3. On-device AI model downloads (`~2.6 GB`) MUST NEVER start during onboarding.
6. **Zero Flicker & Fail-Closed Storage Gate:** Onboarding sits strictly behind `StorageStatus.Ready` in [`MainActivity`](../apps/android/app/src/main/java/fyi/morsel/MainActivity.kt). Onboarding completion state MUST resolve off the main thread before `NavHost` chooses its initial destination so `LogScreen` never flashes behind onboarding on a fresh install.
7. **Zero Plaintext Leakage & Revisit Anytime:** Onboarding stores ONLY non-sensitive completion metadata (schema version + timestamp) in `SharedPreferences`, cleared cleanly on `EncryptedStorage.reset()`. Users MAY revisit the guide anytime from [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt).

---

## 2. Eligibility, Lifecycle & Navigation Topology

### 2.1 First-Run Detection & Upgrade Safety

Onboarding MUST be shown automatically ONLY when **all** of the following hold:

1. `StorageStatus` is `StorageStatus.Ready` (encrypted SQLCipher database and Tink photo keyset are open and healthy).
2. `OnboardingPreferences.completedVersion < CURRENT_ONBOARDING_VERSION` (`1`).
3. **Existing-user guard:** On the first check where `completedVersion == 0`, Morsel inspects the already-open encrypted database and reminder store off the main thread (`Dispatchers.IO`). If **any** of the following is true, Morsel silently persists `completedVersion = CURRENT_ONBOARDING_VERSION` and opens `LogRoute` directly:
   - `entryRepository.hasAnyEntries()` is `true`
   - `plannedEntryRepository.hasAnyPlannedEntries()` is `true`
   - `goalRepository.hasAnyGoals()` is `true`
   - `mealReminderStore.getSchedule().enabledCount > 0`
4. No explicit reminder deep-link launch (`logFoodTrigger > 0`) is pending. (If a deep link somehow arrives before onboarding is marked complete, onboarding is marked skipped/complete so the deep link is never blocked.)

### 2.2 Storage Reset Behavior

When the user resets encrypted storage via [`StorageRecoveryScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageRecoveryScreen.kt) (`EncryptedStorage.reset()`), `AppContainer`'s `wipe` block MUST call `onboardingPreferencesStore.clear()`. After the fresh encrypted database initializes, the user naturally sees the first-time onboarding flow again.

### 2.3 Route Definition & Back-Stack Semantics

Add one type-safe route to [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt):

```kotlin
@Serializable
data class OnboardingRoute(val isReplay: Boolean = false)
```

- **First-run entry (`isReplay = false`):**
  - `MorselApp` selects `startDestination = if (shouldShowOnboarding) OnboardingRoute(isReplay = false) else LogRoute`.
  - Before `shouldShowOnboarding` resolves (takes `< 5 ms` off the main thread while `StorageLoadingScreen` is already showing or during a brief blank frame), `MorselApp` MUST NOT mount `LogRoute` first—eliminating any first-frame flicker.
  - Completing or skipping onboarding calls `onboardingPreferencesStore.markCompleted(CURRENT_ONBOARDING_VERSION)` and navigates to the chosen destination with `popUpTo<OnboardingRoute> { inclusive = true }` so pressing Android **Back** from `LogRoute` exits the app rather than returning to onboarding:
    - **Explore log / Skip:** `LogRoute` (`popUpTo<OnboardingRoute> { inclusive = true }`).
    - **Log first meal:** Navigate to `LogRoute` (`popUpTo<OnboardingRoute> { inclusive = true }`), then push `CaptureRoute(itemType = ItemType.FOOD, maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM, returnToEditor = false)` (or `EditorRoute(entryId = null, initialItemType = ItemType.FOOD)` on devices without a camera or photo store), so pressing Back from the editor lands cleanly on `LogRoute`.
    - **Plan meals for the week:** Navigate to `LogRoute` (`popUpTo<OnboardingRoute> { inclusive = true }`), then push `PlanMealRoute()`, so pressing Back lands cleanly on `LogRoute`.
- **Replay from Settings (`isReplay = true`):**
  - Accessible from [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) via a **Welcome guide** row (`"Review how Morsel works"`).
  - Opens `OnboardingRoute(isReplay = true)` on top of `SettingsRoute`.
  - Displays a top-bar **Close** (`×`) / **Done** button instead of Skip, preserves all current user settings (never resets reminders or balance toggles), and exits cleanly via `navController.popBackStack()` back to `SettingsRoute`.

```mermaid
flowchart TD
    Launch(["App Launch"]) --> StorageGate{"StorageStatus"}
    StorageGate -- "Checking / Migrating / Locked" --> Loading["StorageLoadingScreen"]
    StorageGate -- "Failed" --> Recovery["StorageRecoveryScreen"]
    StorageGate -- "Ready" --> CheckOnboarding{"OnboardingGate\n(off main thread)"}

    CheckOnboarding -- "completedVersion >= 1\nOR existing user data found" --> Log["LogRoute"]
    CheckOnboarding -- "Fresh install\n(completedVersion == 0)" --> Onboard["OnboardingRoute\n(isReplay = false)"]

    Onboard -- "Skip / Explore log\n(popUpTo Onboarding inclusive)" --> Log
    Onboard -- "Log first meal\n(Log -> Capture or Editor)" --> FirstLog["LogRoute -> CaptureRoute / EditorRoute"]
    Onboard -- "Plan meals\n(Log -> PlanMealRoute)" --> FirstPlan["LogRoute -> PlanMealRoute"]

    Settings["SettingsRoute"] -- "Welcome guide" --> Replay["OnboardingRoute\n(isReplay = true)"]
    Replay -- "Done / Close / Back" --> Settings
```

---

## 3. Step-by-Step User Experience

Onboarding consists of **4 focused, swipeable steps** rendered inside a full-screen Material 3 `Scaffold` with:

- **Top bar:**
  - Step progress indicator (`Step X of 4` semantic label + calm pill dot/segment indicator using `primary` / `surfaceContainerHighest`).
  - Trailing **Skip** `TextButton` (on Steps 1–3 when `!isReplay`; **Close** icon button when `isReplay`).
- **Content area:** Horizontally swipeable `HorizontalPager` (with reduced-motion fade transition fallback when system animations are disabled). Each page wraps its content in a `verticalScroll(rememberScrollState())` inside a `widthIn(max = MaxContentWidth)` centered column so `320×640` screens and `200%` font scales never clip content.
- **Bottom navigation bar (`navigationBarsPadding()`):**
  - Leading **Back** `TextButton` (hidden on Step 1, visible on Steps 2–4; system Back button also steps backward on Steps 2–4 and exits only on Step 1).
  - Trailing primary `FilledTonalButton` or `Button`: **Next** on Steps 1–3, **Start logging** (or **Done** in replay mode) on Step 4.

### Step 1 — Welcome & Private by Design

**Goal:** Establish Morsel's calm notebook identity and immediately communicate its offline, encrypted privacy guarantee.

```text
+--------------------------------------------------+
|  ● ○ ○ ○                                   Skip  |
|--------------------------------------------------|
|                                                  |
|                 (  Morsel mark  )                |
|                                                  |
|           A calm, private food journal           |
|                                                  |
|   Log what you eat and drink with photos or a    |
|   quick note — no calorie counting, no guilt.    |
|                                                  |
|  +--------------------------------------------+  |
|  | [lock]  Encrypted on this device           |  |
|  |         Your meals and photos are stored   |  |
|  |         in an encrypted local database.    |  |
|  | ────────────────────────────────────────── |  |
|  | [cloud_off]  Offline by default            |  |
|  |         No account, no cloud sync, and no  |  |
|  |         tracking.                          |  |
|  +--------------------------------------------+  |
|                                                  |
|                                         [ Next ] |
+--------------------------------------------------+
```

- **Key details:**
  - Uses Morsel's bundled monochrome launcher mark (`ic_launcher_monochrome`) inside a warm `primaryContainer` circular emblem — 100% offline vector drawable.
  - Two concise factual privacy commitments (Hardware-backed local encryption + No account/cloud/tracking).
  - Note: Does not claim zero network permissions in absolute terms if the user later opts into OpenStreetMap location search or optional Gemma downloads; phrasing `"Offline by default · Optional features like place search or on-device AI download only when you ask"` keeps transparency 100% accurate.

### Step 2 — See Meal Balance at a Glance

**Goal:** Visually explain Morsel's **Healthy Eating Plate** inline highlighting (`specs/meal-balance.md`) so colored food spans on the Log screen feel immediately intuitive rather than mysterious, while letting users opt out if they prefer a plain-text journal.

```text
+--------------------------------------------------+
|  ● ● ○ ○                                   Skip  |
|--------------------------------------------------|
|                                                  |
|         Balance your plate, gently               |
|                                                  |
|   As you type, Morsel recognizes foods locally   |
|   and highlights how they fit Harvard’s          |
|   Healthy Eating Plate.                          |
|                                                  |
|  +--------------------------------------------+  |
|  | Lunch                       (●) 12:30 PM   |  |
|  |                                            |  |
|  | [Grilled salmon], [brown rice], and        |  |
|  | [steamed broccoli]                         |  |
|  |                                            |  |
|  | ● Protein · ● Whole grains · ● Vegetables  |  |
|  +--------------------------------------------+  |
|   (Sample highlights fade on/off live with       |
|    the toggle below!)                            |
|                                                  |
|  +--------------------------------------------+  |
|  | Show meal balance highlights        [ ON ] |  |
|  | Highlight recognized foods and daily plate |  |
|  | balance. Change anytime in Settings.       |  |
|  +--------------------------------------------+  |
|                                                  |
|  [ About the Healthy Eating Plate ]              |
|                                                  |
|  Back                                   [ Next ] |
+--------------------------------------------------+
```

- **Interactive preview behavior:**
  - The sample meal card (`"Grilled salmon, brown rice, and steamed broccoli"` parsed live or pre-parsed via `ItemTextPipeline` / `MealBalanceParser`) renders using the real [`HighlightedFoodText`](../apps/android/app/src/main/java/fyi/morsel/ui/balance/MealBalanceComponents.kt) and [`MiniPlateIndicator`](../apps/android/app/src/main/java/fyi/morsel/ui/balance/MealBalanceComponents.kt) components.
  - Toggling **Show meal balance highlights** immediately updates `MealBalancePreferencesStore.setHighlightsEnabled(enabled)` AND toggles the sample card between highlighted and plain-text states so the user sees the exact effect instantaneously!
  - Tapping **About the Healthy Eating Plate** opens the existing [`HealthyEatingPlateAboutSheet`](../apps/android/app/src/main/java/fyi/morsel/ui/balance/MealBalanceSheets.kt) with full Harvard T.H. Chan School of Public Health attribution.
  - Default state on fresh install: `highlightsEnabled = true` (matching `MealBalancePreferences`). In replay mode (`isReplay = true`), reflects the user's current persisted preference.

### Step 3 — Gentle Meal Reminders (Optional)

**Goal:** Let interested users set up low-friction daily reminders in one tap without ever forcing notification permissions on users who don't want them.

```text
+--------------------------------------------------+
|  ● ● ● ○                                   Skip  |
|--------------------------------------------------|
|                                                  |
|         Gentle meal reminders                    |
|                                                  |
|   Optional nudges at mealtimes. Morsel skips a   |
|   reminder automatically if you already logged   |
|   food recently.                                 |
|                                                  |
|  +--------------------------------------------+  |
|  | Breakfast · 8:00 AM                [ OFF ] |  |
|  | ────────────────────────────────────────── |  |
|  | Lunch · 12:00 PM                   [ OFF ] |  |
|  | ────────────────────────────────────────── |  |
|  | Dinner · 6:00 PM                   [ OFF ] |  |
|  +--------------------------------------------+  |
|                                                  |
|   [ Customize times & snacks ]  (optional link   |
|    or inline time-picker tap on each row)        |
|                                                  |
|   Notifications never include meal details on    |
|   your lock screen.                              |
|                                                  |
|  Back                                   [ Next ] |
+--------------------------------------------------+
```

- **Strictly opt-in & contextual permission flow:**
  - All slots start **OFF** by default (preserving [`meal-notifications.md`](./meal-notifications.md) §1 Principle 1).
  - Tapping a slot's `Switch` from `OFF` → `ON`:
    - If `POST_NOTIFICATIONS` is not yet granted, launches Android's runtime permission request **at that exact moment** and remembers the pending slot toggle.
    - If granted, persists the enabled slot via `MealReminderStore.setSlotEnabled(slot, true)` and schedules alarms via `MealReminderScheduler.rescheduleAll()`.
    - If denied, keeps the switch `OFF` and displays a calm inline note (`"Notification permission is off — you can turn it on anytime in Settings"`) without blocking **Next**.
  - Tapping a slot's time (e.g., `8:00 AM`) opens a Material 3 `TimePicker` dialog to customize that slot's time directly (persisting via `MealReminderStore.setSlotTime(slot, time)`).
  - Snack slots (`Morning snack`, `Afternoon snack`) and Exact Alarm preferences remain cleanly tucked in **Settings → Meal notifications** so Step 3 stays uncluttered, with an optional **More reminder options** disclosure or note (`"Add snacks or adjust anytime in Settings → Meal notifications"`).

### Step 4 — Ready to Begin

**Goal:** Offer a clear, low-pressure launchpad into Morsel's core workflows without overwhelming new users with secondary tools (Signals, Goals, Shopping List all unlock organically once meals/plans exist).

```text
+--------------------------------------------------+
|  ● ● ● ●                                         |
|--------------------------------------------------|
|                                                  |
|              You’re ready to begin               |
|                                                  |
|   Start with your next meal, sketch out the      |
|   week, or jump straight into your log.          |
|                                                  |
|  +--------------------------------------------+  |
|  | [camera/food]  Log your first meal      >  |  |
|  |                Snap a photo or type a note |  |
|  +--------------------------------------------+  |
|                                                  |
|  +--------------------------------------------+  |
|  | [calendar]     Plan meals ahead         >  |  |
|  |                Build a plan & shopping list|  |
|  +--------------------------------------------+  |
|                                                  |
|  (Only if NpuCapability.Supported:)              |
|  [sparkle] Private on-device AI is available     |
|  for photo descriptions in Settings -> AI.       |
|                                                  |
|  Back                         [ Go to my log ]   |
+--------------------------------------------------+
```

- **Actions on Step 4 (`!isReplay`):**
  - Tapping **Log your first meal**: marks onboarding complete and routes `LogRoute` → `CaptureRoute` (or `EditorRoute` when `!hasCamera || photoStore == null`).
  - Tapping **Plan meals ahead**: marks onboarding complete and routes `LogRoute` → `PlanMealRoute`.
  - Tapping primary CTA **Go to my log**: marks onboarding complete and routes directly to `LogRoute`.
- **Actions on Step 4 (`isReplay = true`):**
  - Primary CTA reads **Done** and pops back to `SettingsRoute`. The quick-start action cards (`Log your first meal` / `Plan meals ahead`) are hidden in replay mode to avoid unexpected back-stack resets from Settings.
- **Conditional On-Device AI note:**
  - Calls `npuCapabilityDetector.detect()` off the main thread (`Dispatchers.Default`).
  - Only when `NpuCapability.Supported` is detected does Step 4 display a subtle, non-blocking info note mentioning that private on-device AI is supported on this device and can be enabled later in **Settings → On-device AI**.
  - On unsupported devices, this note is completely omitted. No model download UI or prompt appears during onboarding.

---

## 4. Data & Persistence Architecture

### 4.1 `OnboardingPreferences` & `OnboardingPreferencesStore`

Create `app/src/main/java/fyi/morsel/data/onboarding/OnboardingPreferencesStore.kt`, mirroring [`MealBalancePreferencesStore.kt`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalancePreferencesStore.kt):

```kotlin
data class OnboardingPreferences(
    val completedVersion: Int = 0,
    val completedAtEpochMillis: Long? = null
) {
    val isCompleted: Boolean
        get() = completedVersion >= CURRENT_ONBOARDING_VERSION

    companion object {
        const val CURRENT_ONBOARDING_VERSION = 1
    }
}

interface OnboardingPreferencesStore {
    val preferences: StateFlow<OnboardingPreferences>

    suspend fun getPreferences(): OnboardingPreferences
    suspend fun markCompleted(
        version: Int = OnboardingPreferences.CURRENT_ONBOARDING_VERSION,
        completedAtEpochMillis: Long
    ): OnboardingPreferences
    suspend fun clear(): OnboardingPreferences
}
```

- **Storage file:** `SharedPreferences` file `"morsel_onboarding_prefs"` (`Context.MODE_PRIVATE`).
- **Keys:**
  - `completed_version` (`Int`, default `0`)
  - `completed_at_epoch_millis` (`Long`, optional — stored only when positive)
- **Strict privacy invariant:** Contains ZERO user text, food descriptions, goals, or PII.
- **Threading invariant:** All disk reads/writes execute on `Dispatchers.IO` guarded by a `Mutex` with in-memory caching so repeated calls never block the main thread (`StrictMode` clean).
- **Test fake:** Provide `InMemoryOnboardingPreferencesStore` in the same file for pure-JVM ViewModel and UI tests.

### 4.2 Startup Resolution (`OnboardingGateResolver`)

To eliminate any `LogScreen` flash on fresh installs and handle existing-user upgrade detection cleanly:

```kotlin
enum class OnboardingGateState {
    CHECKING,
    SHOW_ONBOARDING,
    COMPLETED
}
```

- Exposed via `AppContainer` / `OnboardingCoordinator` (or resolved inside `AppStartupCoordinator` right after `StorageStatus.Ready` becomes active, before rendering `NavHost` in `MainActivity` / `MorselApp`):
  1. Load `onboardingPreferencesStore.getPreferences()` on `Dispatchers.IO`.
  2. If `prefs.isCompleted` → emit `OnboardingGateState.COMPLETED` immediately (zero database queries needed on subsequent launches!).
  3. Otherwise (`completedVersion == 0`), run the existing-user check on `Dispatchers.IO`:
     - Query lightweight `EXISTS(SELECT 1 FROM ...)` / `count > 0` checks across `entries`, `planned_entries`, `goals`, and `mealReminderStore.getSchedule().enabledCount > 0`.
     - If any existing user data is present → call `onboardingPreferencesStore.markCompleted(...)` and emit `OnboardingGateState.COMPLETED`.
     - Otherwise → emit `OnboardingGateState.SHOW_ONBOARDING`.
- While `OnboardingGateState.CHECKING`, `MainActivity` continues rendering `StorageLoadingScreen(migrating = false)` so the transition from app launch → `OnboardingRoute` (fresh install) or `LogRoute` (returning user) is a single seamless cut with zero intermediate screen flash!
- **Performance budget:** Returning-user path (step 2 hit) MUST add `< 2 ms` off-main-thread latency. Fresh-install/upgrade-check path (step 3) MUST complete in `< 10 ms`.

### 4.3 `OnboardingViewModel` & `OnboardingUiState`

Create `app/src/main/java/fyi/morsel/ui/onboarding/`:

- `OnboardingUiState` (immutable, registered in [`compose-stability.conf`](../apps/android/app/compose-stability.conf)):
  ```kotlin
  data class OnboardingUiState(
      val isReplay: Boolean = false,
      val currentStep: Int = 0,
      val mealBalanceHighlightsEnabled: Boolean = true,
      val sampleSlotSummary: SlotBalanceSummary? = null,
      val reminderSchedule: MealReminderSchedule = MealReminderSchedule.default(),
      val notificationPermissionDenied: Boolean = false,
      val supportsOnDeviceAi: Boolean = false,
      val canCapturePhotos: Boolean = false
  )
  ```
- `OnboardingViewModel`:
  - Initializes `sampleSlotSummary` on `Dispatchers.Default` using the shared [`MealBalanceParser`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceParser.kt) / [`MealBalanceCalculator`](../apps/android/app/src/main/java/fyi/morsel/data/balance/MealBalanceCalculator.kt) on the localized sample meal (`"Grilled salmon, brown rice, and steamed broccoli"`).
  - Observes `mealBalancePreferencesStore.preferences` and `mealReminderStore.schedule`.
  - Runs `npuCapabilityDetector?.detect()` once on `Dispatchers.Default` to set `supportsOnDeviceAi`.
  - Exposes actions:
    - `onToggleMealBalanceHighlights(enabled: Boolean)`
    - `onSetReminderEnabled(slot: MealReminderSlot, enabled: Boolean)` (persists + calls `mealReminderScheduler.rescheduleAll()`)
    - `onSetReminderTime(slot: MealReminderSlot, time: LocalTime)` (persists + calls `mealReminderScheduler.rescheduleAll()`)
    - `onNotificationPermissionResult(slot: MealReminderSlot, granted: Boolean)`
    - `completeOnboarding(onCompleted: () -> Unit)` (when `!isReplay`, calls `onboardingPreferencesStore.markCompleted(...)` before invoking `onCompleted`; when `isReplay`, invokes `onCompleted` directly).

---

## 5. Adaptive Design, Motion & Accessibility

### 5.1 Responsive Layouts (`ui-style.md` & `device-support.md`)

- **Compact phones (`< 600.dp` width, down to `320×640`):** Single centered column (`padding(horizontal = 24.dp)`), vertically scrollable per page so `200%` font scale never clips buttons or text. Bottom bar stays pinned above `navigationBarsPadding()`.
- **Expanded widths (`>= 600.dp` — tablets, foldables, landscape):**
  - Content constrains to `widthIn(max = MaxContentWidth)` (`600.dp`) centered horizontally (or two-column hero + controls layout on wide landscape screens).
  - Pager step index uses `rememberSaveable` / `rememberPagerState` so rotation, foldable hinge changes, and theme toggles preserve the exact active step and any open time-picker dialog.

### 5.2 Motion & Reduced Motion

- Step indicator dots smoothly animate width/color via `animateDpAsState` / `animateColorAsState` using Material 3 expressive springs.
- When `context.isReducedMotionEnabled()` is `true` (animator duration scale `== 0f`), step navigation snaps directly (`pagerState.scrollToPage(...)`) instead of animating.

### 5.3 Accessibility & TalkBack

- **Touch targets:** Every interactive control (Skip, Back, Next/Start logging, switches, slot time buttons, quick-start cards, Healthy Eating Plate info link) MUST enforce `>= 48.dp × 48.dp`.
- **Progress semantics:** Step indicator exposes merged semantics `"Step %1$d of %2$d"` (`contentDescription`) without cluttering TalkBack with 4 separate unlabelled dot nodes.
- **Heading hierarchy:** Each step's headline carries `Modifier.semantics { heading() }`.
- **Live feedback:** Toggling **Show meal balance highlights** updates the sample card's semantic description cleanly; permission-denied notes declare `LiveRegionMode.Polite`.
- **Contrast & Dynamic Color:** Zero hard-coded colors; all surfaces, text, and balance highlights use `MaterialTheme.colorScheme.*` and WCAG AA-verified `LocalMorselPlateColors`.
- **Accessibility Test Framework (ATF):** All Compose UI tests for `OnboardingScreen` MUST run with `composeRule.enableAccessibilityChecks()`.

---

## 6. Privacy, Security & Manifest Invariants

| Requirement                  | Guarantee                                                                                                         |
| ---------------------------- | ----------------------------------------------------------------------------------------------------------------- |
| New Android permissions      | **Zero** new manifest permissions (`verifyReleaseManifestPrivacy` unchanged)                                      |
| Cold permission prompts      | **Zero** prompts on launch; `POST_NOTIFICATIONS` requested strictly on user opt-in toggle in Step 3               |
| Network calls in onboarding  | **Zero** network calls, zero remote images/fonts, zero telemetry/analytics                                        |
| Plaintext leakage            | `OnboardingPreferencesStore` stores only `completed_version` (`Int`) and `completed_at_epoch_millis` (`Long`)     |
| Main-thread disk I/O         | **Zero** (`StrictMode` clean); all `SharedPreferences` and Room checks run on `Dispatchers.IO`                    |
| Recents & Autofill hardening | Inherited automatically from `MainActivity` (`setRecentsScreenshotEnabled(false)`, `IMPORTANT_FOR_AUTOFILL_NO_*`) |
| Reset behavior               | `EncryptedStorage.reset()` clears `morsel_onboarding_prefs` so wiped devices restart onboarding cleanly           |
| ProGuard / R8                | `@Serializable data class OnboardingRoute` and immutable UI models registered cleanly (no reflection surprises)   |

---

## 7. Testing & Verification Requirements

### 7.1 Pure JVM Unit Tests (`testDebugUnitTest`)

1. **`OnboardingPreferencesStoreTest`:**
   - Default state is `completedVersion = 0` (`isCompleted = false`).
   - `markCompleted` persists version + timestamp across reads; `clear()` resets to defaults.
2. **`OnboardingGateResolverTest`:**
   - Fresh install with empty DB + no enabled reminders → `SHOW_ONBOARDING`.
   - Returning user with `completedVersion = 1` → `COMPLETED` with zero DB queries invoked.
   - Upgrade user (`completedVersion = 0`) with >= 1 logged entry OR >= 1 planned entry OR >= 1 goal OR >= 1 enabled reminder → auto-marks `completedVersion = 1` and returns `COMPLETED`.
   - Post-reset (`clear()` + empty DB) → `SHOW_ONBOARDING`.
   - Re-throws `CancellationException` cleanly.
3. **`OnboardingViewModelTest`:**
   - Toggling meal balance highlights updates `MealBalancePreferencesStore` and reflects immediately in `uiState`.
   - Enabling a meal reminder updates `MealReminderStore` and invokes `MealReminderScheduler.rescheduleAll()`.
   - Declining notification permission keeps the slot disabled and sets `notificationPermissionDenied = true`.
   - Customizing a slot time persists and reschedules.
   - Completing onboarding (`isReplay = false`) marks `OnboardingPreferencesStore` completed; replay mode (`isReplay = true`) does NOT overwrite completion metadata.
   - Unsupported NPU sets `supportsOnDeviceAi = false`; supported NPU sets `supportsOnDeviceAi = true`.

### 7.2 Instrumented Compose UI & Accessibility Tests (`connectedDebugAndroidTest`)

1. **`OnboardingScreenTest` (with `enableAccessibilityChecks()`):**
   - Full 4-step walkthrough: Step 1 → Next → Step 2 (toggle Meal Balance highlights off & on, open & dismiss Healthy Eating Plate about sheet) → Next → Step 3 (customize time) → Next → Step 4 (verify CTA triggers completion callback).
   - Skip flow from Step 1 invokes completion immediately.
   - Back navigation steps backward from Step 4 → 3 → 2 → 1.
   - Replay mode (`isReplay = true`) displays **Close** / **Done** and hides quick-start action cards.
   - Conditional On-Device AI note renders ONLY when `supportsOnDeviceAi = true`.
2. **Navigation & Storage Gate Integration Test:**
   - Fresh install opens `OnboardingRoute`; completing routes to `LogRoute` and pressing Back does not return to `OnboardingRoute`.
   - Existing user with 1 entry opens `LogRoute` directly without mounting `OnboardingRoute`.
   - `SettingsScreen` → **Welcome guide** opens `OnboardingRoute(isReplay = true)` and pops cleanly back to `SettingsRoute`.

### 7.3 Static & Build Verification

- `./gradlew testDebugUnitTest spotlessCheck detektMain detektTest detektDebugAndroidTest lintDebug verifyReleaseManifestPrivacy assembleDebug assembleRelease`
- `npm run format:check`

---

## 8. Phased Implementation Plan

1. **Phase 1 — Data Layer & Startup Gate:**
   - Add `OnboardingPreferences`, `OnboardingPreferencesStore` (`SharedPreferencesOnboardingPreferencesStore` + `InMemoryOnboardingPreferencesStore`), and `OnboardingGateResolver`.
   - Add lightweight `hasAny*()` queries to `EntryDao`, `PlannedEntryDao`, and `GoalDao` (if not already present) for the upgrade-safety check.
   - Wire `onboardingPreferencesStore` and `onboardingGateState` into `AppContainer` (including `wipe` cleanup on `EncryptedStorage.reset()`) and `MainActivity` / `MorselApp`.
   - Add `OnboardingPreferencesStoreTest` and `OnboardingGateResolverTest`.
2. **Phase 2 — Onboarding Screen, ViewModel & Interactive Steps:**
   - Add `OnboardingRoute` in `MorselRoutes.kt`, `OnboardingViewModel`, `OnboardingDestination`, and `OnboardingScreen` (4 steps: Welcome & Privacy, Interactive Meal Balance preview, Optional Meal Reminders with contextual `POST_NOTIFICATIONS` + time picker, Ready to Begin launchpad).
   - Add all strings in `strings.xml` following `ui-style.md` sentence-case and typographic rules.
   - Register `fyi.morsel.data.onboarding.*` and `fyi.morsel.ui.onboarding.*` models in [`compose-stability.conf`](../apps/android/app/compose-stability.conf).
   - Add `OnboardingViewModelTest` and `OnboardingScreenTest` (with ATF accessibility checks).
3. **Phase 3 — Settings Replay & Spec/Routing Polish:**
   - Add the **Welcome guide** row to [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) launching `OnboardingRoute(isReplay = true)`.
   - Update [`specs/routing.md`](./routing.md) route diagram and route table to include `OnboardingRoute`.
   - Run full test, lint, detekt, privacy manifest, and release build verification.
