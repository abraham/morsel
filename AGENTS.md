# Agent Guidelines for Morsel

See [CONTRIBUTING.md](CONTRIBUTING.md) for full architecture, privacy/security invariants, database migration steps, testing commands, and CI requirements. Follow the file complexity and modularity conventions below when adding features or refactoring existing code.

## File Complexity & Modularity Best Practices

### Size targets and split triggers

- Aim to keep Kotlin source files under **~500–600 lines**. Treat **~800 lines** (or any file mixing multiple independent responsibilities) as a strong signal to decompose before adding new behavior.
- Split along **cohesive responsibility boundaries**, not arbitrary line counts. Avoid creating tiny pass-through files or splitting tightly coupled linear logic.
- When refactoring an existing file, **preserve its public API, constructor, and `factory(...)` signatures**, and keep extracted helpers in the same package with `internal` visibility unless external callers require `public`.

### Decomposition patterns by layer

- **Compose screens & UI components (`ui/<feature>/`)**:
  - Keep `<Feature>Screen.kt` focused on top-level scaffold, navigation/sheet state, and layout composition.
  - Extract multi-section forms, cards, bottom sheets, dialogs, and step pages into sibling files in the same package (e.g., `PlanMealQuickInput.kt` / `PlanMealItemFields.kt` / `PlanMealScheduleSection.kt`, `GoalEditorRuleSections.kt` / `GoalEditorDetailsSections.kt`, `SyncSettingsSections.kt` / `SyncSettingsDialogs.kt`, `SlotBalanceBottomSheet.kt` / `DayBalanceBottomSheet.kt` / `HealthyEatingPlateAboutSheet.kt`, `SignalCardFrame.kt` + thematic signal card files).
- **ViewModels**:
  - Extract public UI state, error, and event models into `<Feature>UiState.kt` (e.g., `EditorUiState.kt`, `PlanMealUiState.kt`, `GoalEditorUiState.kt`).
  - Extract pure state/schedule/rule calculators and multi-step coordinators into dedicated `internal` objects or classes (e.g., `PlanScheduleResolver.kt`, `GoalRuleDefaults.kt`, `EditorLoader.kt`, `EditorPendingPhotoController.kt`, `EditorSaveCoordinator.kt`) so business logic is fast and JVM-testable outside ViewModels.
- **Data, sync & domain orchestrators**:
  - Separate public models/DTOs (`SyncEngineModels.kt`, `SyncRecordPayloads.kt`), index/key builders (`SyncRecordIndexKeys.kt`), and domain-scoped internal collaborators (`SyncEntryProjector.kt`, `SyncPlannedEntryProjector.kt`, `SyncSimpleEntityProjector.kt`, `SyncVaultLifecycleCoordinator.kt`, `SyncEntryRecordMappers.kt`, `SyncGoalAndPlanRecordMappers.kt`) behind the public facade or orchestrator.
- **Static lexicons & lookup tables**:
  - Isolate large static word/phrase tables from classification logic (e.g., `MealBalanceRules.kt` + `MealBalance*Lexicon.kt`) so dictionary updates do not mix with rule changes.
- **Manual dependency injection**:
  - Keep `AppContainer.kt` focused on application-scoped singletons and lifecycle management; wire cohesive subgraphs (like `DatabaseGraphFactory.kt` / `SyncGraph`) in dedicated factories that can be unit-tested with fakes.
- **String resources (`apps/android/app/src/main/res/values/`)**:
  - Add feature-specific copy to domain resource files (`strings_settings.xml`, `strings_ai.xml`, `strings_plan.xml`, `strings_signals.xml`, `strings_goals.xml`, `strings_balance.xml`, `strings_sync.xml`). Reserve `strings.xml` for core app, log/calendar, editor, camera, storage recovery, and shared copy.
- **Tests**:
  - Split large test suites by concern (e.g., `MorselDatabaseMigrationTest.kt` vs. `MorselDatabaseDaoTest.kt`) so failures are quick to locate and run selectively.
  - Pair newly extracted helpers/coordinators with focused JVM unit tests under `apps/android/app/src/test/` and extracted Compose components/sheets with UI + accessibility tests (`composeRule.enableAccessibilityChecks()`) under `apps/android/app/src/androidTest/`.

### When not to split

- Keep linear, chronological definitions together when reading in order matters most (e.g., `MorselDatabaseMigrations.kt`).
- Keep cohesive single-transaction repositories (e.g., `EntryRepository.kt`, `PlannedEntryRepository.kt`) intact unless an independently testable concern emerges.

## Automated enforcement

CI enforces file modularity and layer boundaries via:

- **Detekt (`apps/android/config/detekt.yml`)**: `LargeClass` (max 750 SLOC, excluding `MorselDatabaseMigrations.kt`), `TooManyFunctions` (max 20 per file, 40 per class, 35 per interface, 25 per object, 15 per enum), `NestedBlockDepth` (max depth 5), and `ForbiddenImport` (blocking `fyi.morsel.data.*` from importing `AppContainer`, `DatabaseGraphFactory`, `MorselApplication`, or `fyi.morsel.ui.*`).
- **Gradle `verifyFileModularity` (`apps/android/app/build.gradle.kts`)**: Enforces raw line ceilings across production `.kt` files (900 lines, allowlisting `MorselDatabaseMigrations.kt`), test `.kt` files (1,000 lines), and `values/strings*.xml` files (300 lines).

## Validation checklist

Before finishing a code change or refactor, run the relevant checks from [CONTRIBUTING.md](CONTRIBUTING.md#code-quality-and-ci-checks):

```sh
(cd apps/android && ./gradlew spotlessApply)
npm run format:check
(cd apps/web && npm run check)
(cd apps/android && ./gradlew spotlessCheck detektMain detektTest detektDebugAndroidTest verifyFileModularity lintDebug compileDebugAndroidTestKotlin testDebugUnitTest)
```
