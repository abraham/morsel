# Morsel

Morsel is a monorepo containing the minimalist, privacy-focused, offline-first Material 3 Android app (`fyi.morsel`) for logging food and drinks ([`apps/android/`](apps/android/)) and the marketing website for `https://morsel.fyi` ([`apps/web/`](apps/web/)), structured per [`specs/monorepo-layout.md`](specs/monorepo-layout.md).

## Features

- **Fast logging flow:** Tap **Log food** → capture up to 5 photos (or pick from the System Photo Picker / skip photos) → enter a description and optional eaten-at time → save. **Log drink** goes straight to the editor, and either can switch between food and drink.
- **Optional locations:** Attach a place from saved or recent places, a typed name, OpenStreetMap search, or a one-shot "Use current location" fix. Places can be starred for reuse offline.
- **Day, week, and month food log:** Reverse-chronological calendar views with thumbnails, `+N` photo badges, edit/detail view with created/updated timestamps, full-size photo preview, and swipe or editor delete with **Undo**.
- **Meal planning & reminders:** Plan single or multi-day meals ahead of time, check them off in one tap, and opt in to local meal reminders.
- **Privacy & encryption by default:** All meal data, drafts, and EXIF-stripped photos are encrypted on-device with Android Keystore-backed keys (failing closed to a recovery screen if keys are damaged), cloud backups and recents screenshots are disabled, and network access is limited to explicit user-initiated actions. See [`specs/on-device-encryption.md`](specs/on-device-encryption.md) and [`CONTRIBUTING.md`](CONTRIBUTING.md#privacy-and-security-invariants) for details.

## Legal

- [Privacy Policy](PRIVACY.md) (`https://morsel.fyi/privacy`)
- [Terms of Service](TERMS.md) (`https://morsel.fyi/terms`)

## Development & contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md) for local setup, architecture, privacy invariants, build/test commands, formatting checks, and commit conventions.

## Releasing

1. In a pull request, raise `versionCode` and `versionName` in [`build.gradle.kts`](apps/android/app/build.gradle.kts) and add the version to [`CHANGELOG.md`](CHANGELOG.md).
2. After merging, tag `main` with the same version: `git tag v0.5.0 && git push origin v0.5.0`.

The [release workflow](.github/workflows/release.yml) then signs the APK and publishes it to [GitHub Releases](https://github.com/abraham/morsel/releases). Published releases can't be changed, so fix mistakes with a new version.
