# Privacy Policy

**Effective date:** November 26, 2026  
**App:** Morsel (`fyi.morsel`)  
**Website:** https://morsel.fyi/privacy

Morsel is an offline-first, privacy-focused Android app for logging food and drinks. We do not operate user accounts, cloud servers, ad networks, or third-party analytics.

## 1. Data Stored on Your Device

Everything you enter into Morsel stays on your device:

- **Encrypted food log database (`morsel.db`):** Meal and drink descriptions, entry slots, timestamps, preparation tags, attached locations, saved places, planned meals, shopping lists, SMART goals, personal Healthy Eating Plate rules, unsaved drafts, and optional local action counts (Signals) are stored locally in a SQLCipher-encrypted database protected by Android Keystore hardware-backed keys.
- **Encrypted photos:** Photos you capture or choose are stripped of EXIF metadata (including GPS coordinates and camera details) in memory and encrypted on-device before being written to app-private storage. Photos are decrypted strictly in memory when displayed or analyzed locally.
- **Non-sensitive app preferences:** Settings such as meal reminder times and toggles, display preferences (Meal Balance highlights, built-in food suggestions, offline-only locations), AI download preferences, and onboarding completion status are stored in app-private `SharedPreferences`. These files never store meal descriptions, photos, places, or notes.

## 2. What We Do Not Collect

- **No accounts or personal profiles:** Morsel never asks for your name, email address, phone number, weight, height, or calorie targets.
- **No analytics, crash telemetry, or advertising SDKs:** Morsel sends zero usage analytics, tracking beacons, or behavioral telemetry off your device.
- **Backups disabled by default:** Automatic cloud backups and device-to-device backups are disabled by default (`allowBackup="false"`), recents screenshots are disabled, and text inputs request incognito keyboard mode and autofill exclusion. Backups run only if you explicitly enable them.

## 3. Optional User-Initiated Network Features

Morsel works 100% offline by default. Network requests happen **only** when you explicitly trigger one of these optional features:

- **OpenStreetMap place search & current location:** When you tap **Search** or **Use current location** in the location picker, Morsel sends your search query or rounded coordinates over HTTPS to OpenStreetMap’s Nominatim service (or a custom HTTPS server you configure). You can turn off all place network requests at any time in **Settings → Locations → Offline-only locations**.
- **On-device AI model download:** On devices with a supported NPU, if you explicitly tap **Download model** in **Settings → On-device AI**, Morsel downloads the Gemma model file over HTTPS from Hugging Face (`litert-community`). Once downloaded, all photo and text analysis runs 100% locally on your device—your photos and meal text never leave your phone.

## 4. Device Permissions

Every permission Morsel declares is optional or scoped strictly to local functionality:

- **Camera:** Used only when you choose to take a photo of a meal or drink.
- **Approximate / Precise Location:** Used only as a one-shot request when you tap **Use current location** in the location picker. Morsel never accesses location in the background.
- **Notifications & Exact Alarms:** Used only if you enable opt-in daily meal reminders. Reminder notifications use generic copy with `VISIBILITY_PRIVATE` so meal details never appear on your lock screen.
- **Run at startup (`RECEIVE_BOOT_COMPLETED`):** Used only to re-register any enabled local meal reminder alarms after your device reboots.
- **Internet & Network State:** Used strictly for the optional OpenStreetMap lookups and optional on-device AI model downloads (including checking for Wi-Fi before downloading large models).

## 5. Deleting Your Data

You have full control over your data on your device:

- Delete individual entries, photos, planned meals, saved places, goals, or personal plate rules at any time inside the app.
- Delete downloaded on-device AI models in **Settings → On-device AI**.
- Clear recorded Signals action events in **Settings → Signals**.
- Permanently erase everything by uninstalling Morsel or clearing app storage in Android Settings.

## 6. Children’s Privacy

Morsel does not collect personal information from anyone, including children under 13 (or the applicable age in your jurisdiction).

## 7. Changes & Contact

If this Privacy Policy changes, we will update the effective date above and publish the updated version in the app and at https://morsel.fyi/privacy. For privacy questions or to report an issue, visit https://morsel.fyi/privacy.
