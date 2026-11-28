# Locations & OpenStreetMap Specification

## 1. Purpose, Scope, and Principles

This specification defines how **locations and saved places** work across **Morsel** (`fyi.morsel`)—covering the location data model, OpenStreetMap (OSM) geocoding integration, attaching locations to journal entries, Signals integration, privacy/encryption invariants, and the **Settings → Locations** management page for creating custom labels and managing saved places.

It aligns with and preserves every encryption, privacy, offline-first, UI, routing, Signals, and device-support invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`entry-ui-design.md`](./entry-ui-design.md), [`ui-style.md`](./ui-style.md), [`signals.md`](./signals.md), [`routing.md`](./routing.md), and [`device-support.md`](./device-support.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Core Principles

1. **Strictly optional & offline-first:** Logging food and drinks NEVER requires a location, GPS permission, or internet connection. Saved places, recent places, and manual labels (`"Home"`, `"Office kitchen"`) work instantaneously offline with zero network calls.
2. **Zero unsolicited network or GPS activity:** Launching Morsel, browsing the log, capturing photos, typing in search fields, or saving entries MUST NOT initiate network requests or read device location. OSM lookups run only on explicit search/reverse-geocode action, and foreground device location runs only when the user taps **Use current location**.
3. **Zero Google Play Services (GMS) dependency:** Device location uses Android's platform `LocationManager.getCurrentLocation(...)` (`minSdk = 34`), and place lookups use HTTPS OpenStreetMap Nominatim-compatible endpoints over `HttpsURLConnection` with zero proprietary SDKs.
4. **Encrypted at rest, zero plaintext leakage:** Every entry location, editor draft location, and saved place lives inside Morsel's SQLCipher-encrypted database (`morsel.db`). No place label, address, coordinate, or search query MAY ever be stored in `SharedPreferences`, `SavedStateHandle`, navigation arguments, disk HTTP caches, cookies, or logs.
5. **Immutable historical snapshots:** Attaching a saved place copies a snapshot (`EntryLocation`) onto the `LogEntry`. Renaming, re-addressing, or deleting a `SavedPlace` later MUST NOT silently rewrite historical entries (e.g., moving to a new `"Home"` preserves past meals accurately).
6. **Zero silent inference:** Morsel MUST NEVER read GPS EXIF metadata from photos (stripped unconditionally in memory) and MUST NEVER infer item preparation (`Origin`: `HOMEMADE`, `DINING_OUT`, `TAKEOUT`, `PRE_MADE`) from coordinates or saved place labels.

---

## 2. Location Data Model & Encrypted Storage

### 2.1 Domain Types

| Model                                                                           | Owner / Storage                                                                                                                               | Fields & Validation                                                                                                                                                                                                                                                                                                                                                                               |
| ------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| [`EntryLocation`](../apps/android/app/src/main/java/fyi/morsel/data/LogItem.kt) | Snapshot embedded on `entries` (`EntryEntity`) and `entry_drafts` (`EntryDraftEntity`)                                                        | `label: String` (`1..120` chars, trimmed, required)<br/>`address: String?` (max `240` chars)<br/>`latitude: Double?`, `longitude: Double?` (paired finite WGS84 `[-90, 90]`, `[-180, 180]`)<br/>`osmType: OsmElementType?` (`NODE`, `WAY`, `RELATION`), `osmId: Long?` (positive, paired)<br/>`source: LocationSource` (`MANUAL`, `SAVED_PLACE`, `OSM_SEARCH`, `OSM_MAP_PIN`, `CURRENT_LOCATION`) |
| [`SavedPlace`](../apps/android/app/src/main/java/fyi/morsel/data/LogItem.kt)    | Encrypted `saved_places` table (`SavedPlaceEntity`, [`SavedPlaceDao`](../apps/android/app/src/main/java/fyi/morsel/data/db/SavedPlaceDao.kt)) | `id: Long`, `label: String`, `address: String?`, `latitude: Double?`, `longitude: Double?`, `osmType: OsmElementType?`, `osmId: Long?`, `createdAt: Instant`, `updatedAt: Instant`                                                                                                                                                                                                                |
| [`PlaceKey`](../apps/android/app/src/main/java/fyi/morsel/data/PlaceKey.kt)     | In-memory place identity key                                                                                                                  | `PlaceKey.Osm(osmType, osmId)` when OSM identity is present; otherwise `PlaceKey.Labeled(normalizedLabel, roundedLatitude, roundedLongitude)` with coordinates rounded to `1e-5` degrees (~1.1 m).                                                                                                                                                                                                |

### 2.2 Label-Only vs. Address-Backed Saved Places

A `SavedPlace` supports two first-class forms in the encrypted `saved_places` table (zero schema change required):

1. **Label-only place:** Only `label` is set (`address = null`, `latitude = null`, `longitude = null`, `osmType = null`, `osmId = null`)—for example `"Home"`, `"Work"`, `"Gym"`, or `"Mom’s house"`. Requires zero network access and stores zero coordinates.
2. **Labeled real-world place:** Combines a user-chosen `label` (e.g., `"Home"`, `"Office"`, `"Favorite cafe"`) with an optional `address`, optional WGS84 coordinates, and optional OSM identity (`osmType`/`osmId`).

### 2.3 Place Identity (`PlaceKey`), Recents & Signals

- **Recent locations ([`SavedPlaceRepository.getRecentLocations`](../apps/android/app/src/main/java/fyi/morsel/data/SavedPlaceRepository.kt)):** Scans location-tagged rows from `entries` in reverse chronological order and deduplicates by `PlaceKey` up to `DEFAULT_RECENT_LOCATIONS_LIMIT = 10`.
- **Saved-place matching:** `LocationPickerViewModel` excludes recent locations whose `PlaceKey` already appears in `savedPlaces`, and uses `PlaceKey` equality to drive star/unstar toggling.
- **Signals integration ([`PlacesHabitsCalculator`](../apps/android/app/src/main/java/fyi/morsel/data/signals/PlacesHabitsCalculator.kt)):**
  - Groups tagged entries by `PlaceKey` to compute location-tagged share (`%` of entries with a location) and the top `5` places in the active window.
  - Computes the **Home vs. other** split by matching any `SavedPlace` whose trimmed lowercase label equals `"home"` (including address-backed `"Home"` places via `PlaceKey`) as well as entries directly labeled `"Home"`.

---

## 3. OpenStreetMap (OSM) Usage & Policies

All OSM network access is isolated under [`app/src/main/java/fyi/morsel/data/osm/`](../apps/android/app/src/main/java/fyi/morsel/data/osm/) behind the testable [`OsmGeocodingClient`](../apps/android/app/src/main/java/fyi/morsel/data/osm/OsmGeocodingClient.kt) interface.

### 3.1 Geocoding Protocol (`NominatimGeocodingClient` & `NominatimEndpoint`)

| Operation       | Trigger                                                                         | Endpoint Template                                                                                                                                                                                          |
| --------------- | ------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Forward search  | Explicit search submission (IME Search or Search icon; **never** per keystroke) | `GET <baseUrl>/search?q=<utf8>&format=jsonv2&addressdetails=1&limit=10` (plus optional soft `&viewbox=<w>,<n>,<e>,<s>` without `bounded=1`, biased `±0.1°` / ~11 km around an explicit in-session GPS fix) |
| Reverse geocode | Explicit **Use current location** fix (only when online lookup is enabled)      | `GET <baseUrl>/reverse?lat=<rounded>&lon=<rounded>&format=jsonv2&addressdetails=1&zoom=<18\|14>`                                                                                                           |

- **Default geocoding base URL:** `https://nominatim.openstreetmap.org` (`OsmSettings.DEFAULT_GEOCODING_BASE_URL`).
- **Default map style URL (reserved for optional map canvas):** `https://tiles.openfreemap.org/styles/liberty` (`OsmTileConfig.DEFAULT_STYLE_URL`), avoiding scraping `tile.openstreetmap.org`.
- **Coordinate rounding in transit ([`OsmCoordinate`](../apps/android/app/src/main/java/fyi/morsel/data/osm/OsmCoordinate.kt)):**
  - `LocationPrecision.FINE` (`ACCESS_FINE_LOCATION`): rounded to `5` decimal places (~1.1 m), `zoom = 18`.
  - `LocationPrecision.COARSE` (`ACCESS_COARSE_LOCATION` only): rounded to `4` decimal places (~11 m), `zoom = 14`.
  - Coordinates are formatted locale-independently via `BigDecimal` plain strings (no scientific notation, always `.` decimal separator).

### 3.2 OSMF Usage Policy & Transport Hardening

Enforced by [`OsmPolicy`](../apps/android/app/src/main/java/fyi/morsel/data/osm/OsmSettings.kt), [`NominatimGeocodingClient`](../apps/android/app/src/main/java/fyi/morsel/data/osm/NominatimGeocodingClient.kt), and [`UrlConnectionOsmTransport`](../apps/android/app/src/main/java/fyi/morsel/data/osm/OsmHttpTransport.kt):

| Control                     | Requirement                                                                                                                                                        |
| --------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| **User-Agent**              | `Morsel/<versionName> (https://morsel.fyi)` — identifies the application only, never device/user IDs.                                                              |
| **Headers**                 | `Accept: application/json`, `Accept-Language: <Locale.toLanguageTag()>`.                                                                                           |
| **Rate limiting**           | Serialized via `Mutex` with monotonic `System.nanoTime()` interval `>= 1000 ms` (`OsmPolicy.MIN_REQUEST_INTERVAL`). Superseded coroutines abort in-flight sockets. |
| **Backoff (`429` / `503`)** | Honors `Retry-After` (seconds or RFC-1123 HTTP date), defaulting to `30 s` and capped at `1 h` (`MAX_BACKOFF`); locally rejects requests until backoff expires.    |
| **HTTPS-only**              | `requireHttpsUrl` rejects non-HTTPS schemes, userinfo credentials, and fragments. `network_security_config.xml` sets `cleartextTrafficPermitted="false"` globally. |
| **Zero caching / cookies**  | `conn.useCaches = false`, `conn.instanceFollowRedirects = false`, and Morsel never installs an `HttpResponseCache` or `CookieHandler`.                             |
| **Bounded I/O**             | `10 s` connect timeout, `10 s` read timeout, and `1 MiB` (`1 shl 20`) maximum response body size (`OsmResponseException` on overflow).                             |
| **ODbL attribution**        | Whenever OSM search results or reverse-geocoded places are displayed, UI MUST display `© OpenStreetMap contributors` (`OsmPolicy.ATTRIBUTION`).                    |

### 3.3 Defensive Response Normalization (`NominatimParser`)

[`NominatimParser`](../apps/android/app/src/main/java/fyi/morsel/data/osm/NominatimParser.kt) parses the JSON tree directly (never reflective deserialization) so unexpected types or extra fields skip only the malformed item rather than failing the whole response:

- Validates `osm_type` (`node`/`way`/`relation`), positive `osm_id`, and finite WGS84 coordinates, deduplicating search results by `(osmType, osmId)`.
- Distills `label` in priority order: `name` → `house_number + road` → `neighbourhood`/`suburb`/`quarter`/`city_district` → `city`/`town`/`village`/`hamlet`/`municipality` → first comma-delimited segment of `display_name` (truncated safely without splitting surrogate pairs at `120` chars).
- Distills `address` from up to `3` distinct non-label components (`street`, `locality`, `settlement` or `region`, max `240` chars).

---

## 4. Adding Locations to Journal Entries

### 4.1 Entry Editor Flow (`EditorScreen` → `LocationPickerSheet`)

```mermaid
flowchart LR
    Editor["EditorScreen<br/>Zone 2: Location Row"]
    Sheet["LocationPickerSheet<br/>(ModalBottomSheet)"]
    Saved["Saved Places<br/>(SQLCipher, instant)"]
    Recent["Recent Locations<br/>(SQLCipher, instant)"]
    Manual["Manual Label<br/>(Offline, instant)"]
    Osm["OSM Nominatim Search<br/>(Explicit submit, HTTPS)"]
    Gps["One-Shot Device Location<br/>(LocationManager, 10s timeout)"]

    Editor -- "Tap Location row" --> Sheet
    Editor -- "Tap × clear icon" --> Editor
    Sheet --> Saved
    Sheet --> Recent
    Sheet --> Manual
    Sheet -- "IME Search / Search button" --> Osm
    Sheet -- "Tap Use current location" --> Gps
    Gps -. "Optional reverse geocode<br/>(if online enabled)" .-> Osm
    Saved & Recent & Manual & Osm & Gps -- "Select EntryLocation snapshot" --> Editor
```

1. **Opening & removing:** In [`EditorScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/editor/EditorScreen.kt), the Location row inside `EditorOccasionDetailsCard` displays `"Add location"` when unset, or `location.label` + optional `location.address` + trailing **Remove location** (`×`) button when attached. Tapping the row opens [`LocationPickerSheet`](../apps/android/app/src/main/java/fyi/morsel/ui/location/LocationPickerSheet.kt).
2. **Scoped lifecycle:** [`LocationPickerViewModel`](../apps/android/app/src/main/java/fyi/morsel/ui/location/LocationPickerViewModel.kt) is scoped to `EditorRoute`'s `NavBackStackEntry`; search queries and GPS fixes stay strictly in memory and are dropped when the editor closes.
3. **Four selection methods:**
   - **Saved Places (instant, offline):** Rendered first from `saved_places`. Tapping selects `SavedPlace.toEntryLocation()` (`LocationSource.SAVED_PLACE`).
   - **Recent Places (instant, offline):** Deduplicated recent locations from `entries` not already saved. Trailing star icon saves/unsaves via `toggleSaved(...)`.
   - **Manual Place Name (instant, offline):** Typing in the `IncognitoTextInput` field immediately offers **`Use “<query>”`**, attaching `EntryLocation(label = query, source = LocationSource.MANUAL)` with zero network traffic or coordinates.
   - **Explicit OSM Search & One-Shot Current Location:**
     - Tapping Search / IME Search runs `NominatimGeocodingClient.search(...)` and displays results with `© OpenStreetMap contributors` and per-row star buttons.
     - Tapping **Use current location** requests foreground `ACCESS_COARSE_LOCATION` and `ACCESS_FINE_LOCATION` (never `ACCESS_BACKGROUND_LOCATION`), supports approximate-only grants without nagging, reads a single fix via [`AndroidDeviceLocationProvider`](../apps/android/app/src/main/java/fyi/morsel/data/location/DeviceLocationProvider.kt) (`10 s` timeout, `CancellationSignal` tied to coroutine cancellation, preferring `FUSED_PROVIDER` → `GPS_PROVIDER` → `NETWORK_PROVIDER`), rounds to the granted `LocationPrecision`, optionally reverse-geocodes via OSM (skipped in offline-only mode), and lets the user tap once to attach (`LocationSource.CURRENT_LOCATION`) or star.
4. **Custom-label recognition on online lookup:** When an OSM search result or reverse-geocoded place matches an existing `SavedPlace` by `PlaceKey`, `LocationPickerSheet` SHOULD show it as starred and surface the user's custom `SavedPlace.label` (e.g., `"Home"`) as the primary selectable label so personal labels stay consistent across manual and GPS/OSM entry flows.
5. **Draft & timeline persistence:** Selecting or removing a location updates `EditorViewModel.onLocationChange(...)`, persists immediately into encrypted `entry_drafts`, and displays in the quiet footer row of [`DayEntryCards.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/log/DayEntryCards.kt) once saved.

---

## 5. Settings → Locations Management Page

To let users organize reusable labels (such as `"Home"`, `"Work"`, `"Gym"`, or `"Mom’s house"`), attach or edit addresses on saved places, and control online OpenStreetMap lookups in one dedicated place, Morsel provides a **Locations** management screen reachable from **Settings**.

### 5.1 Route & Navigation Integration

- **Route:** `@Serializable data object LocationsSettingsRoute` in [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt).
- **Entry point:** A **Locations** row on [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) (`launchSingleTop = true`) with leading `Icons.Filled.Place` icon and dynamic subtitle:
  - Examples: `"Add labels & manage saved places"` (0 saved), `"4 saved places"`, or `"4 saved places · Offline only"` when offline-only mode is enabled.
- **Architecture:** Thin `LocationsSettingsDestination` + `LocationsSettingsViewModel` + stateless `LocationsSettingsScreen` under `app/src/main/java/fyi/morsel/ui/settings/`, registered in [`MorselApp`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt) and included in [`ReminderDestinationResolver.canOpenFrom`](../apps/android/app/src/main/java/fyi/morsel/navigation/ReminderDestinationResolver.kt).

### 5.2 Screen Layout & Wireframe (`LocationsSettingsScreen`)

Built with Morsel's Material 3 Expressive patterns (`MorselCard`, `MorselSectionHeader`, `MorselEmptyState`, `MaxContentWidth = 600.dp`, `morselScaffoldWindowInsets()`, `48.dp` touch targets):

```text
┌──────────────────────────────────────────────────────────┐
│ ←  Locations                                             │  ← TopAppBar
├──────────────────────────────────────────────────────────┤
│  Saved places & labels                           4 saved │  ← MorselSectionHeader
│                                                          │
│  Quick labels (only shown for labels not yet saved):     │
│  [ + Home ]  [ + Work ]  [ + Gym ]  [ + School ]         │  ← 1-tap starter chips (LazyRow)
│                                                          │
│  ┌────────────────────────────────────────────────────┐  │  ← MorselCard (surfaceContainerLow)
│  │  [🏠]  Home                                    🗑  │  │  ← Tap to edit; swipe or icon to delete
│  │        123 Maple St, Austin                        │  │     (with Undo snackbar)
│  └────────────────────────────────────────────────────┘  │
│  ┌────────────────────────────────────────────────────┐  │
│  │  [📍]  Work                                    🗑  │  │
│  │        Label only                                  │  │  ← Quiet caption when no address attached
│  └────────────────────────────────────────────────────┘  │
│  ┌────────────────────────────────────────────────────┐  │
│  │  [📍]  Ritual Coffee Roasters                  🗑  │  │
│  │        Valencia Street, San Francisco              │  │
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  OpenStreetMap lookups                                   │  ← MorselSectionHeader
│  ┌────────────────────────────────────────────────────┐  │  ← MorselCard (grouped settings)
│  │  Offline-only locations                     [ ○ ]  │  │  ← Persisted toggle (blocks all OSM HTTP)
│  │  Use only saved places, recents, and manual labels │  │
│  │  ────────────────────────────────────────────────  │  │
│  │  Geocoding server                               ›  │  │  ← Optional custom HTTPS Nominatim URL
│  │  https://nominatim.openstreetmap.org               │  │     (hidden or muted when offline-only)
│  └────────────────────────────────────────────────────┘  │
│                                                          │
│  Saved places and labels stay encrypted on this device.  │  ← Quiet privacy + ODbL attribution footer
│  Online place lookups use © OpenStreetMap contributors.  │
│                                                          │
│                                           [ + Add place ]│  ← ExtendedFloatingActionButton
└──────────────────────────────────────────────────────────┘
```

### 5.3 Managing Labels & Saved Places

1. **Quick-Add Starter Labels:**
   - Displays compact `AssistChip`s (`48.dp` min height) for common personal labels (`Home`, `Work`, `Gym`, `School`) that do not already exist in `saved_places` (case-insensitive match).
   - Tapping a starter chip opens `SavedPlaceEditorSheet` prefilled with that label (e.g., `"Home"`), allowing the user to save immediately as a **label-only** place in 1 tap OR optionally attach an address/current location before saving.
2. **Add / Edit Saved Place Sheet (`SavedPlaceEditorSheet` — `ModalBottomSheet`):**
   - **Label input (required, `IncognitoTextInput`):** Single-line `OutlinedTextField` (`shapes.medium`, `1..120` chars) for the user's friendly name (e.g., `"Home"`, `"Office"`, `"Mom’s house"`, `"Blue Bottle"`).
   - **Optional address & place attachment:**
     - Users MAY save with **Label** only (zero coordinates, zero network calls).
     - Users MAY type or edit an optional **Address** manually (`IncognitoTextInput`, max `240` chars).
     - When online lookups are enabled (or device location is available), a compact **"Find place on OpenStreetMap"** / **"Use current location"** panel inside the sheet lets the user search Nominatim or read a one-shot GPS fix to attach an `address`, `latitude`/`longitude`, and `osmType`/`osmId`:
       - **Label preservation rule:** If the user already typed a custom label (e.g., `"Home"` or `"Work"`), selecting an OSM result or GPS fix MUST preserve the user's custom `label` and attach only `address`, `latitude`, `longitude`, `osmType`, and `osmId`. If `label` is blank, it auto-fills from the selected OSM place's `label`.
     - If an address or coordinates are attached, a quiet **"Clear address & coordinates"** action reverts the place back to label-only while keeping the label.
   - **Edit-mode snapshot note:** Displays a subtle `bodySmall` caption: `"Changes apply to future entries. Past entries keep their saved location."`
   - **Duplicate handling:** Before saving, checks whether another saved place already has the same `PlaceKey` (or exact case-insensitive label for label-only places). If a duplicate exists, displays an inline validation message rather than creating a duplicate row.
   - **Actions:** `FilledTonalButton` **Save** (`48.dp`, enabled when `label.trim().isNotEmpty()` and not duplicate), **Cancel**, and (in edit mode) **Delete**.
3. **Delete with Undo:**
   - Swiping end-to-start on a saved place card, tapping its trailing Delete `IconButton` (or Delete inside `SavedPlaceEditorSheet`), or invoking the TalkBack custom **Delete** action deletes the row via `SavedPlaceRepository.deleteSavedPlace(placeId)` (returning the deleted `SavedPlace?` for in-memory Undo) and displays a `"Saved place removed"` snackbar with **Undo**.
   - Tapping **Undo** restores the saved place via `SavedPlaceRepository.restoreSavedPlace(place)` inside the encrypted database.
   - Deleting a `SavedPlace` MUST NOT modify or delete any `LogEntry` that previously snapped that place.
4. **Empty State:**
   - When `savedPlaces` is empty, renders [`MorselEmptyState`](../apps/android/app/src/main/java/fyi/morsel/ui/common/MorselComponents.kt) explaining that saved places and custom labels make tagging meals instant offline (and noting that adding `"Home"` unlocks the Home vs. other insight in Signals), paired with the 1-tap starter label chips and primary **Add place** button.

### 5.4 Online Lookup Settings & Persistence (`LocationPreferencesStore`)

Persists user-controlled OSM configuration across app restarts via a lightweight, non-sensitive `SharedPreferences` store (`morsel_location_prefs`, `LocationPreferencesStore` / `SharedPreferencesLocationPreferencesStore`), mirroring `SignalsPreferencesStore` and `AutocompletePreferencesStore`:

| Preference Key       | Type      | Default                                 | Behavior                                                                                                                                                                                         |
| -------------------- | --------- | --------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `offline_only`       | `Boolean` | `false`                                 | When `true`, blocks every `NominatimGeocodingClient` request (`OsmGeocodingResult.Disabled`) and hides online search triggers in `LocationPickerSheet` and `SavedPlaceEditorSheet`.              |
| `geocoding_base_url` | `String`  | `"https://nominatim.openstreetmap.org"` | Custom Nominatim-compatible HTTPS endpoint validated via `requireHttpsUrl(url, allowQuery = false)` (rejects HTTP, credentials, fragments, queries), with a one-tap **Reset to default** button. |

- **Storage reset cleanup:** `AppContainer.storage.wipe` MUST call `locationPreferencesStore.clear()` so a user-confirmed reset clears location preferences alongside `signalsPreferencesStore`, `autocompletePreferencesStore`, and encrypted `saved_places`.
- **Zero sensitive data in `SharedPreferences`:** `morsel_location_prefs` MUST NEVER store any saved place labels, addresses, coordinates, recent places, or search queries.

---

## 6. Privacy, Security & Device Support Checklist

1. **Manifest permissions unchanged:** Uses only the existing optional `INTERNET`, `ACCESS_COARSE_LOCATION`, and `ACCESS_FINE_LOCATION` permissions (`required="false"` on all `<uses-feature android:name="android.hardware.location*" />`). `ACCESS_BACKGROUND_LOCATION` and `ACCESS_MEDIA_LOCATION` remain strictly forbidden and audited by `verifyReleaseManifestPrivacy`.
2. **Cameraless / GPS-less / offline devices:** On devices without location hardware or without internet access, **Settings → Locations** and `LocationPickerSheet` work seamlessly for label-only places, manual addresses, saved places, and recent places with zero crashes or blocking spinners.
3. **Keyboard & recents isolation:** Every text field in `LocationPickerSheet`, `LocationsSettingsScreen`, and `SavedPlaceEditorSheet` MUST be wrapped in `IncognitoTextInput` (`IME_FLAG_NO_PERSONALIZED_LEARNING`, `IMPORTANT_FOR_AUTOFILL_NO`).
4. **Accessibility:** All cards, chips, switches, delete buttons, and sheet controls MUST maintain `>= 48.dp` touch targets, `>= 4.5:1` contrast, proper TalkBack headings/custom actions, and clean wrapping at `200%` font scale on `320×640` screens.

---

## 7. Phased Implementation Plan & Verification

### Phase 1 — Persistent Location Preferences & Undo Restore

1. Add `LocationPreferencesStore` (`morsel_location_prefs`) and wire `AppContainer.osmSettings` + `NominatimGeocodingClient` to observe it reactively, clearing it inside `storage.wipe`.
2. Extend `SavedPlaceRepository` with `deleteSavedPlaceReturning(placeId): SavedPlace?` (or return `SavedPlace?` from `deleteSavedPlace`) and `restoreSavedPlace(place: SavedPlace)` for full Undo support.
3. Add JVM unit tests for `LocationPreferencesStore` (URL validation, default fallback, offline toggle, clear) and `SavedPlaceRepository` restore/duplicate checks.

### Phase 2 — Settings → Locations Screen & Saved Place Editor

1. Add `LocationsSettingsRoute` in [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt), wire it in [`MorselApp.kt`](../apps/android/app/src/main/java/fyi/morsel/MorselApp.kt), [`SettingsDestination.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsDestination.kt), [`SettingsScreen.kt`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt), and [`ReminderDestinationResolver.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/ReminderDestinationResolver.kt).
2. Implement `LocationsSettingsViewModel`, `LocationsSettingsDestination`, `LocationsSettingsScreen`, and `SavedPlaceEditorSheet` (label + starter chips + optional manual address / OSM lookup / one-shot GPS + offline-only toggle + custom HTTPS server dialog + delete/Undo), plus `@PreviewLightDark` previews.
3. Add `LocationsSettingsViewModelTest` covering create (label-only and labeled OSM place preserving custom label), edit, duplicate prevention, delete + Undo, offline-only toggle, and custom HTTPS server validation/reset.

### Phase 3 — Picker Custom-Label Polish, ATF UI Tests & Docs Sync

1. Update `LocationPickerViewModel` so OSM/reverse-geocoded results matching an existing `SavedPlace` by `PlaceKey` surface the saved custom label cleanly, and hide online search triggers cleanly when `offlineOnly` is enabled.
2. Add ATF-enabled instrumented UI tests (`LocationsSettingsUiTest` on `ci36`) covering: creating a label-only `"Home"` place, attaching an OSM place to a custom `"Work"` label, editing and deleting with Undo, toggling offline-only mode, verifying `LocationPickerSheet` reflects saved labels immediately, and checking `200%` font scale.
3. Extend [`EncryptedStorageAndroidTest`](../apps/android/app/src/androidTest/java/fyi/morsel/data/EncryptedStorageAndroidTest.kt) to verify `morsel_location_prefs` is cleared on reset and zero plaintext place labels leak into `morsel.db`, `shared_prefs/`, or `filesDir`.
4. Update [`routing.md`](./routing.md) to include `LocationsSettingsRoute` in the route map and table.
