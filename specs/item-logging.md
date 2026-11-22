# Item Logging Specification

## 1. Purpose, Scope, and Principles

This specification defines the target item-logging architecture for **Morsel** (`fyi.morsel`), a minimalist, privacy-focused, offline-first Material 3 Android application targeting `minSdk = 34` (Android 14+).

It generalizes Morsel's v1 meal-logging flow into a unified **item log** that supports:

- **Food** (meals and snacks — preserving all existing v1 capabilities, with an optional **Meal Origin** tag: `Home made`, `Pre-made`, `Takeout`, or `Dining out`),
- **Drinks** (liquids — keeping the same lightweight text + optional photo model as food), and
- **Optional Locations** powered by **OpenStreetMap (OSM)** with offline-first fallbacks and opt-in foreground GPS.

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Minimalist parity between food and drinks:** Food and drinks share one simple core shape — item type, text description, consumed-at timestamp, optional photos (0–5), and optional location (with an optional meal origin tag for food). Morsel MUST NOT introduce calorie counting, macro databases, volume/hydration targets, or mandatory metadata fields.
2. **Fast, low-friction capture:** Logging an item MUST take minimal taps. Photos, time overrides, meal origin, and locations are strictly optional, and users can switch an item between food and drink at any time before or after saving.
3. **Offline-first by default:** Viewing the log, creating, editing, and deleting food or drink items, attaching photos, entering manual place names, and reusing saved or recent places MUST work completely offline without errors or spinners.
4. **Explicit, user-triggered OpenStreetMap networking:** Network requests to OpenStreetMap services (geocoding, reverse geocoding, map tiles) and one-shot foreground GPS reads MUST occur only on explicit user action inside the location picker — never in the background, never on app launch, and never by extracting EXIF GPS from photos.
5. **Encrypted at rest, minimal in transit:** All persisted items, photos, drafts, and saved places MUST conform to [`on-device-encryption.md`](./on-device-encryption.md). Network requests MUST NOT transmit item descriptions, timestamps, photos, cookies, or tracking identifiers.
6. **Lossless schema evolution:** Existing v1 `meals`, `meal_photos`, and `meal_drafts` records MUST migrate deterministically into the v2 item schema with zero data loss.

---

## 2. Domain Model

### Item Types

Every logged entry is a `LogItem` tagged with an `ItemType`:

| `ItemType` | Stored Value | Purpose                                                                |
| ---------- | ------------ | ---------------------------------------------------------------------- |
| `FOOD`     | `"FOOD"`     | Meals, snacks, and other eaten items (all existing v1 meal entries).   |
| `DRINK`    | `"DRINK"`    | Liquids such as water, coffee, tea, juice, smoothies, or other drinks. |

`ItemType` MUST be persisted using its stable string name (`"FOOD"`, `"DRINK"`), never its enum ordinal.

### Meal Origin (Optional, Food Only)

`FOOD` items MAY carry an optional `MealOrigin` tag indicating how the meal was prepared or obtained:

| `MealOrigin` | Stored Value   | Display Label | Typical Meaning                                            |
| ------------ | -------------- | ------------- | ---------------------------------------------------------- |
| `HOMEMADE`   | `"HOMEMADE"`   | `Home made`   | Cooked or assembled from ingredients at home.              |
| `PRE_MADE`   | `"PRE_MADE"`   | `Pre-made`    | Packaged, frozen, deli, or ready-to-eat store-bought meal. |
| `TAKEOUT`    | `"TAKEOUT"`    | `Takeout`     | Restaurant or cafe food ordered to go or delivered.        |
| `DINING_OUT` | `"DINING_OUT"` | `Dining out`  | Eaten at a restaurant, cafe, bar, or food hall.            |

- `MealOrigin` MUST be persisted using its stable string name (`"HOMEMADE"`, `"PRE_MADE"`, `"TAKEOUT"`, `"DINING_OUT"`), never its enum ordinal.
- `mealOrigin` MUST default to `null` (unset) on new items and migrated historical rows.
- **No silent inference:** Morsel MUST NEVER silently infer or overwrite `mealOrigin` from GPS coordinates, `SavedPlace`, or item descriptions; it is always explicitly selected by the user.

### Core Entities

```text
LogItem
├── id: Long                    (local autoincrement PK)
├── uuid: String                (stable UUIDv4 generated on creation)
├── type: ItemType              (FOOD | DRINK)
├── mealOrigin: MealOrigin?     (optional; FOOD only; null for DRINK)
├── description: String         (required, trimmed, non-blank)
├── consumedAt: Instant         (UTC epoch millis; defaults to creation time)
├── location: ItemLocation?     (optional immutable place snapshot)
├── createdAt: Instant          (UTC epoch millis)
├── updatedAt: Instant          (UTC epoch millis)
└── photos: List<ItemPhoto>     (0..5 ordered encrypted photos)

ItemLocation (snapshot attached to a LogItem)
├── label: String               (required, trimmed, non-blank display name)
├── address: String?            (optional concise locality / street subtitle)
├── latitude: Double?           (WGS84 [-90.0, 90.0]; paired with longitude)
├── longitude: Double?          (WGS84 [-180.0, 180.0]; paired with latitude)
├── osmType: OsmElementType?    (NODE | WAY | RELATION; paired with osmId)
├── osmId: Long?                (positive OSM element ID; paired with osmType)
└── source: LocationSource      (OSM_SEARCH | OSM_MAP_PIN | SAVED_PLACE | MANUAL | CURRENT_LOCATION)

SavedPlace (reusable offline favorite)
├── id: Long
├── label: String               (required, trimmed, non-blank)
├── address: String?
├── latitude: Double?
├── longitude: Double?
├── osmType: OsmElementType?
├── osmId: Long?
├── createdAt: Instant
└── updatedAt: Instant
```

### Domain Invariants

1. **Description:** `description.trim()` MUST be non-empty for both `FOOD` and `DRINK` items.
2. **Photos:** An item MAY have between `0` and `5` (`MAX_PHOTOS_PER_ITEM = 5`) photos with unique, non-blank filenames and contiguous zero-based `position` values (`0 .. photos.lastIndex`).
3. **Stable UUID:** Every item MUST be assigned a random UUIDv4 at creation that remains immutable across edits, undo/restore, and `.morsel` export/import deduplication.
4. **Location snapshot semantics:** Attaching a location from OSM or `SavedPlace` MUST copy a snapshot onto the `LogItem`. Editing or deleting a `SavedPlace` later MUST NOT alter historical log entries, and deleting a `LogItem` MUST leave no orphaned location record behind.
5. **Location field pairing:**
   - `label.trim()` MUST be non-empty whenever `location != null`.
   - `address`, if present and blank after trimming, MUST be normalized to `null`.
   - `latitude` and `longitude` MUST either both be `null` (manual text-only place, e.g., `"Home"`) or both be finite numbers with `latitude in -90.0..90.0` and `longitude in -180.0..180.0`.
   - `osmType` and `osmId` MUST either both be `null` or both be non-null with `osmId > 0`.
   - Whenever `osmType != null`, both `latitude` and `longitude` MUST be non-null.
6. **Meal origin scope:** `mealOrigin` is optional (`null` by default) for `ItemType.FOOD` and MUST be normalized to `null` when persisting an `ItemType.DRINK`.

### Unsaved Drafts

`ItemDraft` extends v1's `MealDraft` so unsaved edits survive process death (common when switching to the System Photo Picker or returning from a permission prompt) without storing plaintext in Android `SavedStateHandle` bundles:

- `ItemDraft` MUST store `id` (opaque UUID), `itemId` (`null` for new items), `type`, optional `mealOrigin`, `description`, `consumedAt`, `initialConsumedAt`, optional `location` fields, and `updatedAt` inside the encrypted SQLCipher database.
- `SavedStateHandle` MUST store only the opaque `draftId` and encrypted photo filenames (`<uuid>.enc`), never plaintext descriptions, timestamps, meal origin tags, place names, or coordinates.

---

## 3. Encrypted Database Schema & Migration

All structured item, photo, draft, and saved-place data MUST reside in the SQLCipher-encrypted Room database (`databases/morsel.db`) configured per [`on-device-encryption.md`](./on-device-encryption.md) Section 4.

### Target Schema (`version = 2`)

#### `items` (replaces `meals`)

| Column               | SQLite Type | Constraints / Notes                                                                              |
| -------------------- | ----------- | ------------------------------------------------------------------------------------------------ |
| `id`                 | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                             |
| `uuid`               | `TEXT`      | `NOT NULL`, `UNIQUE` (`idx_items_uuid`)                                                          |
| `type`               | `TEXT`      | `NOT NULL DEFAULT 'FOOD'` (`'FOOD'` or `'DRINK'`)                                                |
| `meal_origin`        | `TEXT`      | Nullable (`'HOMEMADE'`, `'PRE_MADE'`, `'TAKEOUT'`, `'DINING_OUT'`; added via additive migration) |
| `description`        | `TEXT`      | `NOT NULL`                                                                                       |
| `consumed_at`        | `INTEGER`   | `NOT NULL`, indexed (`idx_items_consumed_at`)                                                    |
| `location_label`     | `TEXT`      | Nullable                                                                                         |
| `location_address`   | `TEXT`      | Nullable                                                                                         |
| `location_latitude`  | `REAL`      | Nullable                                                                                         |
| `location_longitude` | `REAL`      | Nullable                                                                                         |
| `location_osm_type`  | `TEXT`      | Nullable (`'NODE'`, `'WAY'`, `'RELATION'`)                                                       |
| `location_osm_id`    | `INTEGER`   | Nullable                                                                                         |
| `location_source`    | `TEXT`      | Nullable (`'OSM_SEARCH'`, `'OSM_MAP_PIN'`, `'SAVED_PLACE'`, `'MANUAL'`, `'CURRENT_LOCATION'`)    |
| `created_at`         | `INTEGER`   | `NOT NULL`                                                                                       |
| `updated_at`         | `INTEGER`   | `NOT NULL`                                                                                       |

Additional indices:

- `idx_items_type_consumed_at(type, consumed_at)` to support filtered timeline queries without full table scans.
- `idx_items_origin_consumed_at(meal_origin, consumed_at)` (added alongside `meal_origin`) to support origin-filtered queries and SMART goals without full table scans.

#### `item_photos` (replaces `meal_photos`)

| Column       | SQLite Type | Constraints / Notes                                                       |
| ------------ | ----------- | ------------------------------------------------------------------------- |
| `id`         | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                      |
| `item_id`    | `INTEGER`   | `NOT NULL`, `FOREIGN KEY(item_id) REFERENCES items(id) ON DELETE CASCADE` |
| `file_name`  | `TEXT`      | `NOT NULL`, `UNIQUE`                                                      |
| `position`   | `INTEGER`   | `NOT NULL`, `UNIQUE(item_id, position)`                                   |
| `created_at` | `INTEGER`   | `NOT NULL`                                                                |

Index: `idx_item_photos_item_id(item_id)`.

#### `item_drafts` (replaces `meal_drafts`)

| Column                | SQLite Type | Constraints / Notes                                |
| --------------------- | ----------- | -------------------------------------------------- |
| `id`                  | `TEXT`      | `PRIMARY KEY NOT NULL` (draft UUID)                |
| `item_id`             | `INTEGER`   | Nullable (`NULL` for new items)                    |
| `type`                | `TEXT`      | `NOT NULL DEFAULT 'FOOD'`                          |
| `meal_origin`         | `TEXT`      | Nullable (added via additive migration)            |
| `description`         | `TEXT`      | `NOT NULL`                                         |
| `consumed_at`         | `INTEGER`   | `NOT NULL`                                         |
| `initial_consumed_at` | `INTEGER`   | `NOT NULL`                                         |
| `location_label`      | `TEXT`      | Nullable                                           |
| `location_address`    | `TEXT`      | Nullable                                           |
| `location_latitude`   | `REAL`      | Nullable                                           |
| `location_longitude`  | `REAL`      | Nullable                                           |
| `location_osm_type`   | `TEXT`      | Nullable                                           |
| `location_osm_id`     | `INTEGER`   | Nullable                                           |
| `location_source`     | `TEXT`      | Nullable                                           |
| `updated_at`          | `INTEGER`   | `NOT NULL`, indexed (`idx_item_drafts_updated_at`) |

#### `saved_places`

| Column       | SQLite Type | Constraints / Notes                                 |
| ------------ | ----------- | --------------------------------------------------- |
| `id`         | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                |
| `label`      | `TEXT`      | `NOT NULL`                                          |
| `address`    | `TEXT`      | Nullable                                            |
| `latitude`   | `REAL`      | Nullable                                            |
| `longitude`  | `REAL`      | Nullable                                            |
| `osm_type`   | `TEXT`      | Nullable                                            |
| `osm_id`     | `INTEGER`   | Nullable                                            |
| `created_at` | `INTEGER`   | `NOT NULL`                                          |
| `updated_at` | `INTEGER`   | `NOT NULL`, indexed (`idx_saved_places_updated_at`) |

### Room Migration (`1 -> 2`)

The `Migration(1, 2)` implementation MUST run atomically inside Room's migration transaction:

1. Create `items`, `item_photos`, `item_drafts`, and `saved_places` with their exact constraints and indexes.
2. Copy every row from `meals` into `items`, preserving `id`, `description`, `created_at`, and `updated_at`, mapping `eaten_at` to `consumed_at`, setting `type = 'FOOD'`, setting all `location_*` columns to `NULL`, and generating a unique RFC 4122 UUIDv4 string for `uuid`.
3. Copy every row from `meal_photos` into `item_photos`, preserving `id`, `meal_id` -> `item_id`, `file_name`, `position`, and `created_at`.
4. Copy any rows from `meal_drafts` into `item_drafts`, mapping `meal_id` -> `item_id`, `eaten_at` -> `consumed_at`, `initial_eaten_at` -> `initial_consumed_at`, `type = 'FOOD'`, and `location_* = NULL`.
5. Drop `meal_photos`, `meal_drafts`, and `meals`.

Destructive fallback migrations (`fallbackToDestructiveMigration`) MUST NOT be enabled. Room schema JSON snapshots (`app/schemas/fyi.morsel.data.db.MorselDatabase/1.json`, `2.json`, and subsequent schema versions) MUST be committed and verified by automated migration tests.

### Additive Meal Origin Migration (`MIGRATION_<V>_<V+1>`)

Because `version = 2` is already deployed without `meal_origin`, adding `meal_origin` MUST use an additive, lossless Room migration:

1. `ALTER TABLE items ADD COLUMN meal_origin TEXT` (existing rows remain `NULL`).
2. `CREATE INDEX IF NOT EXISTS idx_items_origin_consumed_at ON items (meal_origin, consumed_at)`.
3. `ALTER TABLE item_drafts ADD COLUMN meal_origin TEXT` (existing drafts remain `NULL`).

### Repository & Transactional Rules

- `createItem`, `updateItem`, `deleteItem`, and `restoreItem` MUST execute inside a single database transaction, discarding any associated `draftId` in the same transaction so a saved or deleted draft cannot linger.
- `updateItem` MUST leave `item_photos` rows untouched when the ordered filename list is unchanged and MUST return `removedPhotoFileNames` so the caller deletes removed encrypted photo files on an application-scoped I/O coroutine.
- `deleteItem` MUST return the complete deleted `LogItem` (including `uuid`, `type`, `location`, and ordered `photos`) for Undo restoration. Encrypted photo files on disk MUST be deleted only after the Undo snackbar is dismissed or superseded by a newer deletion.
- Recent locations MUST be queried locally from `items` where `location_label IS NOT NULL`, deduplicated by `(location_osm_type, location_osm_id)` when present or by case-folded `(location_label, rounded latitude, rounded longitude)` otherwise, ordered by most recent `consumed_at DESC`, and capped (e.g., 10 results).
- Abandoned drafts untouched for more than 24 hours (`ABANDONED_DRAFT_MIN_AGE`) and unreferenced encrypted photo files older than 24 hours MUST continue to be swept at startup.

---

## 4. User Flows & Material 3 UX

### Navigation Routes

```text
LogRoute
├── CaptureRoute(itemType: ItemType = FOOD, maxPhotos: Int = 5, returnToEditor: Boolean = false)
└── EditorRoute(itemId: Long? = null, initialItemType: ItemType = FOOD, initialPhotoFileNames: List<String> = emptyList())
      └── LocationPicker (modal bottom sheet over the editor, scoped to the editor's back stack entry)
```

### Log Screen (Timeline)

1. **Grouping & ordering:** Items are displayed in reverse chronological order (`consumed_at DESC, created_at DESC, id DESC`), grouped by local calendar day with sticky headers (`Today`, `Yesterday`, or locale-formatted date). Timezone and date changes while the app is running MUST immediately recompute headers and day buckets.
2. **Type filter (unobtrusive):**
   - When the log contains both `FOOD` and `DRINK` items, a compact filter row (`All`, `Food`, `Drinks`) SHOULD appear above the list so the user can focus on one type without cluttering single-type logs.
   - Clearing the filter or having an empty filtered view MUST show a clear empty-filter message rather than the first-run empty state.
3. **Item row layout:**
   - **Thumbnail (optional):** Preserves v1's `56.dp` rounded thumbnail with `+N` extra-photo badge when photos are attached.
   - **Type indicator:** A subtle, consistent Material icon (e.g., food vs. drink glyph) distinguishing food from drinks at a glance without adding visual noise.
   - **Description:** Up to 3 lines with ellipsis.
   - **Metadata line:** Short local time (`12:30 PM`), followed by `· <mealOrigin>` when set (e.g., `Dining out`) and `· <location.label>` (single-line truncated with ellipsis) when a location is attached.
4. **Delete & Undo:**
   - Swipe end-to-start (plus a TalkBack custom action) deletes the item and shows an **Undo** snackbar (`"Meal deleted"` / `"Drink deleted"` or `"Item deleted"`).
   - Tapping **Undo** restores the complete `LogItem` (including `id`, `uuid`, `type`, `location`, and photos).
   - Editor-to-log delete handoff MUST NOT serialize plaintext item content (`description`, `location`) into Android `Bundle` / `rememberSaveable` IPC state (see Section 6).
5. **Fast Logging Entry Points (FAB):**
   - **Primary action:** An expandable Material 3 FAB menu or dual quick-entry control supporting both **Log food** and **Log drink** without adding extra navigation screens:
     - **Log food:** Preserves the fast v1 photo-first flow — opens `CaptureScreen(itemType = FOOD)` to snap up to 5 photos, pick from the System Photo Picker, or tap **Skip photo** to go straight to `EditorScreen(initialItemType = FOOD)`.
     - **Log drink:** Opens `EditorScreen(initialItemType = DRINK)` directly with the description input focused so a user can type `"Water"` or `"Oat milk latte"` and tap **Save** in seconds. Adding photos remains one tap away inside the editor via **Take photo** and **Choose photo**.
   - If the device has no camera or `photoStore` is unavailable, **Log food** opens `EditorScreen(initialItemType = FOOD)` directly.

### Capture Screen

Preserves all v1 requirements:

- Optional `CAMERA` permission requested at runtime with a graceful fallback offering **Allow camera**, **Open settings** (when permanently denied), **Gallery** (System Photo Picker, zero storage permissions), and **Skip photo**.
- CameraX captures JPEGs strictly into memory (`ImageCapture.OnImageCapturedCallback`), with EXIF/GPS stripping and Tink streaming encryption per [`on-device-encryption.md`](./on-device-encryption.md) Section 5.
- Supports up to `5` total photos per item (respecting `remainingSlots` when launched from the editor with `returnToEditor = true`).
- Cancelling or tapping **Skip photo** deletes any uncommitted photos captured during that session.

### Editor Screen (Create & Edit)

The editor is unified across both food and drinks and preserves v1's single-column responsive layout (`MaxContentWidth` centered inside the scroll container):

1. **Item Type Selector:**
   - A Material 3 connected button group (`ToggleButton` with `ButtonGroupDefaults.connectedLeadingButtonShapes()` / `connectedTrailingButtonShapes()` and `ButtonGroupDefaults.ConnectedSpaceBetween`, using single-choice `Role.RadioButton` semantics) with **Food** and **Drink** options.
   - Switching type updates contextual labels and placeholders (e.g., `"What did you eat?"` / `"Eaten at"` vs. `"What did you drink?"` / `"Drunk at"`), preserves all entered fields (description, photos, timestamp, location), and marks `hasUnsavedChanges = true`.
2. **Photos Section:**
   - Identical to v1: horizontal thumbnail strip (`Photos (N/5)`), tap thumbnail for full-screen encrypted photo preview, remove button per photo, and **Take photo** / **Choose photo** actions while `remainingPhotoSlots > 0`.
3. **Description Field:**
   - Wrapped in `IncognitoTextInput` (`IME_FLAG_NO_PERSONALIZED_LEARNING`, `IMPORTANT_FOR_AUTOFILL_NO`), sentence capitalization, multi-line (`minLines = 4`).
   - Auto-focused once on initial entry for new items (never re-focused after configuration change).
4. **Consumed-At Timestamp:**
   - `AssistChip` showing relative/formatted date and time (`Today · 12:30 PM`, `Yesterday · 8:15 AM`, or formatted date + time).
   - Tapping opens Material 3 `DatePickerDialog` followed by `TimePicker` (respecting system 12/24-hour format).
5. **Meal Origin Section (Food only, optional):**
   - Shown only when `itemType == ItemType.FOOD`.
   - A compact, horizontally scrollable row of 4 single-select Material 3 `FilterChip`s (`Home made`, `Pre-made`, `Takeout`, `Dining out`), each meeting `48.dp` minimum touch-target height.
   - Tapping the already-selected chip clears `mealOrigin` back to `null`.
   - Switching `FOOD -> DRINK` hides the row (preserving the draft value in case the user toggles back before saving, and normalizing `mealOrigin = null` on save for `DRINK`).
6. **Location Section:**
   - **Empty state:** `AssistChip` (**Add location**) that opens the Location Picker.
   - **Attached state:** Compact card/chip displaying `location.label`, optional `location.address` subtitle, a tap target to open the Location Picker pre-centered on the current location, and a trailing **Remove location** icon button.
   - **Optional favorite toggle:** Users MAY save an attached location to `SavedPlaces` (or remove it) from the Location Picker so frequently visited spots (home, work, favorite cafés) are available in one tap offline.
   - **Optional external map view:** In edit/detail mode, if coordinates are present, the user MAY explicitly tap **Open in maps** to fire a standard `geo:<lat>,<lon>?q=<lat>,<lon>(<label>)` intent to an installed maps app (never invoked automatically).
7. **Metadata, Save & Discard:**
   - Edit mode displays `Created <datetime> · Edited <datetime>`.
   - `hasUnsavedChanges` MUST compare `type`, `mealOrigin` (normalized to `null` for `DRINK`), trimmed `description`, `consumedAt`, ordered `photoFileNames`, and `location` against the initial baseline.
   - Navigating back with unsaved changes prompts a discard confirmation dialog; confirming deletes the encrypted draft and any uncommitted photo files.
   - **Save** is enabled whenever `!isLoading && !isSaving && !isImportingPhoto && description.isNotBlank()`.

---

## 5. OpenStreetMap Location Integration

Morsel uses an **offline-first hybrid architecture** for OpenStreetMap locations: local places and manual labels always work without network access, while OpenStreetMap search, reverse geocoding, and interactive map tiles are invoked strictly on demand inside the Location Picker.

### Location Picker Capabilities

When the user taps **Add location** (or edits an existing location), the Location Picker presents four seamless ways to choose a place:

1. **Saved & Recent Places (offline, instant):**
   - Listed immediately with zero network traffic: user-pinned `SavedPlaces` first, followed by deduplicated recent item locations from the encrypted database.
   - Tapping any entry selects a fresh snapshot immediately and returns to the editor.
2. **Manual Place Name (offline, instant):**
   - Typing in the search field (wrapped in `IncognitoTextInput`) always offers a one-tap **"Use '<query>' as location"** action that attaches a `LocationSource.MANUAL` snapshot (`latitude = null`, `longitude = null`, `osmType = null`, `osmId = null`).
   - Users can therefore log `"Home"` or `"Office kitchen"` without ever making a network call or storing coordinates.
3. **OpenStreetMap Place Search (explicit online lookup):**
   - Submitting the search query (via IME Search action or explicit **Search** button — NOT live keystroke-by-keystroke autocomplete against Nominatim) queries the configured OSM geocoding endpoint.
   - Results display concise `label` (POI name or primary street/place name), `address` (compact neighborhood/city/region), and optional approximate distance when a one-shot GPS fix was taken during this picker session.
   - Selecting a result attaches an `ItemLocation` with `source = OSM_SEARCH`, coordinates, and `osmType`/`osmId` (when returned by the API).
4. **Interactive OSM Map & Pin Drop (explicit online map):**
   - An expandable or split-pane interactive OpenStreetMap canvas allows panning, zooming, and dropping/repositioning a pin at exact coordinates.
   - When the user confirms a dropped pin:
     - If online lookup is enabled, the user MAY trigger reverse geocoding (explicit **Look up place** button or pin-settle lookup) to populate a human-readable `label`, `address`, and `osmType`/`osmId`.
     - If offline or if reverse geocoding returns no named feature, the user MAY type a custom label or accept formatted coordinates (e.g., `"37.7749, -122.4194"`) with `source = OSM_MAP_PIN`.
   - Map rendering MUST use an open-source, Google-Play-Services-free renderer (e.g., **MapLibre Native Android** with OpenStreetMap-derived vector tiles or a lightweight Compose HTTPS tile view) with zero proprietary tracking SDKs.

### Opt-In One-Shot Foreground Device Location

1. **Explicit trigger only:** Device location MUST NEVER be read automatically when opening Morsel, capturing photos, opening the editor, or opening the Location Picker. It MUST only be requested when the user explicitly taps **Use current location** inside the Location Picker.
2. **Platform API (no Play Services):** Location fixes MUST use Android's built-in `LocationManager.getCurrentLocation(...)` (API 30+, supported natively on `minSdk = 34`) rather than Google Play Services (`play-services-location`).
3. **Runtime permissions:**
   - Request `ACCESS_COARSE_LOCATION` and `ACCESS_FINE_LOCATION` together on demand.
   - Approximate-only grants (`ACCESS_COARSE_LOCATION` without `ACCESS_FINE_LOCATION`) MUST be supported cleanly without nagging the user to upgrade to precise location.
   - `ACCESS_BACKGROUND_LOCATION` MUST NEVER be declared or requested.
4. **Bounded lifecycle:**
   - Each tap requests a single one-shot fix with a strict timeout (e.g., `10` seconds) and a `CancellationSignal` tied to the Location Picker's lifecycle so navigating away cancels the hardware request immediately.
   - The fix centers the map and enables an optional reverse-geocode / nearby OSM search; it is NOT persisted anywhere unless the user selects and saves a location on the item.
   - Selecting the fix attaches an `ItemLocation` with `source = CURRENT_LOCATION`: the reverse-geocoded place when one is found, otherwise the coordinates themselves, rounded to the fix precision (`5` decimals for fine, `4` for approximate).
5. **No photo EXIF GPS extraction:** Consistent with [`on-device-encryption.md`](./on-device-encryption.md) Section 5, photo capture and gallery import MUST continue stripping all EXIF/GPS metadata in memory without reading, prompting for, or storing GPS coordinates from photos.

### OpenStreetMap Provider Abstraction, Policies & Custom Endpoints

Morsel MUST isolate all OSM network access behind clean interfaces (`OsmGeocodingClient` and `OsmTileConfig`) so endpoints are testable, policy-compliant, and user-configurable:

- **Default Geocoding Protocol (Nominatim-compatible):**
  - Forward search: `GET /search?q=<query>&format=jsonv2&addressdetails=1&limit=10` (optionally biased with `viewbox` when the user has positioned the map, without hard-excluding global results).
  - Reverse geocode: `GET /reverse?lat=<lat>&lon=<lon>&format=jsonv2&addressdetails=1&zoom=18` (using `zoom=14` when only coarse location was granted).
  - **Rate limiting:** Client-side throttle MUST enforce at most `1` request per second (`>= 1000 ms` between requests) against default public Nominatim endpoints, cancelling superseded in-flight queries and honoring HTTP `429` / `Retry-After` responses.
  - **Coordinate precision in transit:** Reverse-geocode requests SHOULD round coordinates to `5` decimal places (~1.1 m) for fine fixes and `4` decimal places (~11 m) for coarse fixes.
  - **User-Agent:** Every OSM geocoding and tile request MUST send a descriptive, non-identifying `User-Agent` header in the form `Morsel/<versionName> (https://morsel.fyi)` as required by the OpenStreetMap Foundation Usage Policy.
  - **Language:** Requests MAY send `Accept-Language` derived from the device locale so place labels render in the user's preferred language.
- **Map Tile / Style Source:**
  - Default map tiles MUST use an OpenStreetMap-based source whose usage policy permits mobile app clients (e.g., an OpenStreetMap vector tile service such as OpenFreeMap or a dedicated Morsel/self-hosted style endpoint) rather than scraping `tile.openstreetmap.org` in violation of OSMF tile usage limits.
- **Custom Endpoints & Offline-Only Switch (Settings):**
  - Users SHOULD be able to configure custom HTTPS geocoding (Nominatim or Photon) and map style/tile URLs (e.g., a self-hosted instance).
  - Users MUST be able to enable **"Offline-only locations"** in Settings, which hard-blocks all OSM HTTP requests and map tile fetches so the Location Picker operates strictly on Saved Places, Recent Locations, and Manual Labels.
- **Mandatory Attribution (ODbL):**
  - Whenever OSM map tiles or OSM geocoding results are shown, the UI MUST display `© OpenStreetMap contributors` prominently (and link to `https://www.openstreetmap.org/copyright` on explicit tap).

### Response Normalization & Validation

- Raw Nominatim/Photon responses MUST be parsed defensively and distilled into a concise `ItemLocation`:
  - `label`: Prefer POI `name` (e.g., `"Tartine Bakery"`), falling back to street/house number or locality, never dumping raw 8-segment comma-separated administrative strings into `label`.
  - `address`: Compact 1–3 part locality summary (e.g., `"Mission District, San Francisco"`).
  - Validate coordinates are finite and in range (`[-90, 90]`, `[-180, 180]`), and map `osm_type` (`node`/`way`/`relation`) + positive `osm_id` strictly, rejecting malformed items.
- Network timeouts (e.g., `10s` connect / `10s` read) and maximum response body sizes (e.g., `1 MiB` for geocoding JSON) MUST be bounded to prevent memory exhaustion from hostile or misconfigured endpoints.

---

## 6. Privacy, Security & Encryption Alignment

Adding opt-in OpenStreetMap lookups and one-shot foreground GPS requires targeted, tightly bounded amendments to [`on-device-encryption.md`](./on-device-encryption.md) Section 8 and Section 10 while keeping every data-at-rest guarantee intact.

### Manifest & Permission Amendments

| Permission                                            | Status        | Scope & Constraint                                                                  |
| ----------------------------------------------------- | ------------- | ----------------------------------------------------------------------------------- |
| `android.permission.CAMERA`                           | Allowed       | Optional (`android:required="false"`); requested only on camera capture.            |
| `android.permission.INTERNET`                         | Allowed       | Used exclusively by explicit OSM search, reverse geocode, and map tiles in Picker.  |
| `android.permission.ACCESS_COARSE_LOCATION`           | Allowed       | Optional runtime permission; requested only when tapping **Use current location**.  |
| `android.permission.ACCESS_FINE_LOCATION`             | Allowed       | Optional runtime permission; approximate-only grant MUST still work.                |
| `fyi.morsel.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Allowed       | AndroidX-generated internal permission.                                             |
| `android.permission.ACCESS_NETWORK_STATE`             | **Removed**   | Explicitly stripped (`tools:node="remove"`); offline handling catches I/O failures. |
| `android.permission.ACCESS_BACKGROUND_LOCATION`       | **Forbidden** | MUST NEVER be declared or requested.                                                |
| `android.permission.ACCESS_MEDIA_LOCATION`            | **Forbidden** | MUST NEVER be declared; photo EXIF GPS remains stripped unconditionally.            |
| Storage / media / telemetry permissions               | **Forbidden** | `READ_MEDIA_*`, `READ_EXTERNAL_STORAGE`, `AD_ID`, etc. MUST fail build audit.       |

### Network Security & Zero-Leakage Controls

1. **HTTPS-only transport:** `AndroidManifest.xml` MUST reference a `res/xml/network_security_config.xml` setting `cleartextTrafficPermitted="false"` globally so all OSM requests and tile fetches require TLS.
2. **Zero unsolicited traffic:** Launching the app, scrolling the log, taking/importing photos, editing item text or timestamps, and saving/deleting items MUST produce zero network requests.
3. **Zero plaintext disk caching of locations or tiles:**
   - HTTP clients used for OSM MUST disable response caches and cookie storage (`useCaches = false`, no `HttpResponseCache` or `CookieHandler` installed, or the OkHttp equivalents), and MUST NOT follow redirects.
   - Map tile and geocoding response caches MUST be **in-memory only** (bounded LRU) and MUST be evicted when the app moves to the background (`ProcessLifecycleOwner` `ON_STOP` / `onTrimMemory(TRIM_MEMORY_UI_HIDDEN)`), matching Morsel's Coil memory-only image cache policy.
   - Search queries typed into the Location Picker MUST NOT be persisted to disk or logged.
4. **No plaintext IPC leakage in Undo or Drafts:**
   - `SavedStateHandle` MUST hold only opaque `draftId` and encrypted photo filenames.
   - The editor-to-log Undo handoff (currently `DeletedMealSaver` in `MorselApp.kt`) MUST NOT serialize plaintext `description` or `location` into `Bundle` / `rememberSaveable`. Instead, pending deletion handoff SHOULD stay in an in-memory application/session holder or a short-lived encrypted database table/flag cleared once Undo finishes.
5. **No sensitive logging:** Release builds MUST strip logging and MUST NEVER log item descriptions, place labels, addresses, coordinates, search queries, or OSM request URLs.
6. **OS backup & screen hardening unchanged:** `allowBackup="false"`, full `data_extraction_rules.xml` domain exclusions, `setRecentsScreenshotEnabled(false)`, and `IncognitoTextInput` on both item description and location search/manual inputs remain mandatory.

---

## 7. Portable Encrypted Export & Import (`.morsel` Format)

To stay aligned with [`on-device-encryption.md`](./on-device-encryption.md) Section 7, the encrypted JSON manifest inside `.morsel` archives MUST advance to `schemaVersion = 2`:

```json
{
  "schemaVersion": 2,
  "exportedAt": "2026-11-21T19:30:00Z",
  "items": [
    {
      "uuid": "550e8400-e29b-41d4-a716-446655440000",
      "type": "DRINK",
      "mealOrigin": null,
      "description": "Oat milk cortado",
      "consumedAt": "2026-11-21T16:10:00Z",
      "createdAt": "2026-11-21T16:10:05Z",
      "updatedAt": "2026-11-21T16:10:05Z",
      "location": {
        "label": "Ritual Coffee Roasters",
        "address": "Valencia St, San Francisco",
        "latitude": 37.75645,
        "longitude": -122.42142,
        "osmType": "NODE",
        "osmId": 123456789,
        "source": "OSM_SEARCH"
      },
      "photos": ["<archive-photo-id-1>"]
    }
  ],
  "savedPlaces": [
    {
      "label": "Home",
      "address": null,
      "latitude": null,
      "longitude": null,
      "osmType": null,
      "osmId": null
    }
  ]
}
```

### Compatibility & Validation Rules

- **Backward compatibility (`schemaVersion = 1`):** Importing a v1 archive containing `meals` and `eatenAt` MUST succeed by mapping each entry to `type = FOOD`, `mealOrigin = null`, `consumedAt = eatenAt`, and `location = null`. Older v2 archives without `mealOrigin` MUST default `mealOrigin` to `null`.
- **Validation on import:** Every imported `type`, `mealOrigin`, `location`, coordinate range, and `osmType`/`osmId` pair MUST pass the same domain invariants defined in Section 2 before committing the Room transaction.
- **Deduplication:** Items MUST deduplicate by `uuid`; `savedPlaces` SHOULD deduplicate by `(osmType, osmId)` or normalized `(label, latitude, longitude)`.

---

## 8. Offline Behavior, Error Handling & Edge Cases

| Scenario                                        | Required Behavior                                                                                                                                                                                       |
| ----------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Device offline when opening Location Picker     | Saved places, recent locations, and manual text-only place entry work immediately; search shows polite inline offline hint.                                                                             |
| OSM endpoint returns HTTP `429` or `5xx`        | Show polite inline error (`LiveRegionMode.Polite`), honor `Retry-After` if present, keep manual/saved selection active.                                                                                 |
| Location permission denied / permanently denied | Never block saving or searching; show concise rationale or **Open settings** action if permanently denied.                                                                                              |
| Approximate-only location granted               | Center map and run coarse-zoom reverse geocode (`zoom = 14`, 4-decimal rounding) without repeatedly prompting for fine GPS.                                                                             |
| GPS disabled or fix times out (> 10 s)          | Cancel request cleanly, show non-blocking inline message, keep manual search and map pan usable.                                                                                                        |
| Process death during Photo or Location Picker   | Restore `type`, `mealOrigin`, `description`, `consumedAt`, `location`, and photos from encrypted `item_drafts` + `SavedStateHandle` ID.                                                                 |
| Midnight or timezone change while app is open   | Recompute `Today` / `Yesterday` / date groupings and editor date-time chip automatically for both food and drinks.                                                                                      |
| Switching Food <-> Drink in editor              | Preserve description, photos, timestamp, and location; hide `MealOrigin` on Drink (restorable if switched back before save, normalized to `null` on Drink save); update labels and `hasUnsavedChanges`. |

---

## 9. Accessibility & Internationalization

- **Non-map accessibility path:** Every location workflow MUST be fully completable via search, saved/recent places, or manual text entry using TalkBack, Switch Access, or an external keyboard — map pan/pin gestures MUST NEVER be the only way to attach a location.
- **Semantics:**
  - Log rows MUST expose clear accessibility labels covering item type (Food/Drink), description, time, location (when present), photo count, and the custom **Delete** action.
  - Connected type toggle buttons MUST expose `Role.RadioButton` / `selectableGroup()` semantics and announce selected state cleanly.
  - Inline error banners (save, delete, photo import, OSM search, GPS timeout) MUST use `LiveRegionMode.Polite`.
- **String resources:** All labels, placeholders, plurals, and snackbar messages MUST live in `strings.xml` with separate food/drink wording where helpful (e.g., `"What did you eat?"` vs. `"What did you drink?"`) and proper RTL layout support.

---

## 10. Required Verification & Compliance Checks

A conforming implementation MUST enforce these checks in automated unit, instrumented, and build-time verification:

1. **Domain & Repository Unit Tests:**
   - Create, edit, delete, and undo-restore flows for both `FOOD` and `DRINK` items, including type changes, optional `MealOrigin` selection/clearing and `DRINK` normalization to `null`, photo additions/removals (max 5), and location attach/change/remove.
   - Domain validation rejecting blank descriptions, out-of-range coordinates, half-populated `(latitude, longitude)` or `(osmType, osmId)` pairs, non-positive `osmId`, or `osmType` without coordinates.
   - Snapshot isolation verifying edits/deletions in `saved_places` do not mutate historical `items`.
   - Recent-location deduplication and ordering; encrypted `item_drafts` save, restore (including `mealOrigin`), transactional discard, and 24-hour sweep.
2. **Room Migration Instrumented Tests:**
   - `MigrationTestHelper` test migrating `version = 1` (`meals`, `meal_photos`, `meal_drafts`) -> `version = 2` (`items`, `item_photos`, `item_drafts`, `saved_places`), verifying every v1 meal becomes `FOOD` with preserved timestamps, descriptions, photo ordering, non-null unique UUIDs, and null location fields.
   - `MigrationTestHelper` test for the additive `meal_origin` migration verifying existing `items` and `item_drafts` rows preserve all fields with `meal_origin = NULL` and `idx_items_origin_consumed_at` is created.
3. **OpenStreetMap Client & Location Unit Tests:**
   - Verify `User-Agent` header format, HTTPS-only URL validation, client-side rate limiting (`<= 1 req/s`), response size cap, coordinate rounding, Nominatim response normalization, malformed JSON rejection, HTTP `429`/timeout fallback, and hard blocking of all requests when offline-only mode is enabled.
   - Verify no HTTP disk cache or cookies are configured.
4. **Privacy & Build-Time Audit (`verifyReleaseManifestPrivacy`):**
   - Update `verifyReleaseManifestPrivacy` to verify the exact permitted release permission allowlist (`CAMERA`, `INTERNET`, `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`) and fail on `ACCESS_BACKGROUND_LOCATION`, `ACCESS_MEDIA_LOCATION`, `ACCESS_NETWORK_STATE`, or any storage/telemetry permission.
   - Verify `network_security_config.xml` sets `cleartextTrafficPermitted="false"`.
   - Instrumented checks verifying zero network calls on startup/log/editor save, in-memory tile cache eviction on background transition, zero plaintext location files in `cacheDir`, no plaintext `description` or `location` in `SavedStateHandle`/undo bundles, and photo EXIF/GPS stripping unchanged.
5. **Compose UI & Accessibility Instrumented Tests:**
   - End-to-end flows: Log Food (camera/skip -> editor -> log), Log Drink (direct to editor -> save -> log), switching Food <-> Drink, selecting and clearing `MealOrigin` chips on Food items, filtering by type, attaching a manual/saved/OSM location, editing and removing a location, and Undo delete restoring item type, `mealOrigin`, photos, and location.
   - Accessibility checks verifying TalkBack semantics for food/drink rows, connected button type selector, `MealOrigin` filter chips, and keyboard/screen-reader location selection without map gestures.
6. **Export / Import Round-Trip Tests:**
   - Verify `.morsel` v2 round-trip for food (including `mealOrigin`), drinks, locations, photos, and saved places, plus backward-compatible import of v1 and pre-`mealOrigin` v2 archives.
