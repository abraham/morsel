# Cucumber UI Feature Testing Specification

## 1. Purpose, Scope, and Principles

This specification defines a **small, high-signal, platform-agnostic Cucumber (Gherkin) feature test suite** for **Morsel**. Shared `.feature` files live at the repository root (`features/`) and express product-level user journeys—never platform internals—so any client app (starting with `apps/android/`, and any future platforms) can execute the exact same behavior specs with its own UI step definitions.

Cucumber tests complement—and MUST NOT duplicate—fast unit tests and focused component/screen UI tests.

The key words **MUST**, **MUST NOT**, **SHOULD**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Strictly limited suite size:** Maintain a **hard cap of 8 `.feature` files** (starting with **6**), with **1–3 scenarios per file**. Only major end-to-end user features warrant a feature file; edge cases, validation details, and regressions belong in unit or component tests.
2. **Platform-agnostic, user-centric Gherkin:** `.feature` files MUST describe product behavior and visible outcomes (`When I log food "Oatmeal with berries" for Breakfast`), never platform-specific UI chrome, OS concepts, navigation routes, widget IDs, or storage engines (no mentions of Android, Compose, bottom sheets, floating toolbars, or Room).
3. **Single source of truth at repo root:** `.feature` files live in root `features/` and are consumed by each client app at build/test time without committing copies inside `apps/<app>/`.
4. **Deterministic & 100% offline:** Client harnesses run scenarios against fresh in-memory storage, fixed clock/time zone, and offline/no-camera test doubles—zero network traffic, zero flakiness, and zero mutation of device storage.
5. **Accessibility enforced on every scenario:** Client UI harnesses MUST enable platform accessibility checks (e.g., `composeRule.enableAccessibilityChecks()` on Android) during every scenario.
6. **Zero release footprint:** Cucumber dependencies and step definitions live strictly in test source sets and MUST NOT ship in production builds.

---

## 2. Shared Feature Suite Budget (6 Initial Features, Max 8)

All `.feature` files live under `features/` at the repository root and each covers one major end-to-end product journey:

| #   | Feature File                                  | Major Feature Covered               | Scenarios (1–2 each)                                                                                                                      |
| --- | --------------------------------------------- | ----------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------- |
| 1   | `features/food_logging.feature`               | Food & drink logging + Log timeline | Log food with a meal slot, edit it, delete & undo; log a drink and filter the log (`Food` / `Drinks` / `All`).                            |
| 2   | `features/meals_library.feature`              | Meals view, naming & favoriting     | View frequency-ranked logged foods in Meals, favorite & name a meal, then pick it while logging and verify its full description is saved. |
| 3   | `features/meal_planning_and_shopping.feature` | Meal planning, check-off & Shopping | Plan a meal, verify generated items in Shopping and check one off, then check off the planned meal into the log.                          |
| 4   | `features/plan_next_week.feature`             | Weekly meal planning                | Open weekly planning, edit a slot using a saved/recent suggestion, save the week plan, and verify planned meals appear in the log.        |
| 5   | `features/goals_and_signals.feature`          | SMART Goals & Signals               | Create and pin a goal in Settings → Goals, verify it appears on Home, and open Signals to confirm logged entries render summary cards.    |
| 6   | `features/onboarding.feature`                 | First-time onboarding               | Fresh launch opens onboarding, completes or skips into the log, and does not reappear on subsequent launches.                             |

### Explicit Non-Goals (Out of Scope for Cucumber)

- Low-level encryption, key management, and database schema migrations.
- Parser lexicons, meal-balance rule permutations, and autocomplete scoring edge cases.
- Hardware-dependent camera capture, local AI model downloads, and remote sync transport.

---

## 3. Repository Layout & Client Binding

### 3.1 Cross-Platform Feature Directory & Android Binding

```text
morsel/
├── features/                                        # Platform-agnostic Gherkin specs (single source of truth)
│   ├── food_logging.feature
│   ├── meals_library.feature
│   ├── meal_planning_and_shopping.feature
│   ├── plan_next_week.feature
│   ├── goals_and_signals.feature
│   └── onboarding.feature
└── apps/android/app/src/androidTest/java/fyi/morsel/ui/cucumber/
    ├── MorselCucumberOptions.kt                     # @CucumberOptions(features = ["features"], glue = ["fyi.morsel.ui.cucumber"])
    ├── CucumberComposeHarness.kt                    # @WithJunitRule ComposeTestRule + per-scenario in-memory AppDependencies
    ├── NavigationSteps.kt                           # App-level navigation step bindings
    ├── LoggingSteps.kt                              # Log timeline, Editor, delete/undo, and filter bindings
    ├── MealsSteps.kt                                # Meals, star/favorite, naming, and quick-pick bindings
    ├── PlanningSteps.kt                             # Plan meal, weekly planning, and Shopping list bindings
    └── GoalsAndOnboardingSteps.kt                   # Onboarding, Goals, and Signals bindings
```

### 3.2 Mounting Root `features/` in `apps/android/`

- Just as [`apps/android/app/build.gradle.kts`](../apps/android/app/build.gradle.kts) syncs root [`PRIVACY.md`](../PRIVACY.md) and [`TERMS.md`](../TERMS.md) into APK assets without duplicating them, `apps/android/` MUST sync or mount `../../features` into the `debugAndroidTest` generated assets directory (`features/*.feature`) at build time.
- `.feature` files MUST NOT be duplicated inside `apps/android/`.

### 3.3 Android Dependencies, Runner & Scenario Isolation

- Add pinned `io.cucumber:cucumber-android` and `io.cucumber:cucumber-picocontainer` entries in [`libs.versions.toml`](../apps/android/gradle/libs.versions.toml) under `androidTestImplementation`.
- Keep `androidx.test.runner.AndroidJUnitRunner` as the default `testInstrumentationRunner` so existing `connectedDebugAndroidTest` runs behave identically.
- Opt into `io.cucumber.android.runner.CucumberAndroidJUnitRunner` via a Gradle property (`-PcucumberTests=true`), with optional tag filtering (`-PcucumberTags="@smoke"`).
- `CucumberComposeHarness` exposes a `@WithJunitRule` `ComposeTestRule`:
  - **`@Before`:** Create a fresh in-memory [`MorselDatabase`](../apps/android/app/src/main/java/fyi/morsel/data/db/MorselDatabase.kt), fixed `Clock` and `ZoneOffset.UTC`, fresh in-memory preference stores, and [`AppDependencies`](../apps/android/app/src/main/java/fyi/morsel/AppDependencies.kt) (`hasCamera = false`, `photoStore = null`, `geocodingClient = null`), enable `composeRule.enableAccessibilityChecks()`, and mount `MorselTheme(dynamicColor = false) { MorselApp(...) }` (deferring mount until `Given` steps finish when pre-seeding data or onboarding state).
  - **`@After`:** Close the in-memory database so zero state leaks between scenarios.

---

## 4. Authoring & Maintenance Guardrails

- **Concise, portable Gherkin:** Keep each scenario under ~10 steps (`Given` / `When` / `Then`), avoid `Scenario Outline` data tables, and keep wording free of platform jargon so future clients can implement the same steps cleanly.
- **Accessibility-first selectors:** Client step definitions MUST locate UI elements via visible text, accessibility labels (`contentDescription`), or semantic roles rather than brittle test tags.
- **Reusable step vocabulary:** Share common domain steps (such as switching primary sections or opening Settings) across features instead of repeating low-level interaction steps.
- **Code quality invariants:** All Android glue code under `ui/cucumber/` MUST pass Spotless, `detektDebugAndroidTest`, `lintDebug`, and `verifyFileModularity` (keep each step file under ~250 lines).

---

## 5. Running & Verification

- **PR compilation check (CI, no emulator required):** `(cd apps/android && ./gradlew compileDebugAndroidTestKotlin)` compiles all step definitions and harness code on every pull request.
- **Running the Cucumber feature suite on Android (emulator or device):**

```sh
# Run all shared Cucumber feature files against apps/android
(cd apps/android && ./gradlew connectedDebugAndroidTest -PcucumberTests=true)

# Run a single tagged feature or smoke subset
(cd apps/android && ./gradlew connectedDebugAndroidTest -PcucumberTests=true -PcucumberTags="@meals")
```

- **Failure diagnostics:** Retain `androidx.compose.ui.test.failure.isScreenshotCaptureEnabled=true` and `isUiHierarchyCaptureEnabled=true` so failing scenarios capture screenshots and semantics dumps automatically.
