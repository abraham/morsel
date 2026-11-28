# On-Device AI Specification

## 1. Purpose, Scope, and Principles

This specification defines the **On-Device AI** architecture, Settings UI, NPU capability detection, Gemma model lifecycle, and first AI feature (**photo-to-description prefill with food/drink type suggestion**) for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android app targeting `minSdk = 34` (Android 14+).

This specification builds on and preserves every encryption, zero-plaintext-leakage, and privacy invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), and [`meal-notifications.md`](./meal-notifications.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **100% on-device inference, zero cloud AI:** All photo analysis and text generation MUST execute locally on the user's device via LiteRT-LM (`com.google.ai.edge.litertlm:litertlm-android`). Meal photos, descriptions, prompts, and inference outputs MUST NEVER be sent over the network.
2. **Strictly opt-in & NPU-gated:** No AI model is bundled in the APK and nothing downloads automatically. Downloading a Gemma model is permitted ONLY when the device exposes a supported hardware NPU (Qualcomm Hexagon, MediaTek NPU, or Google Tensor), keeping latency low and battery/thermal impact bounded.
3. **Transparent availability on all devices:** The **On-device AI** entry remains visible in `SettingsScreen` on every device so users without a supported NPU receive a clear explanation rather than a mysteriously missing feature.
4. **Zero plaintext disk leakage:** Encrypted meal photos MUST be decrypted strictly into memory and passed to LiteRT-LM via `Content.ImageBytes`. Morsel MUST NEVER write unencrypted photos, prompts, or inference transcripts to disk or cache directories.
5. **User stays in control of edits:** Automatic photo analysis assists blank new entries without blocking typing or saving; typing immediately cancels in-flight auto-prefill, and type mismatches (`Food` vs. `Drink`) surface as a one-tap suggestion chip rather than silently overriding the user's selection.
6. **Zero Google Play Services dependency:** Model downloads use direct HTTPS against pinned Hugging Face `litert-community` URLs with size and SHA-256 verification, keeping release builds portable across Google Play, sideloading, and alternative stores.

---

## 2. Navigation & Settings UI

### 2.1 Settings Screen Entry Point (`SettingsScreen`)

[`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) MUST add an **On-device AI** navigation row linking to `AiSettingsRoute`:

```text
+--------------------------------------------------+
| <-  Settings                                     |
|--------------------------------------------------|
|  [bell]   Meal notifications                  >  |
|           Off                                    |
|  ──────────────────────────────────────────────  |
|  [spark]  On-device AI                        >  |
|           Not downloaded  (or Ready / Unavailable|
+--------------------------------------------------+
```

- **Supporting summary text:**
  - Supported NPU, not downloaded: `"Off · Download Gemma model"` (or `"Not downloaded"`).
  - Download in progress: `"Downloading… 42%"`.
  - Model downloaded & ready, feature enabled: `"Ready · Gemma 4 E2B"`.
  - Model downloaded, auto-prefill disabled (manual only): `"Ready · Manual only"`.
  - No supported NPU detected: `"Not available on this device"`.
- Tapping the row navigates to `AiSettingsRoute` (`launchSingleTop = true`).

### 2.2 On-Device AI Settings Screen (`AiSettingsScreen`)

#### State A: Unsupported Device (No Supported NPU)

```text
+--------------------------------------------------+
| <-  On-device AI                                 |
|--------------------------------------------------|
|  [Card: On-device AI isn’t available on this     |
|   device]                                        |
|  Morsel runs Gemma models privately on-device    |
|  and requires a supported NPU (Qualcomm          |
|  Hexagon, MediaTek NPU, or Google Tensor).       |
|  Detected hardware: <SoC model or Unknown>       |
|                                                  |
|  [Download button NOT shown / disabled]          |
+--------------------------------------------------+
```

- MUST clearly explain why downloading is unavailable without alarming error styling.
- MUST NOT offer a CPU-only download fallback.

#### State B: Supported NPU — Not Downloaded

```text
+--------------------------------------------------+
| <-  On-device AI                                 |
|--------------------------------------------------|
|  Model                                           |
|  Gemma 4 E2B (Multimodal)                        |
|  Runs privately on your device’s NPU to analyze  |
|  meal photos and prefill descriptions.           |
|  Size: ~2.6 GB · Hardware: <Detected NPU label>  |
|                                                  |
|  [Download on Wi-Fi only]                [ ON ]  |
|                                                  |
|  [ Download model (~2.6 GB) ]                    |
|                                                  |
|  Storage check: warns inline if available free   |
|  space < requiredSpace (modelSize + 512 MB).     |
+--------------------------------------------------+
```

#### State C: Downloading / Verifying

- Displays a determinate `LinearProgressIndicator`, downloaded / total bytes (`1.1 GB / 2.6 GB`), percentage (or `"Waiting for Wi-Fi…"` when paused by Android `DownloadManager`), and a **Cancel** button.
- After `DownloadManager` completes, transitions briefly to `"Verifying integrity…"` while computing the streaming SHA-256 digest before atomically activating the model.
- If **Download on Wi-Fi only** is enabled and the device is on a metered connection when the user taps Download, Morsel MUST warn clearly and let the user either wait for Wi-Fi or explicitly confirm a metered download.

#### State D: Model Ready (Downloaded & Verified)

```text
+--------------------------------------------------+
| <-  On-device AI                                 |
|--------------------------------------------------|
|  Model                                           |
|  Gemma 4 E2B (Multimodal)           [ Ready ]    |
|  2.6 GB stored on device · <Detected NPU label>  |
|                                                  |
|  [ Delete model ]                                |
|  ──────────────────────────────────────────────  |
|  Features                                        |
|  Auto-describe photos                    [ ON ]  |
|  Automatically prefill the description when      |
|  logging a new item with a photo. You can always |
|  tap “Describe photo” manually in the editor.    |
|  ──────────────────────────────────────────────  |
|  Privacy                                         |
|  Photos are analyzed completely offline on your  |
|  device’s NPU and never leave your phone.        |
+--------------------------------------------------+
```

- **Delete model** MUST show a confirmation dialog (`"Delete downloaded model?"`) before removing the model file and compilation cache, immediately closing any loaded `Engine` first.

---

## 3. Hardware NPU Capability Detection & Model Catalog

### 3.1 NPU Detection (`NpuCapabilityDetector`)

Because `minSdk = 34` (Android 14+), `android.os.Build.SOC_MANUFACTURER` and `android.os.Build.SOC_MODEL` (added in API 31) are always available without extra permissions.

```kotlin
enum class NpuVendor {
    GOOGLE_TENSOR,
    QUALCOMM_HEXAGON,
    MEDIATEK_NEUROPILOT
}

sealed interface NpuCapability {
    data class Supported(
        val vendor: NpuVendor,
        val socModel: String,
        val displayName: String,
        val artifactId: String
    ) : NpuCapability

    data class Unsupported(
        val socModel: String?,
        val reason: UnsupportedReason
    ) : NpuCapability
}

enum class UnsupportedReason {
    UNSUPPORTED_SOC,
    INSUFFICIENT_RAM,
    EMULATOR_OR_ABI_UNSUPPORTED,
    MISSING_NPU_RUNTIME
}
```

A device qualifies as `NpuCapability.Supported` ONLY when **all** of the following checks pass:

1. **64-bit ARM ABI:** `Build.SUPPORTED_64_BIT_ABIS` contains `"arm64-v8a"` (excludes x86/x86_64 emulators and 32-bit devices).
2. **Minimum device memory:** `ActivityManager.MemoryInfo.totalMem` is at least `8 GB` (configurable threshold matching the target Gemma 4 E2B memory footprint so inference does not trigger Android LMK/OOM kills).
3. **Supported NPU SoC match:** `Build.SOC_MANUFACTURER` + `Build.SOC_MODEL` matches an explicitly allowlisted SoC in `AiModelCatalog` with a verified LiteRT-LM NPU backend:
   - **Google Tensor** (e.g., Tensor G5+ via `Backend.GOOGLE_TENSOR()`).
   - **Qualcomm Snapdragon** with supported Hexagon NPU (e.g., Snapdragon 8 Elite / 8 Gen 3+ via `Backend.NPU(nativeLibraryDir)` + QNN dispatch libraries).
   - **MediaTek Dimensity** with supported NeuroPilot NPU (e.g., Dimensity 9400 / 9500+ via `Backend.NPU(nativeLibraryDir)` + NeuroPilot dispatch libraries).
4. **NPU runtime availability:** Required native dispatch libraries for the matched vendor are present in `context.applicationInfo.nativeLibraryDir` (or system vendor libraries where applicable).

Detection MUST be pure/injectable (`DeviceHardwareInfo` value object) so unit tests can exhaustively verify supported SoCs, unsupported SoCs, low-RAM devices, and x86 emulators without needing physical NPU hardware.

### 3.2 Pinned Gemma Model Catalog (`AiModelCatalog`)

Morsel MUST pin exact, immutable model descriptors in code (never dynamically executing arbitrary downloaded URLs or unverified Hugging Face `main` pointers without digest verification):

```kotlin
data class GemmaModelArtifact(
    val id: String,
    val displayName: String,
    val version: String,
    val license: String,
    val downloadUrl: String,
    val fileName: String,
    val expectedSizeBytes: Long,
    val sha256Hex: String,
    val minTotalRamBytes: Long,
    val backendKind: NpuVendor,
    val maxNumTokens: Int = 1024,
    val maxNumImages: Int = 3
)
```

- **Target model family:** **Gemma 4 E2B IT** (multimodal vision + text, Apache 2.0, `.litertlm` single-file format from Hugging Face `litert-community/gemma-4-E2B-it-litert-lm` NPU-compiled per-SoC builds).
- **Artifact pinning:** Each supported SoC family maps to its exact pinned `.litertlm` build (URL pinned to a specific Hugging Face commit SHA `/resolve/<commit-sha>/<file>`, exact `expectedSizeBytes`, and lowercase hex `sha256Hex`).
- **Model file MUST NOT be bundled in `assets/` or the APK.**

---

## 4. Model Download, Integrity Verification & Storage

### 4.1 System `DownloadManager` Delivery (`GemmaModelDownloader`)

- **Transport:** Uses Android's system [`DownloadManager`](https://developer.android.com/reference/android/app/DownloadManager) against pinned HTTPS Hugging Face URLs so multi-gigabyte model transfers survive screen-off, Doze, network transitions, and process death without requiring foreground-service permissions.
- **Network constraints:**
  - Uses `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE` (allowed in `verifyReleaseManifestPrivacy` solely for `ConnectivityManager.isActiveNetworkMetered` pre-checks).
  - Sets `Request.setAllowedOverMetered(allowMetered || !wifiOnly)` and `Request.setAllowedOverRoaming(false)`.
  - When **Download on Wi-Fi only** is enabled and the active network is metered, surfaces an explicit confirmation dialog before enqueuing.
- **Preflight free-space check:** Checks `StatFs(modelsDir.path).availableBytes >= artifact.expectedSizeBytes + FREE_SPACE_HEADROOM_BYTES` (`512 MB`) before enqueuing; if insufficient, shows an actionable `"Not enough storage space"` error with the required amount.
- **Destination & process-death resumption:**
  - Writes to app-private external storage via `Request.setDestinationInExternalFilesDir(context, null, "ai_models/<fileName>.part")` (required because `DownloadManager` cannot write to internal storage; requires zero storage permissions on Android 14+).
  - Persists the active `DownloadManager` ID (`pendingDownloadId`) and `pendingArtifactId` in `AiPreferencesStore` so re-opening Settings or `AiSettingsScreen` re-attaches progress tracking or completes verification if `DownloadManager` finished while the app was closed.
  - Deletes any stale `.part` file before enqueuing so `DownloadManager` never creates auto-suffixed duplicates.
  - Explicit user cancellation calls `DownloadManager.remove(downloadId)` and clears the pending download record.
- **Atomic verification & commit:**
  1. When `DownloadManager` reports `STATUS_SUCCESSFUL`, verifies final file length equals `artifact.expectedSizeBytes`.
  2. Streams `<fileName>.part` through `MessageDigest.getInstance("SHA-256")` off the main thread and compares constant-time against `artifact.sha256Hex`.
  3. On mismatch: deletes `<fileName>.part`, leaves no broken model behind, and surfaces a `"Download verification failed. Try again."` error.
  4. On match: atomically moves `<fileName>.part` to `<fileName>` inside `getExternalFilesDir(null)/ai_models/` and persists `installedArtifactId` in `AiPreferencesStore`.

### 4.2 On-Disk Storage & Encryption Alignment

| Artifact                   | Location (app-private)                       | Sensitivity & Backup Policy                                                     |
| -------------------------- | -------------------------------------------- | ------------------------------------------------------------------------------- |
| Downloaded Gemma model     | `getExternalFilesDir(null)/ai_models/<file>` | Public static weights; excluded from OS backups via `data_extraction_rules.xml` |
| LiteRT-LM compiled cache   | `noBackupFilesDir/ai_cache/`                 | Static hardware shader/graph cache only; zero user data                         |
| Per-vendor NPU lib links   | `noBackupFilesDir/ai_npu_libs/<vendor>/`     | Symlinks to active vendor dispatch `.so` files; zero user data                  |
| AI settings & model status | `SharedPreferences` (`morsel_ai_prefs`)      | Only toggles, active artifact ID, and pending download ID; zero meal data       |
| Decrypted photo for vision | **RAM only** (`ByteArray`, never on disk)    | Passed via `Content.ImageBytes`, zeroed immediately after inference             |

- **Zero plaintext leakage:**
  - `Content.ImageFile` MUST NOT be used for user meal photos.
  - LiteRT-LM `Conversation` objects MUST NEVER persist transcripts or KV-cache state to disk; each photo analysis creates a fresh ephemeral `Conversation` and calls `close()` in `finally`.
- **Storage reset cleanup:**
  - `EncryptedStorage.reset()` (`AppContainer.storage.wipe`) MUST cancel any pending `DownloadManager` download, close any loaded `Engine`, delete `getExternalFilesDir(null)/ai_models/`, `noBackupFilesDir/ai_cache/`, and `noBackupFilesDir/ai_npu_libs/`, and clear `morsel_ai_prefs`.
- **StrictMode compliance:**
  - All `SharedPreferences` access, `StatFs` calls, SHA-256 verification, model file I/O, and `Engine` initialization MUST execute off the main thread.

---

## 5. LiteRT-LM Engine Lifecycle & Inference Architecture

### 5.1 Dependency & Manifest Configuration

- **Dependencies:**
  - `com.google.ai.edge.litertlm:litertlm-android` (`0.19.1` or later from Google Maven, required for the versioned LiteRT 2.4+ NPU dispatch/compiler plugin C ABI).
  - Vendor LiteRT NPU runtime AARs from Google Maven (`com.google.ai.edge.litert:litert-npu-runtime-google-tensor`, `litert-npu-runtime-qualcomm`, `litert-npu-runtime-mediatek`, `2.4.0` or later), which ship `libLiteRtDispatch_*.so` and `libLiteRtCompilerPlugin_*.so` along with their optional `<uses-native-library android:required="false" />` declarations.
- **R8 / ProGuard rules:** `app/proguard-rules.pro` MUST keep `com.google.ai.edge.litertlm.**` intact because `litertlm-android` ships no consumer ProGuard rules and `liblitertlm_jni.so` resolves `LiteRtLmJniException`, `SamplerConfig`, `ThinkingConfig`, and `JniMessageCallback` classes and methods via JNI.
- **Native library extraction:** `packaging { jniLibs { useLegacyPackaging = true } }` MUST be enabled in `app/build.gradle.kts` so Android extracts vendor dispatch `.so` libraries into `applicationInfo.nativeLibraryDir` where LiteRT's `Backend.NPU` directory loader can discover and `dlopen()` them.
- **Manifest declarations:**
  - Declare `<uses-feature android:name="android.hardware.npu" android:required="false" />` (`PackageManager.FEATURE_NEURAL_PROCESSING_UNIT`), which Android 17 (`targetSdk = 37+`) NPU Manager requires for direct NPU inference while keeping installation open to devices without an NPU.
  - Inside `<application>`, include only the optional `<uses-native-library ... android:required="false" />` entries needed by the supported NPU/vision backends so installation is never restricted on devices without those libraries.

### 5.2 Engine Ownership & Concurrency (`GemmaPhotoAnalyzer`)

Following LiteRT-LM's lifecycle mandates:

1. **Single-owner thread:** A single dedicated background executor (`Executors.newSingleThreadExecutor().asCoroutineDispatcher()`) + `Mutex` MUST own every `Engine` and `Conversation` call (`initialize`, `createConversation`, `sendMessageAsync`, cancellation, and `close`).
2. **Lazy initialization off main thread with per-vendor NPU directory isolation:** The `Engine` MUST NOT initialize at app startup. It initializes lazily on the first photo analysis request using:
   - `modelPath = activeModelFile.absolutePath`
   - `backend = Backend.NPU(nativeLibraryDir = isolatedVendorDir.absolutePath)`, where `isolatedVendorDir` (`noBackupFilesDir/ai_npu_libs/<vendor>/`) contains symlinks ONLY to the active vendor's `libLiteRtDispatch_*.so` and `libLiteRtCompilerPlugin_*.so` (filtering out other bundled vendors so LiteRT's directory scanner never loads the wrong SoC's dispatch library).
   - `visionBackend`: matched NPU vision backend (or `Backend.GPU()` where required by a model card's vision encoder subgraph, explicitly specified per `GemmaModelArtifact`!)
   - `maxNumTokens = artifact.maxNumTokens`
   - `maxNumImages = artifact.maxNumImages`
   - `cacheDir = aiCacheDir.absolutePath`
3. **Close once, never close failed init:** Store the `Engine` reference ONLY after `Engine(config).initialize()` returns normally. Track closed state under the `Mutex` so `close()` is guaranteed to run at most once and never on an uninitialized engine.
4. **Idle & memory-pressure eviction:**
   - Automatically closes the loaded `Engine` after `2 minutes` of inactivity (`IDLE_UNLOAD_TIMEOUT`).
   - Immediately schedules `Engine.close()` on `Application.onTrimMemory(level >= TRIM_MEMORY_UI_HIDDEN)` and on `deleteModel()` / `EncryptedStorage.reset()` so model weights do not occupy RAM in the background.
5. **Runtime NPU failure handling:** If `Engine.initialize()` throws (e.g., corrupted cache or driver error), Morsel clears `ai_cache/` once and retries; if it still fails, reports a clean, non-crashing `PhotoAnalysisResult.Failed` error without silently falling back to CPU or crashing the editor.

---

## 6. First Feature: Photo Analysis to Prefill Description & Suggest Type

### 6.1 Photo Preparation (In-Memory Only)

When analyzing `photoFileNames: List<String>` from `EditorViewModel`:

1. Select up to `artifact.maxNumImages` (up to `3`) photos in display order (starting with the primary photo).
2. For each photo, read encrypted bytes via `PhotoStore` and decrypt directly into memory on `Dispatchers.IO`.
3. Decode and downscale in memory to fit within `768 px` on the longest edge (preserving aspect ratio) and re-encode to an in-memory JPEG `ByteArray` (quality `85`), capping payload memory cleanly.
4. Wrap each `ByteArray` in `Content.ImageBytes(bytes)` and overwrite/zero temporary byte buffers in `finally` after the conversation completes.

### 6.2 Prompting & Structured Output Contract

All on-device AI prompt templates live as static UTF-8 `.txt` files under `app/src/main/assets/prompts/` (`photo_analysis_*.txt`, `meal_plan_*.txt`, `shopping_list_*.txt`, `goal_*.txt`), loaded lazily off the main thread and cached in memory by `AssetAiPromptStore`, and rendered via single-pass `{{placeholder}}` substitution (`AiPromptTemplate`).

Each analysis opens a fresh ephemeral `Conversation` configured with:

- `thinkingConfig = ThinkingConfig(enableThinking = false)` (disables chain-of-thought reasoning tokens for fast response latency).
- `maxOutputToken = 128`.
- `samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.2)` (low temperature for factual, concise descriptions).
- **System instruction:**
  - Directs the model to inspect the attached meal/drink photo(s) and return a **single JSON object** (and nothing else) with:
    - `description`: concise meal-log entry naming **only** the visible food or drink itself (e.g., `"Red apple"`, `"Sourdough toast with avocado and poached eggs"`, `"Iced matcha latte"`), `<= 120` characters — explicitly excluding hands, people, dishware, utensils, tables, packaging, and backgrounds, with no calorie estimates, no nutritional advice, no markdown, no emojis, and no conversational filler (`"This photo shows..."`).
    - `itemType`: `"FOOD"` or `"DRINK"`.
    - `confidence`: `"HIGH"`, `"MEDIUM"`, or `"LOW"` for the `itemType` classification.
  - Instructs the model to respond in the user's current device language (`locale.getDisplayLanguage(Locale.ENGLISH)`).
  - If the photo does not clearly show food or drink, return `{"description":"","itemType":"UNKNOWN","confidence":"LOW"}`.

### 6.3 Defensive Output Parsing (`PhotoAnalysisParser`)

`PhotoAnalysisParser` MUST defensively parse the raw model output (stripping optional fenced code blocks if emitted, tolerating whitespace, validating JSON fields):

```kotlin
enum class ItemTypeConfidence { HIGH, MEDIUM, LOW }

data class PhotoAnalysisSuggestion(
    val description: String,
    val suggestedItemType: ItemType?,
    val typeConfidence: ItemTypeConfidence
)
```

- Trims `description`, strips leading/trailing quotes or trailing periods if desired, collapses internal newlines to single spaces, and caps length at `160` characters.
- If `description` is blank after sanitization, treats the result as `PhotoAnalysisResult.NoFoodDetected` (showing a subtle, non-blocking message `"Couldn’t recognize food or drink in this photo"` on manual runs, or silently doing nothing on auto runs).

### 6.4 Editor Integration (`EditorViewModel` & `EditorScreen`)

```text
+--------------------------------------------------+
| <-  Log meal                             [Save]  |
|--------------------------------------------------|
|  [  Food  |  Drink  ]                            |
|  [spark] Looks like a drink · Switch to Drink [x]|  <- Only if HIGH-confidence mismatch
|--------------------------------------------------|
|  What did you eat?                               |
|  ┌────────────────────────────────────────────┐  |
|  │ Iced matcha latte with oat milk            │  |  <- Prefilled (editable immediately)
|  └────────────────────────────────────────────┘  |
|  [spark Describe photo]  (or "Analyzing… Cancel")|  <- Shown only when model ready + >=1 photo
|--------------------------------------------------|
|  Photos (1/5)                                    |
|  [ thumbnail ]  ...                              |
+--------------------------------------------------+
```

#### Automatic Prefill Behavior (`auto_plus_manual`)

Photo analysis operates **per item** inside the active `LogEntry` being edited (each `LogItem` owns its own `photoFileNames`, `description`, and `type`). It triggers automatically for an item **only** when ALL of the following hold:

1. Editor is in **create mode** (`entryId == null`), or the item was newly added to the entry (`item.id == null`).
2. At least `1` photo is attached to that item (`item.photoFileNames.isNotEmpty()`).
3. That item's `description` is currently blank (`item.description.isBlank()`).
4. The Gemma model is downloaded/ready AND `"Auto-describe photos"` is enabled in AI settings.
5. Auto-analysis has not already run for that item's current photo set (prevents re-running on rotation or after the user clears text).

- While running:
  - Displays a lightweight inline progress indicator (`"Analyzing photo…"` + `"Cancel"` button) on that item.
  - That item's description `OutlinedTextField`, sibling items in the `LogEntry`, and the **Save** button remain completely interactive.
  - **Typing cancels auto-prefill immediately:** As soon as `onDescriptionChange` receives non-blank user input for that item while its auto-analysis job is running, the job MUST be cancelled and MUST NEVER overwrite what the user typed.
- When auto-analysis succeeds:
  - Populates that item's `description` and persists the encrypted `EntryDraft` normally (`hasUnsavedChanges = true`).
  - If `suggestedItemType != null && suggestedItemType != item.type && typeConfidence == HIGH`, displays a dismissible inline suggestion chip on that item (`"Looks like a drink · Switch to Drink"` or `"Looks like food · Switch to Food"`). Tapping it updates that item's `type` and dismisses the chip.
- When auto-analysis fails or detects no food:
  - Fails silently (clears the `"Analyzing photo…"` indicator without intrusive error dialogs) so fast manual logging is never interrupted.

#### Manual Trigger Behavior (`"Describe photo"`)

- Shown on any item inside the `LogEntry` whenever the Gemma model is ready and `item.photoFileNames.isNotEmpty()` (in both create mode and edit mode).
- Tapping `"Describe photo"`:
  - Runs `GemmaPhotoAnalyzer.analyze(photoFileNames, locale)`.
  - When it completes with a non-blank suggestion:
    - If `description` was blank: prefills directly.
    - If `description` already had text: replaces it and displays a transient `"Description updated · Undo"` snackbar (restoring the previous description on tap) so user text is never lost accidentally.
  - If manual analysis fails or detects no food: shows a brief, non-blocking inline error message (`"Couldn’t describe this photo. Try again."`) while leaving existing text untouched.

---

## 7. Privacy & Manifest Audit (`verifyReleaseManifestPrivacy`)

- **No new cloud endpoints for user data:** The `INTERNET` permission is used strictly for explicit user-initiated OpenStreetMap lookups (existing) and explicit user-initiated Gemma model downloads from pinned HTTPS Hugging Face URLs.
- **No background model downloads without user action:** Downloads start ONLY when the user taps `"Download model"` on `AiSettingsScreen`.
- **No plaintext meal artifacts:** No meal images, descriptions, or prompts are written outside encrypted `morsel.db` and `filesDir/photos/*.enc`.
- **Manifest permission allowlist:**
  - If `android.permission.ACCESS_NETWORK_STATE` is added for Wi-Fi-only metered-network detection, `app/build.gradle.kts`'s `verifyReleaseManifestPrivacy` allowlist MUST be updated explicitly to permit only `ACCESS_NETWORK_STATE` (with `tools:node="remove"` removed from `AndroidManifest.xml`), and all other privacy invariants (`allowBackup="false"`, `network_security_config.xml` HTTPS-only + system CAs only, `data_extraction_rules.xml` excluding all domains) MUST remain strictly enforced.

---

## 8. Accessibility

- Every interactive control on `SettingsScreen`, `AiSettingsScreen`, and the editor AI controls (`"Describe photo"` chip, `"Cancel"`, `"Switch to Drink"` / `"Switch to Food"` suggestion chip, `"Download model"`, `"Delete model"`, `"Auto-describe photos"` switch) MUST meet at least `48.dp × 48.dp` touch targets and WCAG AA contrast.
- Download progress MUST expose polite live-region announcements or accessible progress semantics (`progressBarRangeInfo`) without flooding TalkBack on every byte chunk.
- When auto-prefill populates `description`, the editor MUST NOT steal keyboard focus away from what the user is doing, and TalkBack users can inspect or edit the prefilled text normally.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) across all new UI flows.

---

## 9. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `NpuCapabilityDetectorTest`:
     - Supported Google Tensor, Qualcomm Hexagon, and MediaTek SoCs with `arm64-v8a` and `>= 8 GB` RAM resolve to `Supported` with the expected vendor and artifact ID.
     - Unsupported SoC, `< 8 GB` RAM, x86_64 emulator ABI, or missing NPU runtime libraries resolve to `Unsupported` with the exact `UnsupportedReason`.
   - `GemmaModelDownloaderTest` (against a fake `ModelDownloadClient` modeling `DownloadManager`):
     - Preflight free-space and metered-network checks block enqueuing when storage is insufficient or Wi-Fi-only is active without override.
     - Enqueues into `ai_models/<file>.part`, polls progress (`PENDING` / `RUNNING` / `PAUSED_WAITING_FOR_WIFI` / `SUCCESSFUL`), re-attaches after process death via `pendingDownloadId`, verifies exact byte length and SHA-256 digest, commits atomically on match, and deletes corrupt `.part` files on hash mismatch.
     - Explicit cancellation and `clearAll()` call `DownloadManager.remove(downloadId)` and clean up storage and preferences.
   - `NpuRuntimeLibraryDirectoryTest`:
     - Isolates only the matching vendor's `libLiteRtDispatch_*.so` and `libLiteRtCompilerPlugin_*.so` via symlinks and refreshes stale links when `nativeLibraryDir` relocates.
   - `PhotoAnalysisParserTest`:
     - Parses clean JSON, fenced ```json blocks, and whitespace-padded output.
     - Clamps overly long descriptions, rejects blank/unknown results, and maps `HIGH`/`MEDIUM`/`LOW` confidence accurately.
   - `AiSettingsViewModelTest`:
     - Unsupported NPU state disables downloading.
     - Download lifecycle transitions (`NotDownloaded -> Downloading -> Verifying -> Ready`), cancel, error retry, Wi-Fi-only metered prompt, auto-describe toggle, and delete confirmation.
   - `EditorViewModelAiTest`:
     - Auto-prefill runs once on new item with photo + blank description when enabled; does NOT run in edit mode, when description is non-blank, or when auto-describe is off.
     - Typing into `description` mid-inference cancels the auto-prefill job and preserves user text.
     - `HIGH`-confidence `itemType` mismatch exposes a dismissible suggestion chip without silently flipping `itemType`; accepting the chip updates `itemType`; `MEDIUM`/`LOW` confidence does not show a mismatch chip.
     - Manual `"Describe photo"` works with existing text and supports Undo restore.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - `SettingsScreen -> AiSettingsScreen` on unsupported device shows NPU requirement explanation with no active download trigger.
   - `SettingsScreen -> AiSettingsScreen` on simulated supported NPU device displays Gemma model card, Wi-Fi toggle, download progress, ready state, auto-describe toggle, and delete confirmation.
   - `EditorScreen` with a fake `PhotoAnalyzer` verifies auto-prefill on new photo, typing cancellation precedence, `"Describe photo"` manual re-run + Undo, and `"Switch to Drink"` suggestion chip interaction.
   - `EncryptedStorage.reset()` unloads `PhotoAnalyzer`, cancels pending `DownloadManager` entries, removes `ai_models/`, `ai_cache/`, and `ai_npu_libs/`, and clears `morsel_ai_prefs`.
3. **Static & privacy verification:**
   - `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `verifyReleaseManifestPrivacy`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
