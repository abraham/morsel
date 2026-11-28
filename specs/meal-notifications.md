# Meal Notifications Specification

## 1. Purpose, Scope, and Principles

This specification defines the **Meal Notifications** feature for **Morsel** (`fyi.morsel`), an offline-first, encrypted Material 3 Android food-and-drink logging app targeting `minSdk = 34` (Android 14+).

It specifies the navigation entry point from `SettingsScreen`, the Meal Notifications configuration screen, the five configurable daily meal reminder slots with default times, local scheduling and rescheduling semantics (inexact by default with optional exact-alarm upgrade), recent-meal smart suppression compatible with Morsel's on-device encryption model, Android notification channels and permissions, deep-link tap behavior into the food capture flow, accessibility, and test verification requirements.

This specification preserves all encryption, privacy, and zero-plaintext-leakage guarantees in [`on-device-encryption.md`](./on-device-encryption.md) and integrates with the logging flows in [`item-logging.md`](./item-logging.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Strictly opt-in, zero surprise permissions:** All five meal reminders MUST start disabled on a fresh install. Morsel MUST NOT request `POST_NOTIFICATIONS` on app launch; permissions are requested only in context when the user enables a reminder.
2. **Gentle, low-friction daily structure:** Five fixed entry slots (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`) ship with sensible default times and allow per-slot enable/disable toggles and custom time selection.
3. **Smart suppression without leaking meal data:** Reminders skip firing if the user has already logged food within the preceding 90 minutes, achieved without storing plaintext meal timestamps outside the encrypted database and without breaking locked-device Keystore rules.
4. **Reliable without demanding special permissions:** Reminders MUST work out of the box using Android's Doze-friendly inexact alarm APIs (`AlarmManager.setAndAllowWhileIdle` / `setWindow`) with zero special exact-alarm setup, while offering an optional, clearly explained opt-in for on-the-minute Exact Alarms (`SCHEDULE_EXACT_ALARM`) on Android 14+.
5. **Privacy-preserving copy & lock-screen sensitivity:** Notifications MUST contain only generic prompt copy (e.g., `"Time to log your lunch."`) — never logged food descriptions, locations, photo thumbnails, or counts of past meals — AND MUST mark notifications and their channel as `VISIBILITY_PRIVATE` so Android's lock-screen **Sensitive notifications** setting automatically redacts them when the user hides sensitive content on a locked device.
6. **100% on-device and offline:** Scheduling, suppression, and delivery MUST operate entirely locally with zero network calls, push tokens, or Google Play Services dependencies.

---

## 2. Meal Reminder Slots & Default Schedule

Morsel defines five fixed daily reminder slots in chronological meal order:

| Slot ID           | Display Label     | Default Local Time (`24h`) | Default Display (`en-US`) | Default Enabled |
| ----------------- | ----------------- | -------------------------- | ------------------------- | --------------- |
| `BREAKFAST`       | `Breakfast`       | `08:00`                    | `8:00 AM`                 | `false`         |
| `MORNING_SNACK`   | `Morning snack`   | `10:30`                    | `10:30 AM`                | `false`         |
| `LUNCH`           | `Lunch`           | `12:00`                    | `12:00 PM`                | `false`         |
| `AFTERNOON_SNACK` | `Afternoon snack` | `15:30`                    | `3:30 PM`                 | `false`         |
| `DINNER`          | `Dinner`          | `18:00`                    | `6:00 PM`                 | `false`         |

### Slot Rules

- **Stable slot identity:** Each slot MUST have a stable enum identifier (`MealReminderSlot`) mapped to a deterministic notification ID and `AlarmManager` `PendingIntent` request code so updating a slot's time overwrites its existing alarm cleanly without leaving orphan alarms.
- **Independent times:** The user MAY set any slot to any valid wall-clock `LocalTime` (`hour` in `0..23`, `minute` in `0..59`), regardless of other slots' times. Slots remain displayed in canonical meal order (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`).
- **Locale-aware time formatting:** Displayed slot times MUST respect the device's locale and 12-hour vs. 24-hour clock setting (`DateFormat.is24HourFormat(context)` and `DateTimeFormatting.formatTime(...)`), never hard-coding AM/PM or 24-hour strings.
- **No drinks-only slot in v1:** Meal reminders target food logging (`ItemType.FOOD`). Drink logging remains accessible at any time from the home FAB menu and the editor type selector.

---

## 3. Navigation & User Interface

### 3.1 Settings Screen Entry Point (`SettingsScreen`)

From the home screen's top-right Settings icon button (`SettingsRoute`), [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) MUST present a navigation row linking to the Meal Notifications screen (`MealNotificationsRoute`):

```text
+--------------------------------------------------+
| <-  Settings                                     |
|--------------------------------------------------|
|  [bell]  Meal notifications                   >  |
|          Off  (or "3 active" / "Breakfast, ...") |
+--------------------------------------------------+
```

- **Supporting summary text:**
  - When all 5 slots are disabled: `"Off"`.
  - When `1..5` slots are enabled and notifications are permitted: concise count or summary (e.g., `"3 reminders enabled"` via plural string resource).
  - When `>= 1` slot is enabled in Morsel but system notifications are blocked (`!areNotificationsEnabled()`): `"Notifications blocked in system settings"` to surface the mismatch clearly.
- Tapping the row navigates to `MealNotificationsRoute` (`launchSingleTop = true`).

### 3.2 Meal Notifications Screen (`MealNotificationsScreen`)

```text
+--------------------------------------------------+
| <-  Meal notifications                           |
|--------------------------------------------------|
|  [Optional Banner: Notifications are off in      |
|   Android settings                [Open settings]|  <- Shown only if blocked
|--------------------------------------------------|
|  Daily reminders                                 |
|                                                  |
|  Breakfast                                [ ON ] |
|  8:00 AM                                         |
|  ──────────────────────────────────────────────  |
|  Morning snack                            [OFF ] |
|  10:30 AM                                        |
|  ──────────────────────────────────────────────  |
|  Lunch                                    [ ON ] |
|  12:00 PM                                        |
|  ──────────────────────────────────────────────  |
|  Afternoon snack                          [OFF ] |
|  3:30 PM                                         |
|  ──────────────────────────────────────────────  |
|  Dinner                                   [ ON ] |
|  6:00 PM                                         |
|--------------------------------------------------|
|  Delivery                                        |
|  Exact timing                            [Allow] |  <- Optional Android 14+ opt-in
|  Reminders arrive within a few minutes by        |     (or "On-the-minute delivery active")
|  default. Allow exact alarms for on-the-minute   |
|  delivery.                                       |
|                                                  |
|  Reminders are skipped automatically if you've   |  <- Footer note explaining suppression
|  logged food in the past 90 minutes.             |
+--------------------------------------------------+
```

#### Slot Rows

Each of the five slots renders as a Material 3 list row with two distinct interactive regions (each meeting `>= 48.dp × 48.dp` minimum touch targets):

1. **Row body (label + formatted time):**
   - Displays the slot's display name (`titleMedium` / `bodyLarge`) and its formatted local time (`bodyMedium`, `onSurfaceVariant` when disabled, `primary` or `onSurface` when enabled).
   - Tapping the row body opens a Material 3 `TimePickerDialog` (using `TimePicker` / `TimeInput` matching [`EditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt)) pre-populated with that slot's current `hour` and `minute` and `is24Hour = DateFormat.is24HourFormat(context)`.
   - Confirming a new time persists the updated `LocalTime`:
     - If the slot is currently **enabled**, immediately reschedules that slot's alarm for the next valid occurrence.
     - If the slot is currently **disabled**, persists the new time without enabling the slot or requesting notification permission.
2. **Trailing `Switch`:**
   - Toggles the slot's `enabled` state independently of tapping the time.
   - Turning a slot **ON** when `POST_NOTIFICATIONS` is not granted MUST trigger the permission flow (Section 5.1) before finalizing the enabled state.
   - Turning a slot **OFF** immediately cancels its pending alarm and dismisses any currently posted notification for that slot.

#### Notification Permission Banner

- Shown at the top of `MealNotificationsScreen` whenever at least one slot is enabled (or after the user denies notification permission) AND `NotificationManagerCompat.from(context).areNotificationsEnabled()` is `false` (either runtime permission denied or channel/app notifications disabled in system settings).
- Provides an `"Open settings"` action launching `Settings.ACTION_APP_NOTIFICATION_SETTINGS` (with `EXTRA_APP_PACKAGE = context.packageName`).
- Re-checks permission and channel state on `Lifecycle.Event.ON_RESUME` so returning from Android system settings immediately clears the banner and schedules enabled reminders.

#### Optional Exact Timing Section (Android 14+ Opt-In)

- Positioned below the five entry slots under a `"Delivery"` section.
- Inspects `AlarmManager.canScheduleExactAlarms()` on load and on `Lifecycle.Event.ON_RESUME`:
  - **When `false` (default on Android 14+):** Explains that reminders are delivered within a short battery-friendly window by default, and offers an optional `"Allow exact alarms"` action that opens `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM` scoped to `package:${context.packageName}`.
  - **When `true`:** Displays `"Exact timing enabled"` with a secondary action to open system Alarms & reminders settings if the user wants to turn it off, and all enabled alarms are scheduled with exact delivery.
- Declining or ignoring exact alarms MUST NOT display error states or block enabling meal reminders.

---

## 4. Data Model & Storage (Encryption-Compatible)

### 4.1 Domain Model (`fyi.morsel.data.notifications`)

```kotlin
enum class MealReminderSlot(
    val id: String,
    val notificationId: Int,
    val defaultHour: Int,
    val defaultMinute: Int
) {
    BREAKFAST(id = "breakfast", notificationId = 1001, defaultHour = 8, defaultMinute = 0),
    MORNING_SNACK(id = "morning_snack", notificationId = 1002, defaultHour = 10, defaultMinute = 30),
    LUNCH(id = "lunch", notificationId = 1003, defaultHour = 12, defaultMinute = 0),
    AFTERNOON_SNACK(id = "afternoon_snack", notificationId = 1004, defaultHour = 15, defaultMinute = 30),
    DINNER(id = "dinner", notificationId = 1005, defaultHour = 18, defaultMinute = 0)
}

data class MealReminderConfig(
    val slot: MealReminderSlot,
    val enabled: Boolean,
    val time: LocalTime
)

data class MealReminderSchedule(
    val reminders: List<MealReminderConfig>
) {
    fun configFor(slot: MealReminderSlot): MealReminderConfig
    val enabledReminders: List<MealReminderConfig>
    val enabledCount: Int
}
```

### 4.2 Persistence & Encryption Alignment

Morsel's encrypted database (`morsel.db`) uses `AndroidKeyStore` KEKs configured with `setUnlockedDeviceRequired(true)` (see [`on-device-encryption.md`](./on-device-encryption.md)). Broadcast receivers firing on reboot, timezone change, or while the device screen is locked cannot open `morsel.db`.

Therefore:

1. **Reminder schedule storage (`MealReminderStore`):**
   - Stores only the five fixed slots' `enabled` flags and `hour`/`minute` values in an app-private, credential-encrypted `SharedPreferences` file (`morsel_meal_reminders.xml`).
   - Covered automatically by Android's OS-level File-Based Encryption (FBE) and excluded from OS cloud backups and device transfers by Morsel's existing `android:allowBackup="false"` and `data_extraction_rules.xml`.
   - MUST NOT store any logged meal descriptions, logged meal timestamps, photo paths, or location data.
   - Exposes `observeSchedule(): Flow<MealReminderSchedule>`, `getSchedule(): MealReminderSchedule`, `setEnabled(slot, enabled)`, and `setTime(slot, time)`.
2. **Storage reset behavior:**
   - When the user executes a full storage reset from `StorageRecoveryScreen` (`EncryptedStorage.resetAll()`), Morsel MUST also cancel all scheduled reminder alarms, dismiss posted reminder notifications, and clear `morsel_meal_reminders.xml` so the app returns to a clean first-run state.

---

## 5. Permissions & Android System Integration

### 5.1 Runtime Notification Permission (`POST_NOTIFICATIONS`)

- `android.permission.POST_NOTIFICATIONS` MUST be declared in `AndroidManifest.xml`.
- Because `minSdk = 34`, `POST_NOTIFICATIONS` is always a runtime permission.
- **Request flow when toggling a slot ON:**
  1. If `ContextCompat.checkSelfPermission(context, POST_NOTIFICATIONS) == PERMISSION_GRANTED` and `areNotificationsEnabled()` is `true`: enable the slot immediately and schedule its alarm.
  2. Otherwise, if permission has not been granted:
     - Launch `ActivityResultContracts.RequestPermission()` for `POST_NOTIFICATIONS`, remembering which `slot` the user tapped.
     - If granted: enable that slot and schedule its alarm.
     - If denied: leave the slot disabled (or surface the non-blocking permission banner with `"Open settings"` when permanently denied / `shouldShowRequestPermissionRationale == false` after denial).
  3. If `POST_NOTIFICATIONS` is granted but the user disabled Morsel's notifications or the `meal_reminders` channel in Android system settings: persist the slot toggle (or prompt via banner) and show the `"Open settings"` banner so the user knows why notifications will not appear until re-enabled in Android settings.

### 5.2 Manifest Permissions & Privacy Audit (`verifyReleaseManifestPrivacy`)

Implementing this feature adds three permissions to `AndroidManifest.xml`:

| Permission                                  | Kind           | Justification                                                                      |
| ------------------------------------------- | -------------- | ---------------------------------------------------------------------------------- |
| `android.permission.POST_NOTIFICATIONS`     | Runtime        | Display opt-in local meal reminder notifications                                   |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Normal         | Re-register enabled `AlarmManager` reminders after device reboot                   |
| `android.permission.SCHEDULE_EXACT_ALARM`   | Special access | Optional user opt-in for on-the-minute delivery (`canScheduleExactAlarms()` gated) |

- `USE_EXACT_ALARM` MUST NOT be declared (Google Play restricts `USE_EXACT_ALARM` exclusively to alarm-clock and calendar apps; meal reminders MUST use `SCHEDULE_EXACT_ALARM` as an optional user opt-in with graceful inexact fallback).
- `app/build.gradle.kts`'s `verifyReleaseManifestPrivacy` allowlist MUST be updated strictly to add these three permissions and nothing else.
- Any `BroadcastReceiver` handling `BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED`, `MY_PACKAGE_REPLACED`, or `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` MUST be registered explicitly in the manifest with `android:exported="true"` ONLY for protected system broadcasts (and MUST validate `intent.action` before acting). The internal alarm-firing receiver MUST use `android:exported="false"` with an explicit component `Intent` and `PendingIntent.FLAG_IMMUTABLE`.

### 5.3 Notification Channel

- **Channel ID:** `meal_reminders`
- **Channel Name:** `"Meal reminders"` (`R.string.notification_channel_meal_reminders_name`)
- **Channel Description:** `"Daily reminders to log meals and snacks"` (`R.string.notification_channel_meal_reminders_description`)
- **Importance:** `NotificationManager.IMPORTANCE_DEFAULT` (audible/visible per device sound profile, respects Do Not Disturb, non-intrusive)
- **Lock-screen sensitivity (`lockscreenVisibility`):** Leave at Android's default (no channel-level override) so the channel defers to each notification's `NotificationCompat.VISIBILITY_PRIVATE`, Android's system-wide **Sensitive notifications** lock-screen setting, and any per-channel lock-screen override the user selects in Android Settings.
- The channel MUST be created idempotently before posting any notification (and on app startup or when opening `MealNotificationsScreen` so it appears in Android's app notification settings immediately).

---

## 6. Scheduling, DST, Reboot & Smart Suppression

### 6.1 Next-Trigger Calculation (`MealReminderCalculator`)

Pure, clock- and timezone-injectable scheduling logic:

```kotlin
object MealReminderCalculator {
    val SUPPRESSION_WINDOW: Duration = Duration.ofMinutes(90)
    val PRE_TRIGGER_GRACE: Duration = Duration.ofMinutes(5)

    fun nextTriggerTime(
        slotTime: LocalTime,
        now: Instant,
        zoneId: ZoneId,
        skipToday: Boolean = false
    ): ZonedDateTime
}
```

- Computes the next trigger in `zoneId` from `now.atZone(zoneId)`:
  - Start with `candidateDate = if (skipToday) today.plusDays(1) else today`.
  - Construct `ZonedDateTime.of(candidateDate, slotTime, zoneId)` (which automatically handles DST spring-forward gaps by shifting to the next valid local instant and fall-back overlaps deterministically).
  - If `!skipToday` and the candidate instant is `<= now` (within `now` or already passed today), advance to `today.plusDays(1)` at `slotTime` in `zoneId`.
- **No `setRepeating`:** Morsel MUST schedule one-shot alarms and re-arm the next day's occurrence each time an alarm fires (or is suppressed), avoiding Android's `setRepeating` drift and ensuring DST transitions always resolve to the user's intended wall-clock `LocalTime`.

### 6.2 AlarmManager Strategy (Inexact Default + Exact Opt-In)

When scheduling `slot` for `triggerAtMillis`:

1. Build an explicit, `PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE` broadcast `PendingIntent` targeting `MealReminderReceiver` with `requestCode = slot.notificationId` and `EXTRA_SLOT_ID = slot.id`.
2. Check `alarmManager.canScheduleExactAlarms()`:
   - **If `true`:** Call `alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)`.
   - **If `false` (default):** Call `alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)`.
     - Catch `SecurityException` defensively in case exact-alarm access is revoked mid-call, falling back immediately to `setAndAllowWhileIdle`.
3. **Cancellation:** Disabling a slot cancels its matching `PendingIntent` (`alarmManager.cancel(pendingIntent)` and `pendingIntent.cancel()`) and cancels any active status-bar notification (`notificationManager.cancel(slot.notificationId)`).

### 6.3 Rescheduling Triggers

A single idempotent `MealReminderScheduler.rescheduleAll()` routine MUST run on:

- Enabling/disabling a slot or changing a slot's time in `MealNotificationsScreen`.
- `Intent.ACTION_BOOT_COMPLETED` (user-unlocked boot; note: because the schedule lives in credential-encrypted storage, `BOOT_COMPLETED` runs after first unlock).
- `Intent.ACTION_MY_PACKAGE_REPLACED` (app update).
- `Intent.ACTION_TIME_CHANGED` and `Intent.ACTION_TIMEZONE_CHANGED` (clock edits, travel across timezones, or DST rule updates).
- `AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` (user grants or revokes Alarms & reminders permission in system settings).
- App cold launch (`MorselApplication.onCreate` / `AppContainer` initialization, off the main thread) if any reminder is enabled, acting as a self-healing safety net.
- Creating, editing, deleting, or restoring a `FOOD` item in `ItemRepository` (to update smart suppression for today's upcoming slot; Section 6.4).

### 6.4 Smart Suppression (`skip_if_recent_food`, Encryption-Safe)

A meal reminder MUST be skipped if the user has logged at least one `ItemType.FOOD` item whose `consumedAt` falls within the **90-minute suppression window** before the reminder's scheduled trigger time (`[scheduledTrigger - 90 min, scheduledTrigger + 15 min]`). Logging only a `DRINK` item MUST NOT suppress a meal reminder.

To make suppression work reliably **both while unlocked and while the device is locked** without ever storing plaintext meal timestamps outside `morsel.db`, Morsel uses a two-layer strategy:

1. **Proactive foreground suppression on `FOOD` mutations (works even when the phone is later locked):**
   - Whenever a `LogEntry` containing at least one `FOOD` item is created, updated, deleted, or restored (which always occurs while the device is unlocked and `morsel.db` is open), `MealReminderScheduler.rescheduleAll(recentFoodQuery)` evaluates each enabled slot's upcoming occurrence for today:
     - Queries `EntryRepository.hasFoodConsumedBetween(startInclusive, endInclusive)` (a single indexed `SELECT EXISTS(SELECT 1 FROM items i JOIN entries e ON i.entry_id = e.id WHERE i.type = 'FOOD' AND e.consumed_at >= :start AND e.consumed_at <= :end)` query — never reading descriptions, photos, or locations).
     - If a matching `FOOD` item exists in `[todaySlotTrigger - 90 min, todaySlotTrigger + 15 min]`:
       - Schedules that slot's alarm directly for **tomorrow** (`skipToday = true`) and cancels any active notification for that slot if it was already posted today.
     - If a `FOOD` entry is later edited to an earlier time or deleted and `todaySlotTrigger` is still in the future, rescheduling re-arms today's alarm cleanly.
2. **Trigger-time safety check in `MealReminderReceiver`:**
   - When `MealReminderReceiver` fires for `slot`:
     1. Uses `goAsync()` + a bounded coroutine on `Dispatchers.IO` so database/pref work never runs on the main thread.
     2. Verifies `slot` is still enabled in `MealReminderStore`. If disabled, exits immediately.
     3. Immediately schedules **tomorrow's** occurrence (`skipToday = true`) so the recurring cadence is never lost even if posting is skipped or fails.
     4. Checks `KeyguardManager.isDeviceLocked`:
        - **If unlocked:** Attempts `ItemRepository.hasFoodConsumedBetween(now - 90 min, now + 15 min)` only if encrypted storage initializes cleanly. If `true`, skips posting the notification.
        - **If locked** (or if encrypted storage cannot be opened): Fails closed on `morsel.db` without minting keys, modifying storage, or crashing, and posts the generic reminder notification. (Because proactive step 1 already skipped today's alarm for any meal logged before the device was locked, locked-device false positives are avoided in normal use.)

---

## 7. Notification Content & Tap Deep Link

### 7.1 Notification Copy & Presentation

Each slot uses concise, generic, locale-translatable copy with zero user data:

| Slot              | Title             | Body                                |
| ----------------- | ----------------- | ----------------------------------- |
| `BREAKFAST`       | `Breakfast`       | `Time to log your breakfast.`       |
| `MORNING_SNACK`   | `Morning snack`   | `Time to log your morning snack.`   |
| `LUNCH`           | `Lunch`           | `Time to log your lunch.`           |
| `AFTERNOON_SNACK` | `Afternoon snack` | `Time to log your afternoon snack.` |
| `DINNER`          | `Dinner`          | `Time to log your dinner.`          |

- **Small icon:** Monochrome vector app/food icon (`ic_food` or dedicated monochrome status-bar drawable).
- **Auto-cancel:** `setAutoCancel(true)` so tapping dismisses the notification.
- **Category:** `NotificationCompat.CATEGORY_REMINDER`.
- **Visibility / sensitivity:** MUST call `setVisibility(NotificationCompat.VISIBILITY_PRIVATE)` and MUST NOT attach a `setPublicVersion(...)` containing meal- or food-logging text. When the user enables Android's lock-screen **Sensitive notifications** redaction (or hides sensitive content for the `meal_reminders` channel), Android automatically hides the reminder title/body on the lock screen until unlocked; when the user allows sensitive notifications on the lock screen, Android displays the generic reminder text normally.
- **Single active notification per slot:** Reuses `slot.notificationId`, so reminders never pile up indefinitely.
- **Skip action button (`Skip`):** Each reminder notification includes a non-UI (`setShowsUserInterface(false)`) **`Skip`** action targeting the internal, non-exported `MealReminderReceiver` (`ACTION_SKIP_MEAL_REMINDER` with `EXTRA_SLOT_ID` and `PendingIntent.FLAG_IMMUTABLE`). Tapping **Skip**:
  1. Immediately dismisses the notification for that slot (`NotificationManagerCompat.cancel(slot.notificationId)`).
  2. Keeps tomorrow's occurrence armed if the slot is enabled (`rescheduleSlot(slot, skipToday = true)`).
  3. When the device is unlocked and encrypted storage is healthy, marks any matching `PLANNED` entries for `(today, slot)` as `SKIPPED` via `PlannedEntryRepository.skipPlannedForDateAndSlot`. When the device is locked, fails closed without touching the encrypted database.

### 7.2 Tap Destination (`Log food` Flow)

Tapping a meal reminder notification launches `MainActivity` with an explicit intent:

- **Action:** `fyi.morsel.action.LOG_FOOD_REMINDER`
- **Flags:** `Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP` (or standard single-top handling via `onNewIntent`)
- **Behavior in `MainActivity` / `MorselApp`:**
  1. If encrypted storage is healthy and `photoStore != null`, navigates onto `CaptureRoute(itemType = ItemType.FOOD, initialSlot = slot.toEntrySlot(), maxPhotos = EntryRepository.MAX_PHOTOS_PER_ITEM, returnToEditor = false)` with `LogRoute` preserved as the back-stack root (preselecting that reminder's `EntrySlot` on the new `LogEntry`).
  2. If `photoStore == null` (e.g., tests), navigates to `EditorRoute(entryId = null, initialItemType = ItemType.FOOD, initialSlot = slot.toEntrySlot())`.
  3. **Active unsaved edit protection:** If the user is already on `CaptureRoute` or `EditorRoute` with unsaved changes when tapping a notification, Morsel MUST NOT silently discard their in-progress work; it keeps the active capture/editor screen in place (or only navigates when currently on `LogRoute`, `SettingsRoute`, or `MealNotificationsRoute`).
  4. **Storage recovery protection:** If `EncryptedStorage` is in `StorageRecoveryScreen`, the deep link MUST NOT bypass recovery; it is ignored until storage is healthy.
  5. **One-shot consumption:** The launch intent's reminder action MUST be consumed once so screen rotation or process recreation does not re-open the camera repeatedly.

---

## 8. Accessibility

- Every slot row MUST expose clear semantics:
  - The clickable time area exposes a merged content description such as `"Breakfast reminder time, 8:00 AM. Change time"` with `Role.Button`.
  - The trailing `Switch` exposes a distinct label such as `"Enable Breakfast reminder"` so TalkBack users can distinguish changing the time from toggling the reminder.
- Every interactive target (slot row, `Switch`, `"Open settings"` button, `"Allow exact alarms"` button, Back button) MUST meet at least `48.dp × 48.dp`.
- All text, switches, dividers, and banners MUST satisfy WCAG AA contrast across light, dark, and dynamic Material You color schemes.
- Must pass Google Accessibility Test Framework (`composeRule.enableAccessibilityChecks()`) in instrumented UI tests.

---

## 9. Testing & Verification Requirements

1. **Pure JVM unit tests (`testDebugUnitTest`):**
   - `MealReminderCalculatorTest`:
     - Default slot times and ordering (`08:00`, `10:30`, `12:00`, `15:30`, `18:00`).
     - Next trigger today vs. tomorrow when `now` is before, equal to, or after `slotTime`.
     - `skipToday = true` always advances to tomorrow's local date.
     - DST spring-forward gap (e.g., `02:30` on spring-forward day resolves without crashing) and fall-back overlap.
     - Timezone change recalculation (e.g., `America/Chicago` -> `Asia/Tokyo`).
   - `MealReminderSchedulerTest`:
     - Uses `setAndAllowWhileIdle` when `canScheduleExactAlarms == false`, and `setExactAndAllowWhileIdle` when `true` (with `SecurityException` fallback).
     - Proactive smart suppression: logging a `FOOD` item within 90 minutes before an enabled slot advances that slot to tomorrow; logging a `DRINK` item does NOT suppress; logging `FOOD` > 90 minutes earlier does NOT suppress; deleting that `FOOD` item re-arms today's upcoming slot.
     - Disabling a slot cancels its alarm and notification.
   - `MealNotificationsViewModelTest`:
     - Fresh state has all 5 slots disabled with default times.
     - Changing time while disabled updates time without enabling the slot.
     - Toggling on requests permission when missing and enables on grant; stays off on denial.
     - Exact-alarm availability refreshes on resume.
   - `ItemRepositoryTest` / `MorselDatabaseTest`:
     - `hasFoodConsumedBetween(start, end)` matches only `ItemType.FOOD` within the inclusive window and ignores `ItemType.DRINK`.
2. **Instrumented Android & Compose UI tests (`connectedDebugAndroidTest` with ATF enabled):**
   - Navigating `LogScreen -> SettingsScreen -> MealNotificationsScreen` and back.
   - All 5 default slots (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`) rendered with default times and switches off.
   - Changing a slot's time via `TimePickerDialog` persists and updates the displayed time.
   - Permission banner visibility when notifications are blocked.
   - Tapping a reminder deep-link intent opens the food capture flow (`CaptureRoute` / `EditorRoute`) with `LogRoute` on the back stack and consumes the intent once.
   - The `meal_reminders` channel does not force `Notification.VISIBILITY_PUBLIC`, and posted reminder notifications set `NotificationCompat.VISIBILITY_PRIVATE` with no `publicVersion` override.
   - Full `EncryptedStorage.resetAll()` clears reminder preferences and cancels alarms.
3. **Static & privacy verification:**
   - `verifyReleaseManifestPrivacy` passes with the exact updated permission allowlist (`POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `SCHEDULE_EXACT_ALARM`; `USE_EXACT_ALARM` explicitly absent).
   - `spotlessCheck`, `lintDebug`, `detektMain`, `detektTest`, `detektDebugAndroidTest`, `assembleDebug`, and `assembleRelease` all pass with zero warnings/errors.
