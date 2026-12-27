# Contributing to Morsel

Thanks for helping build Morsel. This guide covers local setup, how the codebase is organized, the privacy and
engineering invariants CI enforces, and how to test and submit changes.

## Prerequisites

- **JDK 21+**
- **Android SDK** (`compileSdk` 37.2, `minSdk` 34)
- **Node.js 26** (for Prettier and Commitlint; version pinned in [`package.json`](package.json))

Install repo tooling once:

```sh
npm ci
(cd apps/web && npm ci)
```

## Running the website locally

The marketing and legal website (`https://morsel.fyi`) lives in [`apps/web/`](apps/web/) and is built with Eleventy (see
[`specs/marketing-website.md`](specs/marketing-website.md)):

```sh
(cd apps/web && npm start)       # live-reloading preview server
(cd apps/web && npm run check)   # production build into _site/ + output/link verification
```

## Running the app locally

Debug builds use the application ID `fyi.morsel.debug`, so they install alongside a release build without touching its
encrypted data.

To boot an Android emulator (or reuse a running one), install the debug APK, launch `MainActivity`, and stream logcat:

```sh
./scripts/run-emulator.sh          # uses the first available AVD, or $MORSEL_AVD
./scripts/run-emulator.sh Pixel_10 # target a specific AVD name
```

Or build and install directly on any connected device/emulator (open `apps/android/` when working in Android Studio, and place machine-local SDK/signing settings in `apps/android/local.properties`):

```sh
(cd apps/android && ./gradlew installDebug)
```

To build the signed production release APK (`fyi.morsel`), run `verifyReleaseManifestPrivacy`, install it onto a
connected physical Android phone via `adb` (preserving existing encrypted data), and launch `MainActivity`:

```sh
./scripts/deploy-release.sh                  # auto-detects the single connected physical phone
./scripts/deploy-release.sh -s <serial>      # target a specific adb serial (or set ANDROID_SERIAL)
./scripts/deploy-release.sh --no-launch      # install without launching
```

## Project architecture

Morsel uses a monorepo layout (see [`specs/monorepo-layout.md`](specs/monorepo-layout.md)) with the Android Gradle
project in [`apps/android/`](apps/android/). The Android app is a single-module project (`:app`, plus `:benchmark` for [performance tests](#performance)) built with Jetpack
Compose, Material 3, Room + SQLCipher, Tink, CameraX, Coil 3, and LiteRT-LM, using manual dependency injection.

```text
apps/android/app/src/main/java/fyi/morsel/
├── MorselApplication.kt       # Process startup, StrictMode (debug), memory trim, MealReminderEntryPoint
├── MainActivity.kt            # Edge-to-edge, recents/autofill hardening, storage recovery gate
├── AppContainer.kt            # Manual DI graph (with resettable DatabaseGraph for storage wipes)
├── AppDependencies.kt         # Grouped dependencies passed into MorselApp and destinations
├── AppStartupCoordinator.kt   # Testable startup orchestration (reminders -> storage check -> cleanup)
├── MorselApp.kt               # Slim NavHost + reminder deep-link trigger
├── navigation/                # Serializable routes, LogHandoffViewModel, ReminderDestinationResolver
├── data/
│   ├── EntryRepository.kt     # Logged entries, items, and photos
│   ├── EntryDraftRepository.kt# Encrypted editor drafts and abandoned-draft sweeping
│   ├── SavedPlaceRepository.kt# Saved places and deduplicated recent locations
│   ├── PlannedEntryRepository.kt # Meal planning, batch scheduling, and check-off logging
│   ├── EntryValidation.kt     # Shared UUID, location, and place field validation/mapping
│   ├── EncryptedStorage.kt    # Fail-closed storage health check and user-confirmed reset
│   ├── db/                    # MorselDatabase, MorselDatabaseMigrations, aggregate DAOs, Room entities
│   ├── crypto/                # Android Keystore KEK wrapping and atomic wrapped key files
│   ├── photo/                 # In-memory EXIF-stripped photo processing, Tink streaming AEAD, Coil loader
│   ├── ai/                    # GemmaEngineSession (shared NPU engine), GemmaPhotoAnalyzer, GemmaMealPlanParser
│   ├── osm/                   # Offline-aware Nominatim geocoding client and parser
│   ├── location/              # One-shot foreground device location provider
│   └── notifications/         # MealReminderStore, Scheduler, Calculator, MealReminderHandler, Receivers
└── ui/
    ├── common/                # DateTimeFormatting, IncognitoTextInput, SystemBars, SystemTime, Layout
    ├── theme/                 # Material 3 color scheme, typography, theme
    ├── log/                   # LogDestination, LogScreen, LogViewModel, CalendarProjector, Day/Week/Month views
    ├── editor/                # EditorDestination, EditorScreen, EditorViewModel, DraftController, PhotoAnalysisCoordinator
    ├── capture/               # CaptureDestination, CaptureScreen, CaptureViewModel
    ├── plan/                  # PlanMealDestination, PlanMealScreen, PlanMealViewModel
    ├── location/              # LocationPickerSheet, LocationPickerViewModel
    ├── settings/              # Settings*, MealNotifications*, AiSettings* destinations, screens, ViewModels
    └── recovery/              # StorageRecoveryScreen
```

### Architectural conventions

- **Keep `MorselApp` thin.** Register new destinations in [`navigation/MorselRoutes.kt`](apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt) and add a per-feature `<Feature>Destination.kt` composable under `ui/<feature>/` that takes `AppDependencies` and handles ViewModel creation and event collection.
- **Keep screens stateless.** Screens take immutable UI state plus a grouped `@Immutable` `*Callbacks` holder (like `LogCallbacks`, `EditorCallbacks`, `PlanMealCallbacks`) rather than long lists of individual lambdas. Add new immutable UI/domain models to [`apps/android/app/compose-stability.conf`](apps/android/app/compose-stability.conf) when Compose cannot infer stability automatically.
- **Standardize ViewModel factories.** Expose `companion object { fun factory(...): ViewModelProvider.Factory = viewModelFactory { initializer { ... } } }` on ViewModels. Extract pure state calculators (like `CalendarProjector` or `PlannedEntryScheduleCalculator`) and complex collaborators (like `EditorDraftController` and `EditorPhotoAnalysisCoordinator`) so logic stays small and JVM-testable.
- **Respect dependency boundaries.** Data packages must not import app-level DI classes (`MorselApplication`, `AppContainer`). For Android entry points such as `BroadcastReceiver`s, depend on a narrow entry-point interface (see [`MealReminderEntryPoint`](apps/android/app/src/main/java/fyi/morsel/data/notifications/MealReminderHandler.kt)) and put orchestration in a plain Kotlin handler class.
- **Keep data sources main-safe.** Repositories and stores own their I/O dispatchers (Room DAOs and transactions already run off the main thread; SharedPreferences and file stores switch to an injected `ioDispatcher`). ViewModels and composables should not wrap repository calls in `withContext(Dispatchers.IO)`.
- **Inject `Clock` and `ZoneId`.** Never read `Instant.now()` or `LocalDate.now()` directly in logic that needs deterministic tests.
- **Use locale-aware date/time formatting.** Always format dates and times through [`DateTimeFormatting`](apps/android/app/src/main/java/fyi/morsel/ui/common/DateTimeFormatting.kt); hard-coded `DateTimeFormatter.ofPattern` and `SimpleDateFormat` calls are blocked by Detekt.
- **Keep DB-scoped dependencies resettable.** Any new DAO or repository backed by `MorselDatabase` must be wired inside [`DatabaseGraphFactory.kt`](apps/android/app/src/main/java/fyi/morsel/DatabaseGraphFactory.kt) (`DatabaseGraph`) so a user-confirmed storage wipe closes and recreates it cleanly.
- **Keep files focused and modular.** Aim to keep Kotlin files under ~500–600 lines by separating Compose sections/sheets/dialogs, ViewModel `*UiState.kt` models and pure calculators/coordinators, domain-grouped mappers/projectors, and `values/strings_<feature>.xml` resource files. See [`AGENTS.md`](AGENTS.md) for detailed file-complexity conventions.

## Privacy and security invariants

Morsel is privacy-first by design (see [`specs/on-device-encryption.md`](specs/on-device-encryption.md) and [`specs/item-logging.md`](specs/item-logging.md)):

- **Encrypted database:** Room SQLite is encrypted with SQLCipher (`net.zetetic:sqlcipher-android`) using a random 256-bit raw key wrapped by a versioned Android Keystore AES-256-GCM key (StrongBox when available, usable only while the device is unlocked) stored in `noBackupFilesDir`. Every connection enables `secure_delete`, in-memory temp storage, `TRUNCATE` journal mode, and SQLCipher memory zeroing.
- **In-memory encrypted photos & AI buffers:** Photos and thumbnails are processed strictly in memory (downscaled and stripped of EXIF/GPS metadata), encrypted with Tink streaming AEAD (`AES256_GCM_HKDF_4KB`, bound to file name and role) into app-private storage with a Keystore-wrapped photo keyset in `noBackupFilesDir`, and decoded into Coil's memory cache only (disk cache disabled, cleared on `TRIM_MEMORY_UI_HIDDEN`). On-device AI image buffers must be zeroed in `finally` blocks immediately after inference.
- **No plaintext in IPC bundles:** Never place meal descriptions, locations, timestamps, or entry models into `SavedStateHandle` or navigation arguments. Keep unsaved editor content in encrypted drafts (`EntryDraftRepository`) and cross-screen undo handoffs in memory (`LogHandoffViewModel`).
- **Fail-closed recovery:** Missing or damaged keys must never silently regenerate keys or wipe data; `EncryptedStorage` fails closed into `StorageRecoveryScreen` and resets only after explicit user confirmation.
- **Permissions, backups, and network policy:** `CAMERA` and foreground location are optional runtime permissions requested only when used; background location and external storage permissions are forbidden. `INTERNET` is used only for user-initiated HTTPS OpenStreetMap lookups (no response cache or cookies, blockable via offline-only mode) and opt-in on-device AI model downloads. Cloud backup and device transfer are disabled (`allowBackup="false"`, all domains excluded). `(cd apps/android && ./gradlew verifyReleaseManifestPrivacy)` audits the merged release manifest, `data_extraction_rules.xml`, and `network_security_config.xml`, and release builds strip all `android.util.Log` calls via [`apps/android/app/proguard-rules.pro`](apps/android/app/proguard-rules.pro).
- **StrictMode in debug builds:** `MorselApplication` crashes debug builds on main-thread disk I/O originating in `fyi.morsel.*`, catching regressions before release.
- **Text input & recents hardening:** Wrap meal/place text inputs in [`IncognitoTextInput`](apps/android/app/src/main/java/fyi/morsel/ui/common/IncognitoTextInput.kt) to opt out of personalized keyboard learning; `MainActivity` disables Recents screenshots and autofill.

## Database migrations

When modifying Room entities or adding tables:

1. Increment the `version` in [`MorselDatabase.kt`](apps/android/app/src/main/java/fyi/morsel/data/db/MorselDatabase.kt).
2. Add a `Migration` to [`MorselDatabaseMigrations.kt`](apps/android/app/src/main/java/fyi/morsel/data/db/MorselDatabaseMigrations.kt) and include it in `MorselDatabaseMigrations.ALL`.
3. Commit the newly exported schema JSON under `apps/android/app/schemas/fyi.morsel.data.db.MorselDatabase/`.
4. Add a migration verification test using `MigrationTestHelper` in [`MorselDatabaseMigrationTest.kt`](apps/android/app/src/androidTest/java/fyi/morsel/data/db/MorselDatabaseMigrationTest.kt).

## Testing

Prefer fast JVM unit tests under `apps/android/app/src/test/` using the existing in-memory fakes ([`ItemTestDoubles.kt`](apps/android/app/src/test/java/fyi/morsel/data/ItemTestDoubles.kt), `MutableClock`, `MainDispatcherRule`) over mocks. Add instrumented tests under `apps/android/app/src/androidTest/` for Room/SQLCipher, Keystore/Tink crypto, CameraX/photo processing, and end-to-end Compose UI flows.

Compose UI tests enable Google's Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`), so interactive elements must maintain proper touch targets, content descriptions, and contrast.

```sh
# Fast JVM unit tests (all)
(cd apps/android && ./gradlew testDebugUnitTest)

# Focused JVM unit test class
(cd apps/android && ./gradlew testDebugUnitTest --tests "fyi.morsel.ui.editor.EditorViewModelTest")

# Compile instrumented tests without a device
(cd apps/android && ./gradlew compileDebugAndroidTestKotlin)

# Run instrumented tests on a connected device or emulator
(cd apps/android && ./gradlew connectedDebugAndroidTest)

# Regenerate light and dark marketing-site feature screenshots (requires an Android emulator/device and cwebp)
./scripts/capture-marketing-screenshots.sh

# Run shared Cucumber UI feature tests (from repo-root features/)
(cd apps/android && ./gradlew connectedDebugAndroidTest -PcucumberTests=true)
```

## Performance

[`apps/android/benchmark/`](apps/android/benchmark/) measures cold start, scrolling, and zoom changes on the Log screen with
[Macrobenchmark](https://developer.android.com/topic/performance/benchmarking/macrobenchmark-overview), and generates the
[Baseline Profile](https://developer.android.com/topic/performance/baselineprofiles/overview) that ships with release
builds. Both fill the log with the same three years of synthetic meals. That code is in
[`apps/android/app/src/benchmark/`](apps/android/app/src/benchmark/) and only part of the benchmark builds, which install as
`fyi.morsel.benchmark` next to a release build without touching its data.

```sh
# Measure on a connected phone; set ANDROID_SERIAL if there are several devices
(cd apps/android && ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest)

# Only one benchmark
(cd apps/android && ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=fyi.morsel.benchmark.LogBenchmark#flingDays)

# Try the benchmarks on an emulator
(cd apps/android && ./gradlew :benchmark:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR)

# Regenerate the Baseline Profile (an emulator is fine), then commit apps/android/app/src/release/generated/
(cd apps/android && ./gradlew :app:generateReleaseBaselineProfile)
```

- **Compare on the same device, before and after a change.** Run each version more than once. Emulator numbers can show that
  one version does less work than another, but not how fast or smooth Morsel is on a phone. Use a mid-range phone for that.
- **`timeToFullDisplayMs`** is when meals are visible. `timeToInitialDisplayMs` is only the loading screen.
- **`frameOverrunMs`** is how late a frame was; negative values are in time. **`cpuWorkersMs`** is background work, such as
  projecting the log, which frame times don't show.
- **Regenerate the profile** after larger changes to startup or the Log screen.

## Code quality and CI checks

Run the same checks that [`.github/workflows/ci.yml`](.github/workflows/ci.yml) enforces before opening a pull request:

```sh
# Format Kotlin and non-Kotlin files
(cd apps/android && ./gradlew spotlessApply)
npm run format

# Verify formatting, website build, Detekt static analysis, file modularity limits, Android Lint (warnings are errors), unit tests, and privacy audit
npm run format:check
(cd apps/web && npm run check)
(cd apps/android && ./gradlew spotlessCheck detektMain detektTest detektDebugAndroidTest verifyFileModularity lintDebug testDebugUnitTest verifyReleaseManifestPrivacy)

# Verify release build (R8 minification + resource shrinking)
(cd apps/android && ./gradlew assembleRelease)
```

[`apps/android/config/detekt.yml`](apps/android/config/detekt.yml) enforces targeted correctness rules (preventing swallowed `CancellationException`, catching `Throwable`, and non-locale-aware date patterns) as well as file complexity and layer-isolation rules (`LargeClass`, `TooManyFunctions`, `NestedBlockDepth`, and `ForbiddenImport`), alongside the `verifyFileModularity` Gradle task for file line ceilings.

If you modify `.github/workflows/`, update and verify the Actions lockfile:

```sh
gh actions-lock --verify
```

## Commits and pull requests

Commits and pull request titles must follow [Conventional Commits](https://www.conventionalcommits.org) (`feat:`, `fix:`, `refactor:`, `test:`, `docs:`, `chore:`, `ci:`), validated in CI by `commitlint` using [`commitlint.config.mjs`](commitlint.config.mjs).

```sh
echo "refactor: split entry drafts into dedicated repository" | npm run --silent commitlint
```

Keep pull requests focused on one logical change, include tests for new or changed behavior, and make sure all CI checks pass.
