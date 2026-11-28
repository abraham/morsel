# Device Support Specification

## 1. Purpose, Scope, and Principles

This specification defines the supported Android versions, hardware architectures, form factors, optional capabilities, degradation rules, and verification matrix for **Morsel** (`fyi.morsel`).

It aligns with and preserves every encryption, privacy, offline-first, UI, calendar, notification, and on-device AI invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`home-calendar-view.md`](./home-calendar-view.md), [`meal-notifications.md`](./meal-notifications.md), [`on-device-ai.md`](./on-device-ai.md), [`ui-style.md`](./ui-style.md), [`signals.md`](./signals.md), [`shopping-list.md`](./shopping-list.md), [`goals.md`](./goals.md), and [`food-autocomplete.md`](./food-autocomplete.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Every Android 14+ device runs 100% of core Morsel:** Encrypted food & drink logging, Day/Week/Month calendar views, meal planning, shopping list, Signals, SMART Goals, and offline food autocomplete MUST work identically on every supported device without requiring a camera, GPS, network access, Google Play Services, or an NPU.
2. **Zero Google Play Services (GMS) dependency:** Morsel MUST rely exclusively on standard Android platform APIs (`LocationManager`, `AlarmManager`, `DownloadManager`, Android Keystore, CameraX, Jetpack Compose) and open-source libraries (SQLCipher, Tink, Coil, OpenStreetMap). Morsel MUST function identically on stock Android, OEM skins, and de-Googled / AOSP distributions (e.g., GrapheneOS, CalyxOS, LineageOS).
3. **Fail-closed security, fail-open optional hardware:** Missing or invalidated encryption keys MUST fail closed into [`StorageRecoveryScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/recovery/StorageRecoveryScreen.kt) without silent data loss. Missing or denied optional hardware (camera, GPS, notifications, exact alarms, network, NPU) MUST degrade gracefully with zero crashes or blocked core workflows.
4. **Adaptive & resizable everywhere:** Morsel MUST never lock screen orientation or disable multi-window resizability, supporting compact phones, large phones, foldables, tablets, split-screen, and freeform desktop windows seamlessly.

---

## 2. Operating System & Platform Compatibility

| Setting                 | Current Target | Notes                                                                                                                                                                                                                                                                                                                                                          |
| ----------------------- | -------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `minSdk`                | **34**         | Android 14 — guarantees `setRecentsScreenshotEnabled(false)`, `Build.SOC_MODEL`, Dynamic Color, and modern Photo Picker / Keystore APIs.                                                                                                                                                                                                                       |
| `targetSdk`             | **37**         | Android 17 — full edge-to-edge enforcement, large-screen resizability, and 16 KB page alignment.                                                                                                                                                                                                                                                               |
| `compileSdk`            | **37.2**       | Latest stable SDK matching `targetSdk`.                                                                                                                                                                                                                                                                                                                        |
| Predictive Back         | Enabled        | `android:enableOnBackInvokedCallback="true"` in [`AndroidManifest.xml`](../apps/android/app/src/main/AndroidManifest.xml).                                                                                                                                                                                                                                     |
| Right-to-Left (RTL)     | Enabled        | `android:supportsRtl="true"`; all layouts use `start`/`end` padding and auto-mirrored icons.                                                                                                                                                                                                                                                                   |
| System Locale & Clock   | Dynamic        | Follows `LocalLocale.current.platformLocale`, `WeekFields.of(locale).firstDayOfWeek`, and `DateFormat.is24HourFormat`.                                                                                                                                                                                                                                         |
| Time / Timezone Changes | Live-reactive  | [`SystemTimeChangedEffect`](../apps/android/app/src/main/java/fyi/morsel/ui/common/SystemTime.kt) and [`MealReminderRescheduleReceiver`](../apps/android/app/src/main/java/fyi/morsel/data/notifications/MealReminderRescheduleReceiver.kt) refresh date windows and reminders on `TIME_SET`, `TIMEZONE_CHANGED`, `BOOT_COMPLETED`, and `MY_PACKAGE_REPLACED`. |

### Privacy & OS Security Surfaces

- **Recents privacy:** [`MainActivity`](../apps/android/app/src/main/java/fyi/morsel/MainActivity.kt) MUST call `setRecentsScreenshotEnabled(false)` so encrypted meal photos and notes never appear in unencrypted system recents thumbnails.
- **Autofill & keyboard isolation:** `MainActivity` MUST set `IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS`, and every free-text field MUST use [`IncognitoTextInput`](../apps/android/app/src/main/java/fyi/morsel/ui/common/IncognitoTextInput.kt) (`IME_FLAG_NO_PERSONALIZED_LEARNING`).
- **Cloud & D2D backup exclusion:** `android:allowBackup="false"` and [`data_extraction_rules.xml`](../apps/android/app/src/main/res/xml/data_extraction_rules.xml) exclude all app databases, keys, and photos from Android Auto Backup and device-to-device transfer across every OEM.
- **No persistent background services:** Morsel MUST NOT register foreground services, background location listeners, or aggressive wake locks. Meal reminders rely solely on `AlarmManager`, and optional multi-GB AI downloads delegate cleanly to system `DownloadManager` so OEM battery managers (Samsung, Xiaomi, OnePlus, Pixel) do not kill or throttle core functionality.

---

## 3. CPU Architecture (ABI), Memory & Storage Tiers

### 3.1 Supported ABIs & Native Packaging

| ABI                   | Tier                          | Support Level                                                                                                                                        |
| --------------------- | ----------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| `arm64-v8a`           | **Primary (Release)**         | Full support for all core features, SQLCipher, Tink, CameraX, and optional LiteRT-LM NPU acceleration.                                               |
| `x86_64`              | **Dev / Emulator / ChromeOS** | Full support for all core features (SQLCipher, Tink, Compose, Room); on-device Gemma NPU cleanly reports `Unsupported(EMULATOR_OR_ABI_UNSUPPORTED)`. |
| `armeabi-v7a` / `x86` | **Unsupported**               | 32-bit ABIs are out of scope for Android 14+ production builds.                                                                                      |

- **16 KB page-size alignment (Android 15+):** All packaged native shared libraries (`libsqlcipher.so`, LiteRT-LM runtime, and vendor NPU dispatch libraries) MUST remain compatible with 16 KB memory page-size devices (e.g., Android 15+/16+/17+ flagship hardware and emulators).
- **Native library extraction:** `packaging.jniLibs.useLegacyPackaging = true` in [`app/build.gradle.kts`](../apps/android/app/build.gradle.kts) is currently REQUIRED so LiteRT's `Backend.NPU` can discover `libLiteRtDispatch_*.so` on disk inside `applicationInfo.nativeLibraryDir`.

### 3.2 Hardware Resource Tiers

| Tier                            | Minimum RAM                                                                                           | Free Storage                    | Capabilities                                                                                                                                                  |
| ------------------------------- | ----------------------------------------------------------------------------------------------------- | ------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Tier 1 — Core Morsel**        | `>= 2 GB` total RAM                                                                                   | `>= 150 MB` (+ photos)          | Complete offline app: encrypted DB & photos, calendar, planner, shopping list, Signals, SMART Goals, offline food autocomplete, Tier 1 deterministic parsers. |
| **Tier 2 — On-Device Gemma AI** | `>= 8 GB` advertised RAM (`>= 7,000,000,000` bytes reported by `ActivityManager.MemoryInfo.totalMem`) | `>= 4 GB` free internal storage | Everything in Tier 1 + opt-in local Gemma 4 E2B photo description, meal-plan parsing, shopping-list decomposition, and SMART goal parsing.                    |

---

## 4. Hardware Capabilities & Graceful Degradation Matrix

Every optional hardware capability MUST be declared `android:required="false"` in [`AndroidManifest.xml`](../apps/android/app/src/main/AndroidManifest.xml) so Play Store / F-Droid / sideload installers never exclude capable devices (such as Wi-Fi tablets without GPS or rear cameras).

| Capability             | Manifest Declaration                                                              | Runtime Check / Mechanism                                                                                                       | Behavior When Unavailable or Denied                                                                                                                                                        |
| ---------------------- | --------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| **Camera**             | `android.hardware.camera` (`required="false"`)                                    | CameraX availability + `CAMERA` runtime permission                                                                              | Tapping **Log food** still works via text-first `EditorScreen` and Android's permissionless System Photo Picker; camera buttons hide or prompt cleanly without crashing.                   |
| **GPS / Location**     | `location`, `location.gps`, `location.network` (`required="false"`)               | `LocationManager` + foreground `ACCESS_COARSE_LOCATION` / `ACCESS_FINE_LOCATION`                                                | Manual place entry, saved places, and offline OSM search (when online) continue working; `DeviceLocationProvider` returns `PermissionDenied` / `LocationDisabled` / `Unavailable` cleanly. |
| **StrongBox Keystore** | N/A (Android Keystore)                                                            | [`AndroidKeystoreKeyEncryptionKeys`](../apps/android/app/src/main/java/fyi/morsel/data/crypto/KeyEncryptionKeys.kt)             | Tries StrongBox hardware security module first; catches `ProviderException` / `StrongBoxUnavailableException` and transparently falls back to TEE-backed Android Keystore.                 |
| **Notifications**      | `POST_NOTIFICATIONS`                                                              | `NotificationManagerCompat.areNotificationsEnabled()`                                                                           | App remains 100% usable; Settings surfaces a clear `"Blocked in system settings"` hint only when reminders are enabled.                                                                    |
| **Exact Alarms**       | `SCHEDULE_EXACT_ALARM` (`USE_EXACT_ALARM` forbidden)                              | `AlarmManager.canScheduleExactAlarms()`                                                                                         | Automatically falls back to inexact `setAndAllowWhileIdle` alarms so meal reminders still fire reliably without special-access approval.                                                   |
| **Network**            | `INTERNET`, `ACCESS_NETWORK_STATE` (HTTPS-only via `network_security_config.xml`) | User-triggered requests only (OSM search, opt-in Gemma model download)                                                          | 100% of core journaling, calendar, planner, shopping list, Signals, Goals, and autocomplete work completely offline with zero spinners or error banners.                                   |
| **On-Device NPU**      | `libvndksupport.so`, `libOpenCL.so` (`required="false"`)                          | [`DefaultNpuCapabilityDetector`](../apps/android/app/src/main/java/fyi/morsel/data/ai/NpuCapabilityDetector.kt) off main thread | Hides AI CTAs across Capture, Editor, Plan Meal, Shopping List, and Goal Editor; `AiSettingsScreen` shows clear unsupported status; all Tier 1 deterministic engines work natively.        |
| **Haptics**            | None required                                                                     | Compose `LocalHapticFeedback`                                                                                                   | Silent no-op on devices without vibration motors or when system touch feedback is disabled.                                                                                                |

---

## 5. On-Device AI / NPU Device Support Matrix

On-device Gemma 4 E2B execution is strictly gated by [`DefaultNpuCapabilityDetector`](../apps/android/app/src/main/java/fyi/morsel/data/ai/NpuCapabilityDetector.kt) (running off the main thread on `Dispatchers.IO` for `StrictMode` compliance). A device MUST pass all five checks to report `NpuCapability.Supported`:

1. Not an emulator (`isEmulator == false`) and supports `arm64-v8a`.
2. `Build.SOC_MODEL` matches a pinned `SupportedNpuProfile` prefix (accepting SKU/binning suffixes `-`, `_`, or space, e.g., `SM8750-AB`, while rejecting unrelated prefixes).
3. `Build.VERSION.SDK_INT >= profile.minSdkInt`.
4. `ActivityManager.MemoryInfo.totalMem >= 7_000_000_000L` (8 GB+ class devices).
5. Matching vendor LiteRT NPU dispatch shared library is present in `applicationInfo.nativeLibraryDir`.

### Supported NPU Profiles

| Vendor              | SoC Prefix  | Device Family                    | Min Android Version | Artifact ID                       |
| ------------------- | ----------- | -------------------------------- | ------------------- | --------------------------------- |
| Google Tensor       | `Tensor G5` | Pixel 10 series                  | Android 16 (API 36) | `gemma-4-e2b-it-google-tensor-g5` |
| Google Tensor       | `Tensor G6` | Pixel 11 series                  | Android 16 (API 36) | `gemma-4-e2b-it-google-tensor-g6` |
| Qualcomm Hexagon    | `SM8650`    | Snapdragon 8 Gen 3 devices       | Android 14 (API 34) | `gemma-4-e2b-it-qualcomm-sm8650`  |
| Qualcomm Hexagon    | `SM8750`    | Snapdragon 8 Elite devices       | Android 14 (API 34) | `gemma-4-e2b-it-qualcomm-sm8750`  |
| Qualcomm Hexagon    | `SM8850`    | Snapdragon 8 Elite Gen 5 devices | Android 14 (API 34) | `gemma-4-e2b-it-qualcomm-sm8850`  |
| MediaTek NeuroPilot | `MT6991`    | Dimensity 9400 devices           | Android 15 (API 35) | `gemma-4-e2b-it-mediatek-mt6991`  |
| MediaTek NeuroPilot | `MT6993`    | Dimensity 9500 devices           | Android 16 (API 36) | `gemma-4-e2b-it-mediatek-mt6993`  |

All other devices report a typed `UnsupportedReason` (`EMULATOR_OR_ABI_UNSUPPORTED`, `UNSUPPORTED_SOC`, `INSUFFICIENT_RAM`, `MISSING_NPU_RUNTIME`) and MUST never attempt CPU/GPU fallback inference for Gemma 4 E2B.

---

## 6. Form Factors, Window Sizes & Configuration Continuity

### 6.1 Supported Form Factors

| Form Factor                        | Window Width Class                | Layout & Adaptation Contract                                                                                                                                                                               |
| ---------------------------------- | --------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **Compact phones**                 | `< 600.dp` (down to `320×640.dp`) | Single-column layout, `16.dp` horizontal margins, scrollable empty states/forms, `<= 3` top-bar icons, zero clipped touch targets behind bottom floating chrome or IME.                                    |
| **Standard & large phones**        | `360–480.dp`                      | Full edge-to-edge layout respecting display cutouts/punch-holes, aligned `MorselFloatingToolbar` + `FloatingActionButtonMenu` (`48.dp` shared bottom centerline).                                          |
| **Foldables (cover & unfolded)**   | `320.dp` ↔ `600–840.dp`           | Seamless live continuity when folding, unfolding, or rotating; zero forced orientation locks; scrollable content preserves scroll position and active drafts.                                              |
| **Tablets & Landscape**            | `>= 600.dp` (Medium / Expanded)   | Content columns center cleanly within `MaxContentWidth = 600.dp` ([`Layout.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/common/Layout.kt)) while keeping the outer viewport full-bleed scrollable. |
| **Split-Screen & Desktop Windows** | Arbitrary resizable windows       | Fully resizable (`resizeableActivity` left at Android default `true`); responds dynamically to window size changes, IME insets, and external keyboard/mouse input.                                         |

### 6.2 Explicitly Out of Scope (v1)

- **Wear OS** watches (no Wear module or tile/widget surface in v1).
- **Android TV / Leanback** (10-foot D-pad living-room UI).
- **Android Auto / Automotive OS** (in-car projection or parked car apps).
- **Android XR** headsets and display glasses.

### 6.3 State Preservation Across Configuration Changes

Rotation, fold/unfold, split-screen resize, theme change, font-scale change, and locale/timezone changes MUST NOT lose user data or reset in-progress workflows:

- **ViewModels & encrypted drafts:** Active edits in `EditorScreen` persist into SQLCipher `entry_drafts` (storing only opaque `draftId` in `SavedStateHandle`, never plaintext); ViewModels preserve UI state across configuration changes.
- **Calendar continuity:** `LogViewModel` preserves `zoomLevel`, `anchorDate`, and `selectedFilter` across rotation and resize.
- **CameraX continuity:** `CaptureScreen` cleanly rebinds CameraX lifecycle and preview aspect ratio across rotation and foldable posture changes.
- **Async survival:** Storage recovery/reset runs on `AppContainer.applicationScope` so rotating mid-reset never cancels cleanup; model downloads run in system `DownloadManager`.

---

## 7. Input Methods & Assistive Technology Support

1. **Touch & Gestures:** All primary flows work one-handed via touch. Every gesture-driven interaction MUST have a non-gesture alternative (e.g., pinch-to-zoom ↔ TopAppBar Zoom menu; swipe-to-delete ↔ TalkBack `CustomAccessibilityAction` & editor Delete button).
2. **External Keyboard & Pointer (Tablets / Foldables / ChromeOS / Desktop Windowing):**
   - Full `Tab` / `Shift+Tab` focus traversal and `Enter` / `ImeAction.Done` submission on Quick Input, manual shopping add, and search fields.
   - Mouse/trackpad click and scroll-wheel support across all `LazyColumn` and `verticalScroll` containers; hover states inherited from Material 3 interactive components.
   - `IncognitoTextInput` privacy flags MUST remain active regardless of whether input comes from a soft IME or hardware keyboard.
3. **Assistive Technologies & User Overrides:**
   - **TalkBack, Switch Access, Voice Access:** Full semantic labeling, `heading()` markers, `selectableGroup()`, `LiveRegionMode.Polite`, merged logical list items, and `48.dp × 48.dp` minimum touch targets.
   - **Large Text & Display Scaling:** Verified at `200%` font scale (`fontScale = 2.0f`) on compact `320×640` screens without clipping or touch-target shrinkage.
   - **Color & Motion Preferences:** Full WCAG AA contrast (`>= 4.5:1`) in Light & Dark themes (both Dynamic Color and Warm Sage & Stone fallback); clean degradation when `ANIMATOR_DURATION_SCALE = 0`.

---

## 8. Device Testing & Verification Matrix

Every release or device-facing change SHOULD be verified across these tiers:

| Tier                               | Target Environment                                                | What It Verifies                                                                                                                                                                                                                        |
| ---------------------------------- | ----------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **1. Pure JVM Unit Tests**         | Local / CI (`testDebugUnitTest`)                                  | `NpuCapabilityDetectorTest` (all SoCs, RAM limits, ABI/emulator rejection), `MorselThemeTokensTest` (WCAG AA contrast), evaluators, parsers, ViewModels.                                                                                |
| **2. Manifest Privacy Audit**      | Local / CI (`verifyReleaseManifestPrivacy`, `lintDebug`)          | Strict permission allowlist, `android:allowBackup="false"`, `data_extraction_rules.xml`, HTTPS-only `network_security_config.xml`, zero `required="true"` hardware traps.                                                               |
| **3. Compact API 36 AVD**          | `ci36` (`320×640.dp`, `160 dpi`, API 36, `x86_64`)                | Worst-case small-screen layout, Google Accessibility Test Framework (`enableAccessibilityChecks()`), `200%` font scale (`UiStyleAccessibilityTest`), SQLCipher + Room migrations (`MorselDatabaseTest`, `EncryptedStorageAndroidTest`). |
| **4. Flagship API 37 AVD**         | `Pixel_10_Pro` (Android 17, API 37)                               | Edge-to-edge cutouts, gesture navigation insets, `MorselFloatingToolbar` ↔ `FloatingActionButtonMenu` centerline alignment, predictive back.                                                                                            |
| **5. Large / Resizable Check**     | Tablet or Foldable AVD (`>= 600.dp` & split-screen)               | `MaxContentWidth = 600.dp` centering, full-bleed scroll, rotation and fold/unfold draft & calendar continuity.                                                                                                                          |
| **6. Physical `arm64-v8a` Device** | Physical Pixel / Snapdragon / Dimensity phone (`assembleRelease`) | Real CameraX capture & encrypted photo pipeline, StrongBox Keystore wrapping, exact/inexact meal reminder delivery, and real LiteRT-LM Gemma 4 E2B NPU inference on supported SoCs.                                                     |
