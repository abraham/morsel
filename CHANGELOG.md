# Changelog

Notable updates to **Morsel** (`fyi.morsel`), the offline-first food and drink journal for Android. Signed release APKs and SHA-256 checksums are published on [GitHub Releases](https://github.com/abraham/morsel/releases).

## [v0.5.0](https://github.com/abraham/morsel/releases/tag/v0.5.0) — December 27, 2026

### Added

- **Start a week plan on any day:** Tap the dates in **Plan next week** to choose the first of the 7 days, from today up to 4 weeks ahead.
- **Copy recovery phrase:** Copy all 24 words of your Device Sync recovery phrase in one tap, hidden from clipboard previews.

### Changed

- **Faster food log:** The log opens sooner and does much less work while you scroll and switch between day, week, and month, especially with years of entries.
- Updated core Android dependencies, including Compose, SQLCipher, and Coil.

## [v0.4.0](https://github.com/abraham/morsel/releases/tag/v0.4.0) — December 17, 2026

### Fixed

- **WebDAV OAuth sign-in & vault setup:** Fixed OAuth token exchange for user-selected vaults, browser callback routing back into Morsel, and main-thread I/O during sync setup and credential updates.

### Changed

- Updated Gradle wrapper to 9.9.3 and repository formatting tooling.

## [v0.3.0](https://github.com/abraham/morsel/releases/tag/v0.3.0) — December 6, 2026

### Added

- **WebDAV OAuth sign-in for Device Sync:** Connect compatible WebDAV servers using OAuth 2.0 (PKCE) during initial sync setup, device pairing, and recovery phrase restore alongside username and password authentication.

### Changed

- Updated core Android dependencies, including Kotlin, SQLCipher, and the LiteRT NPU runtime.

## [v0.2.0](https://github.com/abraham/morsel/releases/tag/v0.2.0) — December 5, 2026

Initial public Android release of Morsel.

### Added

- **Fast photo & text logging:** Log meals and drinks with up to five EXIF-stripped photos, meal slots, preparation tags, saved meals, built-in food autocomplete, and optional locations from saved places, OpenStreetMap search, or one-shot GPS fixes.
- **Day, week & month calendar log:** Browse entries in reverse-chronological views with grouped meal slots, full-size photo viewing, and swipe or editor delete with undo.
- **Meal planning & shopping list:** Plan individual meals or map out next week ahead of time, check planned meals into your log in one tap, organize groceries by aisle, and opt in to private local meal reminders.
- **Gentle meal balance, goals & signals:** Optional Healthy Eating Plate highlights, SMART goals, and local rhythm reflections without calorie counting or streaks.
- **Optional on-device AI:** Opt in to local Gemma models on supported NPU hardware to describe meal photos or parse meal plans entirely on your device.
- **End-to-end encrypted Device Sync:** Sync meals and photos across your own Android devices over HTTPS WebDAV with recovery phrase backup and QR code pairing.
- **Privacy & encryption by default:** On-device Room + SQLCipher database encryption, Tink streaming AEAD photo encryption, hardware-backed Android Keystore keys with fail-closed recovery, disabled cloud backups and recents screenshots, and guided onboarding.
- **Signed GitHub Releases:** Automated signed APK builds with SHA-256 checksums.
