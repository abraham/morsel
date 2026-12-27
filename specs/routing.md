# Routing & Navigation Specification

## 1. Purpose, Scope, and Principles

This specification defines the complete screen topology, type-safe route contracts, back-stack semantics, deep-link behavior, cross-screen state handoffs, modal surfaces, and privacy invariants for **Morsel** (`fyi.morsel`).

It aligns with and preserves every encryption, privacy, device-support, UI, notification, planning, shopping, signals, goals, onboarding, and sync invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`meal-notifications.md`](./meal-notifications.md), [`on-device-ai.md`](./on-device-ai.md), [`signals.md`](./signals.md), [`goals.md`](./goals.md), [`onboarding.md`](./onboarding.md), [`device-sync.md`](./device-sync.md), [`ui-style.md`](./ui-style.md), and [`device-support.md`](./device-support.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Single-Activity, Type-Safe Navigation Compose:** Morsel uses a single `ComponentActivity` ([`MainActivity`](../apps/android/app/src/main/java/fyi/morsel/MainActivity.kt), `android:launchMode="singleTop"`) and a single `NavHost` in [`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt) backed by `androidx.navigation:navigation-compose` with `@Serializable` Kotlin route types in [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt). String-based route templates and untyped `Bundle` keys MUST NOT be added.
2. **Fail-Closed Storage Gate Before Navigation:** Encrypted storage initialization (`StorageStatus`) sits above `MorselApp`. No `NavHost` route, screen, or reminder deep link MAY render or execute while storage is `Checking` or `Failed`.
3. **Zero Plaintext in Navigation Arguments or IPC Bundles:** Route parameters and `SavedStateHandle` entries MUST contain only opaque database IDs, enums, ISO dates, primitive flags/counts, or opaque random photo file names. Meal descriptions, notes, place names, and goal text MUST NEVER be serialized into route arguments or `SavedStateHandle` IPC `Bundle`s.
4. **Thin Destination Glue, Pure Screen Composables:** Each route binds a `*Destination` composable (owning `ViewModel` creation, lifecycle/handoff collection, and navigation callbacks) to a stateless `*Screen` composable that has zero dependency on `NavController`.
5. **Non-Disruptive Deep Links & Graceful Hardware Degradation:** Notification launches MUST never interrupt active capture, editing, or planning flows, and camera-first routes MUST seamlessly route to text-first [`EditorRoute`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt) on devices without camera hardware or photo storage.

---

## 2. Complete Route & Screen Map

The diagram below captures every entry point, the pre-navigation encrypted storage and onboarding gate, all 20 `NavHost` routes, back-stack policies, cross-screen handoffs, in-screen modal overlays, and external system exits.

```mermaid
flowchart TD
    %% ── External Entry Points ────────────────────────────────────────────────
    Launcher(["Launcher Icon<br/>ACTION_MAIN / LAUNCHER"])
    Reminder(["Meal Reminder Notification<br/>ACTION_LOG_FOOD_REMINDER + EXTRA_SLOT_ID"])

    Launcher --> MainActivity
    Reminder --> MainActivity

    %% ── Pre-Navigation Gate (MainActivity) ───────────────────────────────────
    subgraph Gate["MainActivity — Pre-NavHost Encrypted Storage Gate"]
        MainActivity{"StorageStatus"}
        Checking["StorageLoadingScreen<br/>(Checking / Migrating / Locked)"]
        Recovery["StorageRecoveryScreen<br/>(StorageStatus.Failed)<br/>Modal: Reset Confirm Dialog"]

        MainActivity -- "Checking / Migrating / Locked" --> Checking
        MainActivity -- "Failed<br/>(clears pending reminder)" --> Recovery
        Recovery -- "Retry / Reset" --> MainActivity
    end

    %% ── Main NavHost (MorselApp) ─────────────────────────────────────────────
    subgraph NavHost["MorselApp — NavHost (startDestination = OnboardingRoute or LogRoute)"]
        %% First-Time Onboarding
        Onboarding["OnboardingRoute(isReplay)<br/>OnboardingScreen (4 Steps)<br/>Sheet: HealthyEatingPlateAboutSheet<br/>Dialog: Time Picker · System: POST_NOTIFICATIONS"]

        %% Primary Surfaces
        subgraph Primary["Primary Surfaces (MorselFloatingToolbar)"]
            Log["LogRoute<br/>LogScreen (Day / Week / Month)<br/>Sheets: PlannedEntryActionSheet<br/>FAB Menu (BackHandler)"]
            Shopping["ShoppingListRoute<br/>ShoppingListScreen<br/>Dialog: Clear All Confirm"]
        end

        %% Logging & Planning Flows
        subgraph Flows["Logging & Meal Planning Flows"]
            Capture["CaptureRoute<br/>CaptureScreen (CameraX)<br/>System: Photo Picker, CAMERA Perm, App Settings"]
            Editor["EditorRoute<br/>EditorScreen<br/>Sheet: LocationPickerSheet<br/>Dialogs: Discard, Date/Time, Photo Lightbox<br/>System: Photo Picker, Location Perm"]
            PlanMeal["PlanMealRoute<br/>PlanMealScreen<br/>Dialogs: Discard, Date Picker, Time Picker"]
            PlanNextWeek["PlanNextWeekRoute<br/>PlanNextWeekScreen (7-Day Editor)<br/>Sheet: EditWeekSlotSheet<br/>Dialogs: Discard, Replace Edits, Start Date Picker, Time Picker"]
        end

        %% Settings, Signals & SMART Goals
        subgraph SettingsArea["Settings, Signals & SMART Goals"]
            Settings["SettingsRoute<br/>SettingsScreen"]
            Signals["SignalsRoute<br/>SignalsScreen<br/>Sheets: SignalInfo, SignalsSettings<br/>Dialog: Clear Actions Confirm"]
            Goals["GoalsRoute<br/>GoalsScreen"]
            GoalEditor["GoalEditorRoute<br/>GoalEditorScreen<br/>Dialogs: Discard, End Date Picker"]
            MealNotifs["MealNotificationsRoute<br/>MealNotificationsScreen<br/>Dialog: Time Picker<br/>System: POST_NOTIFICATIONS, OS Settings"]
            AiSettings["AiSettingsRoute<br/>AiSettingsScreen<br/>Dialogs: Metered Network, Delete Model"]
            LocationsSettings["LocationsSettingsRoute<br/>LocationsSettingsScreen<br/>Sheet: SavedPlaceEditorSheet<br/>Dialog: Geocoding Server<br/>System: Location Perm, App Settings"]
            FoodSuggestionsSettings["FoodSuggestionsSettingsRoute<br/>FoodSuggestionsSettingsScreen"]
            MealBalanceSettings["MealBalanceSettingsRoute<br/>MealBalanceSettingsScreen<br/>Sheet: HealthyEatingPlateAboutSheet"]
            SyncSettings["SyncSettingsRoute<br/>SyncSettingsScreen (Hub)<br/>Dialogs: Cadence, WebDAV Server,<br/>Remove/Re-key/Turn Off/Delete Confirm"]
            SyncSetup["SyncSetupRoute(mode)<br/>SyncSetupScreen (2 Steps)"]
            SyncPair["SyncPairDeviceRoute(mode)<br/>SyncPairDeviceScreen (FLAG_SECURE, ZXing)<br/>System: CAMERA Perm"]
            SyncPhrase["SyncRecoveryPhraseRoute(mode)<br/>SyncRecoveryPhraseScreen (FLAG_SECURE)"]
        end

        %% Reminder Resolver (inside MorselApp)
        Resolver{"ReminderDestinationResolver<br/>canOpenFrom(currentDest)?"}
    end

    MainActivity -- "Ready (completed / existing user)" --> Log
    MainActivity -- "Ready (fresh install)" --> Onboarding
    MainActivity -. "Ready + logFoodTrigger > 0" .-> Resolver

    %% Onboarding Transitions
    Onboarding -- "Skip / Go to my log<br/>(popUpTo Onboarding inclusive)" --> Log
    Onboarding -- "Log first meal<br/>(Log -> Capture or Editor)" --> Capture
    Onboarding -- "Plan meals ahead<br/>(Log -> PlanMealRoute)" --> PlanMeal
    Onboarding -. "Replay Done / Close<br/>(popBackStack)" .-> Settings

    %% Reminder Resolution Edges
    Resolver -- "hasPhotoStore && hasCamera<br/>(popUpTo LogRoute, inclusive=false)" --> Capture
    Resolver -- "no camera / no photoStore<br/>(popUpTo LogRoute, inclusive=false)" --> Editor

    %% Primary Navigation Edges
    Log -- "Shopping tab<br/>(launchSingleTop)" --> Shopping
    Shopping -- "Log tab / Back<br/>(popBackStack)" --> Log
    Shopping -- "Plan a meal CTA" --> PlanMeal
    Shopping -- "Plan next week CTA" --> PlanNextWeek

    %% Log -> Flows & Settings
    Log -- "Add Food / Log Planned w/ Photo<br/>(hasPhotoStore && hasCamera)" --> Capture
    Log -- "Add Drink / Edit Entry / + Item /<br/>Add Food (no camera)" --> Editor
    Log -- "Plan Meal / Plan for Date /<br/>Edit Planned Entry" --> PlanMeal
    Log -- "Plan Next Week / Plan Week" --> PlanNextWeek
    Log -- "Pinned Goal Chip<br/>(goalId)" --> GoalEditor
    Log -- "Settings icon<br/>(launchSingleTop)" --> Settings

    %% Capture <-> Editor & Log
    Capture -- "Next (returnToEditor=false)<br/>or Skip<br/>(popUpTo CaptureRoute, inclusive=true)" --> Editor
    Capture -. "Next (returnToEditor=true)<br/>CapturedPhotosNavResult + popBackStack" .-> Editor
    Capture -. "Log planned now<br/>LogHandoffViewModel + popBackStack" .-> Log
    Editor -- "Add photo from camera<br/>(returnToEditor=true)" --> Capture
    Editor -. "Save / Delete / SavedFromPlan<br/>LogHandoffViewModel + popBackStack" .-> Log
    PlanMeal -- "Plan a full week<br/>(popUpTo PlanMeal inclusive)" --> PlanNextWeek
    PlanMeal -. "BatchCreated / Updated / Deleted<br/>LogHandoffViewModel + popBackStack" .-> Log
    PlanNextWeek -. "Save (WeekPlanReplaced)<br/>LogHandoffViewModel + popBackStack" .-> Log
    PlanNextWeek -- "Save & shop<br/>(popUpTo PlanNextWeek inclusive)" --> Shopping

    %% Settings & Insights Tree
    Settings -- "Goals<br/>(launchSingleTop)" --> Goals
    Settings -- "Signals<br/>(launchSingleTop)" --> Signals
    Settings -- "Locations<br/>(launchSingleTop)" --> LocationsSettings
    Settings -- "Food suggestions<br/>(launchSingleTop)" --> FoodSuggestionsSettings
    Settings -- "Meal balance<br/>(launchSingleTop)" --> MealBalanceSettings
    Settings -- "Meal reminders<br/>(launchSingleTop)" --> MealNotifs
    Settings -- "On-device AI<br/>(launchSingleTop)" --> AiSettings
    Settings -- "Device sync<br/>(launchSingleTop)" --> SyncSettings
    Settings -- "Welcome guide<br/>(isReplay=true, launchSingleTop)" --> Onboarding
    SyncSettings -- "Set up / Join" --> SyncSetup
    SyncSettings -- "Pair another device" --> SyncPair
    SyncSettings -- "Recovery phrase" --> SyncPhrase
    SyncSetup -- "Pair / Scan QR" --> SyncPair
    SyncSetup -- "Backup / Join phrase" --> SyncPhrase
    SyncPair -- "Use recovery phrase instead" --> SyncPhrase
    Recovery -. "Reset & restore from sync" .-> SyncPhrase
    Signals -- "Goals summary card<br/>(launchSingleTop)" --> Goals
    Goals -- "Create / Edit goal" --> GoalEditor
    GoalEditor -. "Save / Archive / Delete<br/>LogHandoffViewModel + popBackStack" .-> Goals
    GoalEditor -. "Delete (when opened from Log)<br/>LogHandoffViewModel + popBackStack" .-> Log
```

> **Legend:** Solid arrows (`-->`) denote forward `navController.navigate(...)` transitions or state gates. Dashed arrows (`-.->`) denote pop/return transitions carrying in-memory (`LogHandoffViewModel`) or `SavedStateHandle` (`CapturedPhotosNavResult`) handoffs, or asynchronous reminder trigger routing.

---

## 3. Pre-Navigation Application Gate (`MainActivity`)

Before [`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt) is composed, [`MainActivity`](../apps/android/app/src/main/java/fyi/morsel/MainActivity.kt) observes `container.storage.status: StateFlow<StorageStatus>` and enforces a five-state gate:

| `StorageStatus`           | Rendered Surface                                                                                                                                                                                                                        | Navigation / Deep-Link Policy                                                                                                                                                                                                                                                                                                          |
| ------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `StorageStatus.Checking`  | [`StorageLoadingScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageLoadingScreen.kt) (`migrating = false`)                                                                                                        | `NavHost` is not yet mounted. Shows a calm loading indicator after `150 ms`; pending reminder triggers stay queued until `Ready` or `Failed`.                                                                                                                                                                                          |
| `StorageStatus.Migrating` | [`StorageLoadingScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageLoadingScreen.kt) (`migrating = true`)                                                                                                         | `NavHost` is not yet mounted. Immediately shows an animated loading indicator and `"Updating your food log…"` while Room schema migrations run, then transitions directly to `Ready`.                                                                                                                                                  |
| `StorageStatus.Locked`    | [`StorageLoadingScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageLoadingScreen.kt) (`migrating = false`)                                                                                                        | Device is locked (e.g., background `MY_PACKAGE_REPLACED` / `BOOT_COMPLETED`). Automatically re-checked via `checkIfNeeded()` once the user unlocks and brings `MainActivity` to the foreground.                                                                                                                                        |
| `StorageStatus.Ready`     | [`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt) (`NavHost`) or [`StorageLoadingScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageLoadingScreen.kt) while `OnboardingGateState.CHECKING` | Normal routing active once [`OnboardingGateResolver`](../apps/android/app/src/main/java/fyi/morsel/data/onboarding/OnboardingGateResolver.kt) resolves (`SHOW_ONBOARDING` on fresh installs or `COMPLETED` for returning/upgrading users). Queued reminder triggers auto-complete onboarding and route via `onLogFoodTriggerConsumed`. |
| `StorageStatus.Failed`    | [`StorageRecoveryScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageRecoveryScreen.kt)                                                                                                                            | `NavHost` is unmounted. Pending reminder triggers are cleared immediately. Transient failures (`unrecoverable = false`) auto-retry once on foreground unlock; unrecoverable failures fail closed.                                                                                                                                      |

### Activity-Level Navigation & Security Configuration

- `android:launchMode="singleTop"` in [`AndroidManifest.xml`](../apps/android/app/src/main/AndroidManifest.xml): ensures tapping a meal reminder notification while Morsel is already open invokes `MainActivity.onNewIntent(...)` instead of creating a duplicate task/activity stack.
- `android:enableOnBackInvokedCallback="true"`: enables Android 14+ Predictive Back animations across the `NavHost` and is verified at build time by `verifyReleaseManifestPrivacy` in [`app/build.gradle.kts`](../apps/android/app/build.gradle.kts).
- `setRecentsScreenshotEnabled(false)` and `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`: protect every routed screen from unencrypted recents snapshots and autofill leakage.

---

## 4. Route Catalog & Parameter Contracts

All routes are defined in [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt) as `@Serializable` types.

### 4.1 Route Table

| Route Type                     | Destination / Screen                                                                                                                                                                                                                                                  | Arguments & Defaults                                                                                                                                                                                                                                                                     | Dependency Guard                                                                                                                                |
| ------------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| `OnboardingRoute`              | [`OnboardingDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/onboarding/OnboardingDestination.kt) / [`OnboardingScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/onboarding/OnboardingScreen.kt)                                                 | `isReplay: Boolean = false`. **Start destination on fresh installs.**                                                                                                                                                                                                                    | Always available when `StorageStatus.Ready`. Replay mode pops cleanly back to `SettingsRoute`.                                                  |
| `LogRoute`                     | [`LogDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/log/LogDestination.kt) / [`LogScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/log/LogScreen.kt)                                                                                           | None (`data object`). **Start destination for returning users.**                                                                                                                                                                                                                         | Always available when `StorageStatus.Ready`.                                                                                                    |
| `CaptureRoute`                 | [`CaptureDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/capture/CaptureDestination.kt) / [`CaptureScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/capture/CaptureScreen.kt)                                                                   | `itemType: ItemType = FOOD`<br/>`initialSlot: EntrySlot? = null`<br/>`plannedEntryId: Long? = null`<br/>`maxPhotos: Int = MAX_PHOTOS_PER_ITEM`<br/>`returnToEditor: Boolean = false`<br/>`targetItemIndex: Int = 0`<br/>`entrySource: SignalEntrySource = CAMERA_FIRST`                  | If `photoStore == null`, immediately calls `onNavigateBack()`. Callers also gate on `hasCamera`.                                                |
| `EditorRoute`                  | [`EditorDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorDestination.kt) / [`EditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt)                                                                         | `entryId: Long? = null`<br/>`initialItemType: ItemType = FOOD`<br/>`initialSlot: EntrySlot? = null`<br/>`plannedEntryId: Long? = null`<br/>`initialPhotoFileNames: List<String> = emptyList()`<br/>`startWithNewItem: Boolean = false`<br/>`entrySource: SignalEntrySource = TEXT_FIRST` | Always available. If `entryId` no longer exists in DB, emits `EditorEvent.NotFound` and pops back.                                              |
| `PlanMealRoute`                | [`PlanMealDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/PlanMealDestination.kt) / [`PlanMealScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/PlanMealScreen.kt)                                                                     | `plannedEntryId: Long? = null`<br/>`initialDateIso: String? = null` (`YYYY-MM-DD`)<br/>`initialSlot: EntrySlot? = null`                                                                                                                                                                  | If `plannedEntryRepository == null`, immediately pops back. Emits `NotFound` if `plannedEntryId` is missing.                                    |
| `PlanNextWeekRoute`            | [`PlanNextWeekDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/PlanNextWeekDestination.kt) / [`PlanNextWeekScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/PlanNextWeekScreen.kt)                                                     | `targetWeekStartIso: String? = null` (`YYYY-MM-DD`, defaults to locale-aware next week start)                                                                                                                                                                                            | If `plannedEntryRepository == null`, immediately pops back.                                                                                     |
| `ShoppingListRoute`            | [`ShoppingListDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/shopping/ShoppingListDestination.kt) / [`ShoppingListScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/shopping/ShoppingListScreen.kt)                                             | None (`data object`).                                                                                                                                                                                                                                                                    | If `shoppingListRepository == null`, immediately pops back.                                                                                     |
| `SettingsRoute`                | [`SettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsDestination.kt) / [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt)                                                             | None (`data object`).                                                                                                                                                                                                                                                                    | Always available. Optional rows (`Goals`, `Food suggestions`, `Meal balance`, `Locations`, `Device sync`) hide when their dependency is absent. |
| `SignalsRoute`                 | [`SignalsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/signals/SignalsDestination.kt) / [`SignalsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/signals/SignalsScreen.kt)                                                                   | None (`data object`).                                                                                                                                                                                                                                                                    | Always available. Goals summary CTA hides if `goalRepository == null`.                                                                          |
| `GoalsRoute`                   | [`GoalsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/goals/GoalsDestination.kt) / [`GoalsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/goals/GoalsScreen.kt)                                                                               | None (`data object`).                                                                                                                                                                                                                                                                    | If `goalRepository == null`, immediately pops back.                                                                                             |
| `GoalEditorRoute`              | [`GoalEditorDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/goals/GoalEditorDestination.kt) / [`GoalEditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/goals/GoalEditorScreen.kt)                                                           | `goalId: Long? = null`                                                                                                                                                                                                                                                                   | If `goalRepository == null`, immediately pops back. Emits `NotFound` if `goalId` is missing.                                                    |
| `MealNotificationsRoute`       | [`MealNotificationsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/MealNotificationsDestination.kt) / [`MealNotificationsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/MealNotificationsScreen.kt)                         | None (`data object`).                                                                                                                                                                                                                                                                    | Always available.                                                                                                                               |
| `AiSettingsRoute`              | [`AiSettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/AiSettingsDestination.kt) / [`AiSettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/AiSettingsScreen.kt)                                                     | None (`data object`).                                                                                                                                                                                                                                                                    | Always available; shows device NPU capability status natively.                                                                                  |
| `LocationsSettingsRoute`       | [`LocationsSettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/LocationsSettingsDestination.kt) / [`LocationsSettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/LocationsSettingsScreen.kt)                         | None (`data object`).                                                                                                                                                                                                                                                                    | If `savedPlaceRepository == null`, immediately pops back.                                                                                       |
| `FoodSuggestionsSettingsRoute` | [`FoodSuggestionsSettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/FoodSuggestionsSettingsDestination.kt) / [`FoodSuggestionsSettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/FoodSuggestionsSettingsScreen.kt) | None (`data object`).                                                                                                                                                                                                                                                                    | Shown in Settings when `foodAutocompleteRepository != null`.                                                                                    |
| `MealBalanceSettingsRoute`     | [`MealBalanceSettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/MealBalanceSettingsDestination.kt) / [`MealBalanceSettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/MealBalanceSettingsScreen.kt)                 | None (`data object`).                                                                                                                                                                                                                                                                    | Shown in Settings when `mealBalanceEngine != null`.                                                                                             |
| `SyncSettingsRoute`            | [`SyncSettingsDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncSettingsDestination.kt) / [`SyncSettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncSettingsScreen.kt)                                                     | None (`data object`).                                                                                                                                                                                                                                                                    | Shown in Settings when `showDeviceSync` is enabled (`true` in all builds).                                                                      |
| `SyncSetupRoute`               | [`SyncSetupDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncSetupDestination.kt) / [`SyncSetupScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncSetupScreen.kt)                                                                 | `mode: SyncSetupMode = CHOOSE` (`CHOOSE`, `CREATE`, `JOIN`). No credentials in route args.                                                                                                                                                                                               | Holds credentials strictly in `SyncSetupViewModel` memory; cleared in `onCleared()`.                                                            |
| `SyncPairDeviceRoute`          | [`SyncPairDeviceDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncPairDeviceDestination.kt) / [`SyncPairDeviceScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncPairDeviceScreen.kt)                                             | `mode: SyncPairMode = SHOW_QR` (`SHOW_QR`, `SCAN_QR`). No secrets in route args.                                                                                                                                                                                                         | Enforces `FLAG_SECURE`; degrades gracefully to recovery phrase when `!hasCamera`.                                                               |
| `SyncRecoveryPhraseRoute`      | [`SyncRecoveryPhraseDestination`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncRecoveryPhraseDestination.kt) / [`SyncRecoveryPhraseScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/sync/SyncRecoveryPhraseScreen.kt)                             | `mode: SyncRecoveryPhraseMode = VIEW_BACKUP` (`VIEW_BACKUP`, `JOIN_OR_RESTORE`). No words or keys in route args.                                                                                                                                                                         | Enforces `FLAG_SECURE` and `IncognitoTextInput`; also reachable from unrecoverable `StorageRecoveryScreen`.                                     |

### 4.2 Parameter Safety Rules

- Every route parameter MUST be non-sensitive: numeric primary keys (`Long?`), closed enums (`ItemType`, `EntrySlot`, `SignalEntrySource`), calendar date strings (`initialDateIso`), counts/indices (`Int`), booleans, or opaque random photo file names (`initialPhotoFileNames`).
- Invalid or unparseable `initialDateIso` values MUST degrade gracefully (`runCatching { LocalDate.parse(it) }.getOrNull()`) rather than crashing the destination.
- Any edit route (`EditorRoute(entryId = ...)`, `PlanMealRoute(plannedEntryId = ...)`, `GoalEditorRoute(goalId = ...)`) MUST handle missing records (e.g., deleted concurrently or after storage reset) by emitting a `NotFound` event and calling `onNavigateBack()`.

---

## 5. Back-Stack Policies & Flow Mechanics

### 5.1 Primary Navigation (`MorselFloatingToolbar`)

[`MorselFloatingToolbar`](../apps/android/app/src/main/java/fyi/morsel/ui/common/MorselFloatingToolbar.kt) exposes two primary tabs: **Log** (`LogRoute`) and **Shopping** (`ShoppingListRoute`).

- `LogRoute` is always the root of the back stack (`startDestination = LogRoute`).
- Selecting **Shopping** from `LogScreen` navigates to `ShoppingListRoute` with `launchSingleTop = true` so repeated taps never duplicate `ShoppingListRoute`.
- Selecting **Log** (or pressing Back) from `ShoppingListScreen` calls `navController.popBackStack()`, returning cleanly to the existing `LogRoute` instance with its Day/Week/Month zoom level, anchor date, and scroll position preserved.
- From `ShoppingListScreen`, tapping **Plan a meal** pushes `PlanMealRoute()` onto the stack (`LogRoute -> ShoppingListRoute -> PlanMealRoute`); saving or backing out returns to `ShoppingListRoute`, whose list reactively updates from Room.

### 5.2 Camera-First Logging Flow (`LogRoute -> CaptureRoute -> EditorRoute`)

Morsel supports two distinct modes of `CaptureRoute`:

1. **New-entry capture (`returnToEditor = false`):**
   - Opened from `LogScreen` (**Log food** or **Log planned with photo**) or a meal reminder notification when `dependencies.photoStore != null && dependencies.hasCamera`.
   - On devices where `!hasCamera` or `photoStore == null`, callers MUST skip `CaptureRoute` and navigate directly to `EditorRoute` with the same `itemType`, `initialSlot`, `plannedEntryId`, and `entrySource`.
   - **Next (with photos):** Navigates to `EditorRoute(..., initialPhotoFileNames = fileNames)` using `popUpTo<CaptureRoute> { inclusive = true }`. `CaptureRoute` is removed from the back stack so pressing Back from `EditorScreen` returns directly to `LogRoute`, never back into the camera.
   - **Skip (without photos):** Discards any captured temporary photos and replaces `CaptureRoute` with `EditorRoute` (`popUpTo<CaptureRoute> { inclusive = true }`), preserving `NOTIFICATION_DEEP_LINK` as `entrySource` if launched from a reminder or falling back to `TEXT_FIRST`.
   - **Log planned now (no photo):** Logs the matched planned entry immediately, posts `PendingPlanHandoff.LoggedPlannedEntry` to `LogHandoffViewModel`, and pops back to `LogRoute`.
   - **Cancel / System Back:** Discards any unattached temporary photos via `CaptureViewModel.discardCapturedPhotos()` and pops back.

2. **Add-photo capture from an existing editor (`returnToEditor = true`):**
   - Opened from `EditorScreen` when the user taps the camera action on item `targetItemIndex` (`maxPhotos = remainingPhotoSlots`).
   - **Next:** Writes `targetItemIndex` and the opaque encrypted photo file names into `navController.previousBackStackEntry?.savedStateHandle` via [`CapturedPhotosNavResult.set`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt) and calls `popBackStack()`. `EditorDestination` observes `CapturedPhotosNavResult.photosFlow(savedStateHandle)`, appends the photos to `targetItemIndex`, and clears the result key immediately.
   - **Cancel / System Back:** Discards newly captured temporary photos and pops back to `EditorRoute` with existing edits intact.

```mermaid
sequenceDiagram
    participant Log as LogRoute
    participant Cap as CaptureRoute
    participant Ed as EditorRoute
    participant Handoff as LogHandoffViewModel

    Note over Log,Ed: Flow A — New Food Entry (Camera-First)
    Log->>Cap: navigate(CaptureRoute(returnToEditor=false))
    alt User takes photo(s) & taps Next
        Cap->>Ed: navigate(EditorRoute(initialPhotoFileNames))<br/>popUpTo(CaptureRoute, inclusive=true)
    else User taps Skip
        Cap->>Ed: discard temp photos + navigate(EditorRoute)<br/>popUpTo(CaptureRoute, inclusive=true)
    else User taps Cancel / Back
        Cap-->>Log: discard temp photos + popBackStack()
    end

    Note over Ed,Cap: Flow B — Add More Photos From Editor
    Ed->>Cap: navigate(CaptureRoute(returnToEditor=true, targetItemIndex))
    Cap-->>Ed: CapturedPhotosNavResult.set(previousSavedStateHandle)<br/>+ popBackStack()

    Note over Ed,Log: Flow C — Save or Delete Entry
    Ed->>Handoff: setPendingDelete(entry) or setPendingPlan(LoggedPlannedEntry)
    Ed-->>Log: popBackStack()
    Log->>Handoff: consumeDelete() / consumePlan() → show Undo Snackbar
```

### 5.3 Settings, Signals & Goals Hierarchy

- All hub-to-subpage transitions under Settings (`SettingsRoute`, `SignalsRoute`, `GoalsRoute`, `LocationsSettingsRoute`, `FoodSuggestionsSettingsRoute`, `MealBalanceSettingsRoute`, `MealNotificationsRoute`, `AiSettingsRoute`, `SyncSettingsRoute`) MUST use `launchSingleTop = true`.
- `GoalsRoute` is reachable from two parents:
  - `SettingsRoute -> GoalsRoute`
  - `SettingsRoute -> SignalsRoute -> GoalsRoute` (via the Signals Goals summary card)
- `GoalEditorRoute(goalId = ...)` is reachable from two parents:
  - `GoalsRoute -> GoalEditorRoute(goalId = null | id)`
  - `LogRoute -> GoalEditorRoute(goalId = id)` (tapping a pinned goal chip in `PinnedGoalsStrip`)
- Pressing Back from `GoalEditorRoute` always returns to whichever parent pushed it (`GoalsRoute` or `LogRoute`), prompting to discard if `hasUnsavedChanges` is true.
- When a goal is deleted from `GoalEditorRoute`, `GoalEditorDestination` posts `setPendingDeletedGoal(goal)` to `LogHandoffViewModel` and pops back. Whichever parent becomes active (`GoalsDestination` or `LogDestination`) consumes `pendingDeletedGoal`, shows the `"Goal deleted"` Undo snackbar, and restores the goal via `goalRepository.restoreGoal(goal)` if the user taps **Undo**.

---

## 6. External Entry Points & Meal Reminder Deep Links

### 6.1 Supported Entry Points

| Entry Point                          | Manifest / Trigger                                                                                                                                                                               | Behavior                                                                                                                                                                                                                      |
| ------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **App Launcher**                     | `ACTION_MAIN` + `CATEGORY_LAUNCHER` on `MainActivity`                                                                                                                                            | Cold-starts into `StorageStatus` gate → `LogRoute`.                                                                                                                                                                           |
| **Local Meal Reminder Notification** | Explicit `Intent(context, MainActivity::class.java)` with `ACTION_LOG_FOOD_REMINDER` and `EXTRA_SLOT_ID` (`FLAG_ACTIVITY_SINGLE_TOP \| FLAG_ACTIVITY_CLEAR_TOP`, `PendingIntent.FLAG_IMMUTABLE`) | Triggers `MainActivity.consumeReminderIntent(...)` on cold start (`savedInstanceState == null`) or warm launch (`onNewIntent`), clearing `intent.action = null` immediately so configuration changes never replay the launch. |

### 6.2 Deliberately Excluded External Deep Links

Morsel MUST NOT expose:

- Custom URI schemes (`morsel://...`) or HTTP(S) Android App Links (`autoVerify="true"`).
- External `ACTION_SEND` / `ACTION_VIEW` intent filters.

Keeping `MainActivity` limited to the launcher intent and internal explicit notification `PendingIntent`s eliminates external intent-injection vectors against encrypted data.

### 6.3 Reminder Routing Rules (`ReminderDestinationResolver`)

When `logFoodTrigger > 0` inside [`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt):

1. **Signal recording:** If `logFoodSlot != null`, records `SignalEventDraft.reminderTapped(...)` (respecting the user's Signals toggle).
2. **Non-interruption guard (`canOpenFrom`):** [`ReminderDestinationResolver.canOpenFrom`](../apps/android/app/src/main/java/fyi/morsel/navigation/ReminderDestinationResolver.kt) is checked both _before_ and _after_ the suspending database lookup.
   - **Allowed current destinations:** `null`, `LogRoute`, `SettingsRoute`, `SignalsRoute`, `GoalsRoute`, `ShoppingListRoute`, `LocationsSettingsRoute`, `MealNotificationsRoute`, `AiSettingsRoute`, `SyncSettingsRoute`.
   - **Blocked current destinations:** `CaptureRoute`, `EditorRoute`, `PlanMealRoute`, `GoalEditorRoute`, `SyncSetupRoute`, `SyncPairDeviceRoute`, `SyncRecoveryPhraseRoute`. If the user is actively capturing photos, editing an entry, planning a meal, editing a goal, or configuring/pairing Device Sync, the reminder trigger is consumed as a no-op so unsaved or sensitive work is never disrupted.
3. **Planned meal matching:** Queries `plannedEntryRepository.getNextPlannedForDateAndSlot(today, slot)` in the device's current `ZoneId` (ignoring non-cancellation exceptions gracefully).
4. **Target resolution & stack normalization:**
   - If `photoStore != null && hasCamera`: navigates to `CaptureRoute(itemType = FOOD, initialSlot = slot, plannedEntryId = matchedPlanId, returnToEditor = false, entrySource = NOTIFICATION_DEEP_LINK)`.
   - Otherwise: navigates to `EditorRoute(entryId = null, initialItemType = FOOD, initialSlot = slot, plannedEntryId = matchedPlanId, entrySource = NOTIFICATION_DEEP_LINK)`.
   - Both navigate with `popUpTo<LogRoute> { inclusive = false }`, collapsing any intermediate settings/shopping/signals routes so pressing Back after logging returns cleanly to `LogRoute`.

---

## 7. Cross-Route State Handoffs

Morsel uses exactly two cross-route result mechanisms, chosen strictly by data sensitivity:

| Mechanism                                                                                               | Scope & Persistence                                                                                           | Allowed Payload                                                                                                                                                                                   | Producers → Consumers                                                                                                                                       |
| ------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- |
| [`LogHandoffViewModel`](../apps/android/app/src/main/java/fyi/morsel/navigation/LogHandoffViewModel.kt) | Activity-scoped in-memory `ViewModel` (`MorselApp`); survives rotation, **never serialized to IPC `Bundle`**. | Plaintext in-memory domain objects needed for Undo Snackbars: `LogEntry` (delete undo), `PendingPlanHandoff` (`BatchCreated`, `LoggedPlannedEntry`, `DeletedPlannedEntry`), `Goal` (delete undo). | `EditorDestination`, `CaptureDestination`, `PlanMealDestination`, `GoalEditorDestination` → `LogDestination`; `GoalEditorDestination` → `GoalsDestination`. |
| [`CapturedPhotosNavResult`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt)    | `previousBackStackEntry.savedStateHandle`; survives process death.                                            | Opaque encrypted photo file names (`ArrayList<String>`) and `targetItemIndex: Int`. Zero plaintext metadata.                                                                                      | `CaptureDestination` (`returnToEditor = true`) → `EditorDestination`.                                                                                       |

- Every consumer MUST atomically clear its handoff slot upon consumption (`consumeDelete()`, `consumePlan()`, `consumeDeletedGoal()`, `consumeTargetItemIndex()`), preventing duplicate Undo snackbars or photo appends on recomposition or configuration change.

---

## 8. In-Screen Modal Surfaces & System Exits

Modal bottom sheets, dialogs, lightboxes, and Android system activities are **not** `NavHost` routes; they are managed via `rememberSaveable` or `ViewModel` state inside their owning screen and dismissed cleanly by Back press or scrim tap.

| Owning Screen             | In-Screen Overlays (Sheets / Dialogs)                                                                                                                                                                                                                                                | External System Activities / Contracts                                                                |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------- |
| `StorageRecoveryScreen`   | Reset-storage confirmation `AlertDialog` (only when `unrecoverable == true`).                                                                                                                                                                                                        | None.                                                                                                 |
| `LogScreen`               | `PlannedEntryActionSheet` (`ModalBottomSheet`); expandable FAB menu overlay.                                                                                                                                                                                                         | None.                                                                                                 |
| `CaptureScreen`           | Camera permission rationale/denied state inline.                                                                                                                                                                                                                                     | `RequestPermission(CAMERA)`, `PickVisualMedia` / `PickMultipleVisualMedia`, `openAppSettings()`.      |
| `EditorScreen`            | `LocationPickerSheet` (`ModalBottomSheet`, with `LocationPickerViewModel` scoped to `EditorRoute`'s `NavBackStackEntry`), Discard changes `AlertDialog`, `DatePickerDialog`, Time picker `AlertDialog`, Full-screen encrypted photo lightbox (`Dialog` with `DarkSystemBarsEffect`). | `PickVisualMedia` / `PickMultipleVisualMedia`, `RequestMultiplePermissions(COARSE/FINE_LOCATION)`.    |
| `PlanMealScreen`          | Discard changes `AlertDialog`, `DatePickerDialog`, Time picker `AlertDialog`.                                                                                                                                                                                                        | None.                                                                                                 |
| `ShoppingListScreen`      | Clear-all confirmation `AlertDialog`, overflow `DropdownMenu`.                                                                                                                                                                                                                       | None.                                                                                                 |
| `SignalsScreen`           | `SignalInfoBottomSheet` (`ModalBottomSheet`), `SignalsSettingsBottomSheet` (`ModalBottomSheet`), `ClearRecordedActionsDialog`.                                                                                                                                                       | None.                                                                                                 |
| `GoalEditorScreen`        | Discard changes `AlertDialog`, Custom end-date `DatePickerDialog`.                                                                                                                                                                                                                   | None.                                                                                                 |
| `MealNotificationsScreen` | Slot time picker `AlertDialog`.                                                                                                                                                                                                                                                      | `RequestPermission(POST_NOTIFICATIONS)`, `openAppNotificationSettings()`, `openExactAlarmSettings()`. |
| `AiSettingsScreen`        | Metered-network download warning `AlertDialog`, Delete-model confirmation `AlertDialog`.                                                                                                                                                                                             | None (model download runs via system `DownloadManager` in background).                                |
| `LocationsSettingsScreen` | `SavedPlaceEditorSheet` (`ModalBottomSheet`), `GeocodingServerDialog` (`AlertDialog`).                                                                                                                                                                                               | `RequestMultiplePermissions(COARSE/FINE_LOCATION)`, `openAppSettings()`.                              |

---

## 9. Back Navigation, Predictive Back & Time-Change Reactivity

### 9.1 Back Press & Predictive Back Contracts

- With `android:enableOnBackInvokedCallback="true"`, `BackHandler` MUST only be `enabled = true` when there is an active local state to intercept; when disabled, Android's native Predictive Back animation handles popping the `NavHost` entry or exiting the app.
- Active `BackHandler` guards:
  - [`LogScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/log/LogScreen.kt): `BackHandler(enabled = fabMenuExpanded)` collapses the expandable FAB menu instead of exiting the app.
  - [`CaptureScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/capture/CaptureScreen.kt): `BackHandler(onBack = onCancel)` cleans up unattached temporary encrypted photos before calling `popBackStack()`.
  - [`EditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt): `BackHandler(enabled = uiState.hasUnsavedChanges)` opens the discard-changes confirmation `AlertDialog`.
  - [`PlanMealScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/plan/PlanMealScreen.kt): `BackHandler(enabled = uiState.hasUnsavedChanges)` opens the discard-changes confirmation `AlertDialog`.
  - [`GoalEditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/goals/GoalEditorScreen.kt): `BackHandler(enabled = uiState.hasUnsavedChanges)` opens the discard-changes confirmation `AlertDialog`.
- Every top app bar back arrow MUST mirror the same guard as the system Back button (e.g., `handleBack` in `EditorScreen`, `PlanMealScreen`, and `GoalEditorScreen`).

### 9.2 Live Time & Time-Zone Propagation

[`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt) hosts a single [`SystemTimeChangedEffect`](../apps/android/app/src/main/java/fyi/morsel/ui/common/SystemTime.kt) that tracks `zoneId` and increments `timeRevision` on `ACTION_TIME_CHANGED`, `ACTION_TIMEZONE_CHANGED`, and `ACTION_DATE_CHANGED`. Both values are passed down to time-sensitive routes (`LogRoute`, `SignalsRoute`, `GoalsRoute`, `ShoppingListRoute`, and `zoneId` to `CaptureRoute`, `EditorRoute`, `PlanMealRoute`, `GoalEditorRoute`) so date boundaries stay consistent across the entire back stack without recreating routes.

---

## 10. Future Evolution

1. **Adaptive multi-pane (Navigation 3 / List-Detail) future seam:** Today's `NavHost` uses full-screen routes centered at `MaxContentWidth` on wide displays (`specs/device-support.md`). Because every screen is already decoupled from `NavController` via `*Destination` wrappers and typed routes, adopting two-pane scenes (e.g., `LogRoute` + `EditorRoute` or `SettingsRoute` + detail pane on expanded tablets/desktops) can be introduced at the `MorselApp` layer without rewriting screen composables or ViewModels.

---

## 11. Verification Requirements

Routing behavior is verified across unit tests, instrumented UI tests, and build-time manifest checks:

| Layer                  | Test / Check                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                | Coverage                                                                                                                        |
| ---------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- |
| **JVM Unit Tests**     | [`ReminderDestinationResolverTest`](../apps/android/app/src/test/java/fyi/morsel/navigation/ReminderDestinationResolverTest.kt)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             | Reminder target resolution (`CaptureRoute` vs `EditorRoute`), planned-meal matching, and `canOpenFrom` non-interruption guards. |
| **Instrumented UI**    | [`MealLoggingUiTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/MealLoggingUiTest.kt), [`PlanMealScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/plan/PlanMealScreenTest.kt), [`ShoppingListScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/shopping/ShoppingListScreenTest.kt), [`GoalsUiTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/goals/GoalsUiTest.kt), [`SignalsScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/signals/SignalsScreenTest.kt), [`StorageRecoveryScreenTest`](../apps/android/app/src/androidTest/java/fyi/morsel/ui/recovery/StorageRecoveryScreenTest.kt) | End-to-end navigation flows, storage-recovery gate, back-stack restoration, undo handoffs, and ATF accessibility checks.        |
| **Security & Privacy** | [`EncryptedStorageAndroidTest`](../apps/android/app/src/androidTest/java/fyi/morsel/data/EncryptedStorageAndroidTest.kt)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    | Verifies storage recovery/reset lifecycle and zero plaintext leakage outside encrypted storage.                                 |
| **Build-Time Guard**   | `verifyReleaseManifestPrivacy` in [`app/build.gradle.kts`](../apps/android/app/build.gradle.kts)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            | Verifies `enableOnBackInvokedCallback="true"`, `supportsRtl="true"`, no orientation locks, and no unexpected exported intents.  |
