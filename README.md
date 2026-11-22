# Morsel

A minimalist, privacy-focused, offline-first Material 3 Android app (`fyi.morsel`) for logging food.

## Features (v1)

- **Fast logging flow:** Tap **Log food** → capture up to 5 photos (or pick from the System Photo Picker / skip photos) → enter a description and optional eaten-at time → save.
- **Day-grouped food log:** Reverse-chronological log grouped by local day ("Today", "Yesterday", date), with thumbnails, `+N` photo badges, edit/detail view with created/updated timestamps, full-size photo preview, and swipe or editor delete with **Undo**.
- **Privacy & encryption by default:**
  - Zero `INTERNET`, network-state, storage, or location permissions (only optional `CAMERA`).
  - Room SQLite database encrypted with SQLCipher (`net.zetetic:sqlcipher-android`) using a random 32-byte passphrase wrapped in Android Keystore and stored in `noBackupFilesDir`.
  - Photos and thumbnails are processed strictly in memory (downscaled and stripped of EXIF/GPS metadata), encrypted with Tink streaming AEAD (`AES256_GCM_HKDF_4KB`) into app-private storage, and decoded into Coil memory cache only (disk cache disabled).
  - Cloud backup and device transfer disabled (`allowBackup="false"` and all domains excluded).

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
