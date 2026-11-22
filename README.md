# Morsel

A minimalist, privacy-focused, offline-first Material 3 Android app (`fyi.morsel`) for logging food.

## Features (v1)

- **Fast logging flow:** Tap **Log food** → capture up to 5 photos (or pick from the System Photo Picker / skip photos) → enter a description and optional eaten-at time → save. **Log drink** goes straight to the editor, and either can switch between food and drink.
- **Optional locations:** Attach a place from saved or recent places, a typed name, OpenStreetMap search, or a one-shot "Use current location" fix. Places can be starred for reuse offline.
- **Day-grouped food log:** Reverse-chronological log grouped by local day ("Today", "Yesterday", date), with thumbnails, `+N` photo badges, edit/detail view with created/updated timestamps, full-size photo preview, and swipe or editor delete with **Undo**.
- **Privacy & encryption by default** (see [specs/on-device-encryption.md](specs/on-device-encryption.md)):
  - No network-state, storage, or background-location permissions. `CAMERA` and foreground location are optional runtime permissions requested only when used. `INTERNET` is used solely for user-initiated OpenStreetMap place lookups over HTTPS with no response cache or cookies, and an offline-only setting blocks them entirely (see [specs/item-logging.md](specs/item-logging.md)).
  - Room SQLite database encrypted with SQLCipher (`net.zetetic:sqlcipher-android`) using a random 256-bit raw key, wrapped by a versioned Android Keystore AES-256-GCM key (StrongBox when available, usable only while the device is unlocked) and stored in `noBackupFilesDir`. `secure_delete`, in-memory temp storage, and SQLCipher memory zeroing are enabled on every connection.
  - Photos and thumbnails are processed strictly in memory (downscaled and stripped of EXIF/GPS metadata), encrypted with Tink streaming AEAD (`AES256_GCM_HKDF_4KB`, bound to file name and role) into app-private storage, and decoded into Coil memory cache only (disk cache disabled, cleared when the app is hidden). The photo keyset is Keystore-wrapped in `noBackupFilesDir`.
  - Unsaved drafts are kept in the encrypted database, not in plaintext saved-instance state.
  - Missing or damaged keys fail closed: Morsel shows a recovery screen and only deletes data after the user confirms a reset.
  - Cloud backup and device transfer disabled (`allowBackup="false"` and all domains excluded); Recents screenshots, keyboard learning, and autofill are disabled for meal content, and release builds strip all logging.

## Requirements

- JDK 21+
- Android SDK (compileSdk 37.2, minSdk 34)

Debug builds use the application ID `fyi.morsel.debug`, so they install alongside a release build without touching its data.

## Common commands

```sh
./gradlew spotlessCheck lintDebug detektMain detektTest detektDebugAndroidTest
./gradlew spotlessApply
./gradlew testDebugUnitTest verifyReleaseManifestPrivacy assembleDebug assembleRelease
npm ci && npm run format:check   # Prettier for Markdown, YAML, JSON, and JS (npm run format to fix)
```

## Commit messages

Commits and pull request titles follow [Conventional Commits](https://www.conventionalcommits.org) (`feat:`, `fix:`, `chore:`, `ci:`, …), checked in CI by the `commitlint` job using [`commitlint.config.mjs`](commitlint.config.mjs). To check a message locally (Node 26, version from `package.json`):

```sh
npm ci
echo "feat: add meal search" | npm run --silent commitlint
```
