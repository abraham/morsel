# Item Logging Specification

## 1. Purpose, Scope, and Principles

This specification defines the target entry-and-item logging architecture for **Morsel** (`fyi.morsel`), a minimalist, privacy-focused, offline-first Material 3 Android application targeting `minSdk = 34` (Android 14+).

It organizes logging around a two-level model:

- **`LogEntry` (parent organization unit):** Represents an eating or drinking occasion—either a standard entry slot (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`) or a one-off entry (`slot = null`, e.g., `"Drank a glass of water"`). Holds the shared `consumedAt` timestamp and optional **OpenStreetMap (OSM) Location**.
- **`LogItem` (1..N child items per entry):** Individual **Food** or **Drink** items consumed during that entry, each with its own `type`, description, optional per-item photos (`0–5`), and an optional item-level **Preparation** tag (`Home made`, `Pre-made`, `Takeout`, `Dining out`; stored as `Origin`), since items in a single entry can be mixed (e.g., homemade salad + pre-made soup + takeout cookie).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Parent occasion, flexible child items:** Grouping items under a `LogEntry` eliminates duplicate timestamps and locations for multi-item meals while keeping one-off entries (`"Drank a glass of water"`) completely lightweight (`slot = null`, `1` item). Preparation (`Origin`) stays at the item level so mixed-preparation meals are represented accurately.
2. **Minimalist parity between food and drinks:** Food and drinks share one simple core item shape — item type, text description, optional per-item photos (0–5), and optional preparation — while inheriting `consumedAt` and `location` from their parent `LogEntry`. Morsel MUST NOT introduce calorie counting, macro databases, volume/hydration targets, or mandatory metadata fields.
3. **Fast, low-friction capture:** Logging a single item MUST take minimal taps with zero extra steps compared to a flat log: new entries start with 1 item and let the user optionally pick a slot or tap **+ Add item** inside the editor. Photos, slots, time overrides, preparation, and locations are strictly optional, and users can switch any item between food and drink at any time before or after saving.
4. **Offline-first by default:** Viewing the log, creating, editing, and deleting entries and items, attaching photos, entering manual place names, and reusing saved or recent places MUST work completely offline without errors or spinners.
5. **Explicit, user-triggered OpenStreetMap networking:** Network requests to OpenStreetMap services (geocoding, reverse geocoding, map tiles) and one-shot foreground GPS reads MUST occur only on explicit user action inside the location picker — never in the background, never on app launch, and never by extracting EXIF GPS from photos.
6. **Encrypted at rest, minimal in transit:** All persisted entries, items, photos, drafts, and saved places MUST conform to [`on-device-encryption.md`](./on-device-encryption.md). Network requests MUST NOT transmit item descriptions, timestamps, photos, cookies, or tracking identifiers.
7. **Lossless schema evolution:** Existing v1 `meals` records migrated cleanly to v2 `items`, and v2 `items` MUST migrate deterministically into the v3 `entries` + `items` schema with zero data loss.

---

## 2. Domain Model

### Entry Slots (Optional, Entry Level)

A `LogEntry` MAY optionally be tagged with a canonical `EntrySlot` (sharing the same stable identifiers and chronological order as `MealReminderSlot` in [`meal-notifications.md`](./meal-notifications.md)):

| `EntrySlot`       | Stored Value        | Display Label     |
| ----------------- | ------------------- | ----------------- |
| `BREAKFAST`       | `"BREAKFAST"`       | `Breakfast`       |
| `MORNING_SNACK`   | `"MORNING_SNACK"`   | `Morning snack`   |
| `LUNCH`           | `"LUNCH"`           | `Lunch`           |
| `AFTERNOON_SNACK` | `"AFTERNOON_SNACK"` | `Afternoon snack` |
| `DINNER`          | `"DINNER"`          | `Dinner`          |

- `slot == null` represents a **one-off / ad-hoc entry** (for example, `"Drank a glass of water"`, an afternoon espresso, or a quick bite without a meal label).
- `EntrySlot` MUST be persisted using its stable string name, never its enum ordinal.

### Item Types

Every child `LogItem` inside a `LogEntry` is tagged with an `ItemType`:

| `ItemType` | Stored Value | Purpose                                                                |
| ---------- | ------------ | ---------------------------------------------------------------------- |
| `FOOD`     | `"FOOD"`     | Meals, snacks, and other eaten items (all existing v1 meal entries).   |
| `DRINK`    | `"DRINK"`    | Liquids such as water, coffee, tea, juice, smoothies, or other drinks. |

`ItemType` MUST be persisted using its stable string name (`"FOOD"`, `"DRINK"`), never its enum ordinal.

### Preparation (Optional, Item Level)

Items (`FOOD` or `DRINK`) MAY carry an optional **Preparation** tag (stored under the `Origin` enum / `origin` column) indicating how that specific item was prepared or obtained. Preparation lives on `LogItem` rather than `LogEntry` so a single entry (e.g., `Lunch`) can mix a `HOMEMADE` sandwich with `PRE_MADE` soup and a `TAKEOUT` pastry or coffee:

| `Origin`     | Stored Value   | Display Label | Typical Meaning                                        |
| ------------ | -------------- | ------------- | ------------------------------------------------------ |
| `HOMEMADE`   | `"HOMEMADE"`   | `Home made`   | Cooked, brewed, or assembled from ingredients at home. |
| `PRE_MADE`   | `"PRE_MADE"`   | `Pre-made`    | Packaged, frozen, bottled, deli, or ready-to-eat item. |
| `TAKEOUT`    | `"TAKEOUT"`    | `Takeout`     | Restaurant or cafe item ordered to go or delivered.    |
| `DINING_OUT` | `"DINING_OUT"` | `Dining out`  | Consumed at a restaurant, cafe, bar, or food hall.     |

- `Origin` MUST be persisted using its stable string name (`"HOMEMADE"`, `"PRE_MADE"`, `"TAKEOUT"`, `"DINING_OUT"`), never its enum ordinal.
- `origin` MUST default to `null` (unset) on new items and migrated historical rows.
- **No silent inference:** Morsel MUST NEVER silently infer or overwrite `origin` from GPS coordinates, `SavedPlace`, or item descriptions; it is always explicitly selected by the user.

### Core Entities

```text
LogEntry (parent occasion; standard slot or one-off)
├── id: Long                    (local autoincrement PK)
├── uuid: String                (stable UUIDv4 generated on creation)
├── slot: EntrySlot?            (optional: BREAKFAST..DINNER, or null for one-off)
├── consumedAt: Instant         (UTC epoch millis; defaults to creation time)
├── location: EntryLocation?    (optional immutable place snapshot shared by items)
├── createdAt: Instant          (UTC epoch millis)
├── updatedAt: Instant          (UTC epoch millis)
└── items: List<LogItem>        (1..N ordered child items)

LogItem (child item belonging to one LogEntry)
├── id: Long                    (local autoincrement PK)
├── uuid: String                (stable UUIDv4 generated on creation)
├── entryId: Long               (FK -> entries.id ON DELETE CASCADE)
├── position: Int               (0..items.lastIndex within parent entry)
├── type: ItemType              (FOOD | DRINK)
├── origin: Origin?             (optional: HOMEMADE | PRE_MADE | TAKEOUT | DINING_OUT)
├── description: String         (required, trimmed, non-blank)
├── createdAt: Instant          (UTC epoch millis)
├── updatedAt: Instant          (UTC epoch millis)
└── photos: List<ItemPhoto>     (0..5 ordered encrypted photos for this item)

EntryLocation (snapshot attached to a LogEntry)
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

1. **Non-empty entries:** Every persisted `LogEntry` MUST contain at least `1` `LogItem` (`items.isNotEmpty()`) with contiguous zero-based `position` values (`0 .. items.lastIndex`). Deleting the last remaining item in an entry deletes the `LogEntry` itself.
2. **Description:** `description.trim()` MUST be non-empty for every `LogItem` (`FOOD` and `DRINK`).
3. **Photos:** Each `LogItem` MAY have between `0` and `5` (`MAX_PHOTOS_PER_ITEM = 5`) photos with unique, non-blank filenames and contiguous zero-based `position` values (`0 .. photos.lastIndex`).
4. **Stable UUIDs:** Every `LogEntry` and every `LogItem` MUST be assigned a random UUIDv4 at creation that remains immutable across edits, undo/restore, and `.morsel` export/import deduplication.
5. **Location snapshot semantics:** Attaching a location from OSM or `SavedPlace` MUST copy a snapshot onto the `LogEntry`. Editing or deleting a `SavedPlace` later MUST NOT alter historical entries, and deleting a `LogEntry` MUST leave no orphaned location record behind.
6. **Location field pairing:**
   - `label.trim()` MUST be non-empty whenever `location != null`.
   - `address`, if present and blank after trimming, MUST be normalized to `null`.
   - `latitude` and `longitude` MUST either both be `null` (manual text-only place, e.g., `"Home"`) or both be finite numbers with `latitude in -90.0..90.0` and `longitude in -180.0..180.0`.
   - `osmType` and `osmId` MUST either both be `null` or both be non-null with `osmId > 0`.
   - Whenever `osmType != null`, both `latitude` and `longitude` MUST be non-null.
7. **Preparation scope:** `origin` is optional (`null` by default) on any `LogItem` (`FOOD` or `DRINK`) and MUST only take valid `Origin` enum values when non-null.
8. **Unique entry slots per day:** Non-null `EntrySlot` values (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`) are unique per local calendar day (`zoneId`):
   - Creating or updating a logged `LogEntry` for a `(date, slot)` that already has a logged `LogEntry` MUST merge the items into the existing slot entry (preserving existing items, photos, and plate overrides) rather than creating a duplicate slot card.
   - Creating or updating a logged `LogEntry` for a `(date, slot)` that has an active `PLANNED` entry MUST resolve that planned entry as `LOGGED` (linked to the resulting `LogEntry` with `loggedAsPlanned` computed), replacing the planned slot and dismissing any active reminder notification for today's slot.
   - Unslotted entries (`slot = null`) remain unrestricted so users can log multiple standalone snacks or drinks on the same day.

### Unsaved Drafts

`EntryDraft` (with child `EntryDraftItem` rows) replaces v2's flat `ItemDraft` so unsaved multi-item edits survive process death (such as returning from the System Photo Picker or a permission prompt) without storing plaintext in Android `SavedStateHandle` bundles:

- `entry_drafts` MUST store `id` (opaque UUID), `entryId` (`null` for new entries), optional `slot`, `consumedAt`, `initialConsumedAt`, optional `location` fields, and `updatedAt` inside the encrypted SQLCipher database.
- `entry_draft_items` MUST store each in-progress item's `draftId`, optional existing `itemId`, `position`, `type`, optional `origin`, `description`, and encrypted photo filenames inside the encrypted SQLCipher database.
- `SavedStateHandle` MUST store only the opaque `draftId` and opaque encrypted photo filenames (`<uuid>.enc`), never plaintext descriptions, slots, timestamps, origin tags, place names, or coordinates.

---

## 3. Encrypted Database Schema & Migration

All structured entry, item, photo, draft, and saved-place data MUST reside in the SQLCipher-encrypted Room database (`databases/morsel.db`) configured per [`on-device-encryption.md`](./on-device-encryption.md) Section 4.

### Target Schema (`version = 3`)

#### `entries` (parent organization unit)

| Column               | SQLite Type | Constraints / Notes                                                                           |
| -------------------- | ----------- | --------------------------------------------------------------------------------------------- |
| `id`                 | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                                          |
| `uuid`               | `TEXT`      | `NOT NULL`, `UNIQUE` (`idx_entries_uuid`)                                                     |
| `slot`               | `TEXT`      | Nullable (`'BREAKFAST'`, `'MORNING_SNACK'`, `'LUNCH'`, `'AFTERNOON_SNACK'`, `'DINNER'`)       |
| `consumed_at`        | `INTEGER`   | `NOT NULL`, indexed (`idx_entries_consumed_at`)                                               |
| `location_label`     | `TEXT`      | Nullable                                                                                      |
| `location_address`   | `TEXT`      | Nullable                                                                                      |
| `location_latitude`  | `REAL`      | Nullable                                                                                      |
| `location_longitude` | `REAL`      | Nullable                                                                                      |
| `location_osm_type`  | `TEXT`      | Nullable (`'NODE'`, `'WAY'`, `'RELATION'`)                                                    |
| `location_osm_id`    | `INTEGER`   | Nullable                                                                                      |
| `location_source`    | `TEXT`      | Nullable (`'OSM_SEARCH'`, `'OSM_MAP_PIN'`, `'SAVED_PLACE'`, `'MANUAL'`, `'CURRENT_LOCATION'`) |
| `created_at`         | `INTEGER`   | `NOT NULL`                                                                                    |
| `updated_at`         | `INTEGER`   | `NOT NULL`                                                                                    |

Additional index: `idx_entries_slot_consumed_at(slot, consumed_at)` to support slot-based queries (meal consistency, reminders, goals) without full table scans.

#### `items` (child items of an entry)

| Column        | SQLite Type | Constraints / Notes                                                          |
| ------------- | ----------- | ---------------------------------------------------------------------------- |
| `id`          | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                         |
| `uuid`        | `TEXT`      | `NOT NULL`, `UNIQUE` (`idx_items_uuid`)                                      |
| `entry_id`    | `INTEGER`   | `NOT NULL`, `FOREIGN KEY(entry_id) REFERENCES entries(id) ON DELETE CASCADE` |
| `position`    | `INTEGER`   | `NOT NULL`, `UNIQUE(entry_id, position)`                                     |
| `type`        | `TEXT`      | `NOT NULL DEFAULT 'FOOD'` (`'FOOD'` or `'DRINK'`)                            |
| `origin`      | `TEXT`      | Nullable (`'HOMEMADE'`, `'PRE_MADE'`, `'TAKEOUT'`, `'DINING_OUT'`)           |
| `description` | `TEXT`      | `NOT NULL`                                                                   |
| `created_at`  | `INTEGER`   | `NOT NULL`                                                                   |
| `updated_at`  | `INTEGER`   | `NOT NULL`                                                                   |

Indices:

- `idx_items_uuid(uuid)` (`UNIQUE`)
- `idx_items_entry_id(entry_id)`
- `index_items_entry_id_position(entry_id, position)` (`UNIQUE`)
- `idx_items_type_entry_id(type, entry_id)`
- `idx_items_origin_entry_id(origin, entry_id)`

#### `item_photos` (per-item encrypted photos)

| Column       | SQLite Type | Constraints / Notes                                                       |
| ------------ | ----------- | ------------------------------------------------------------------------- |
| `id`         | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                      |
| `item_id`    | `INTEGER`   | `NOT NULL`, `FOREIGN KEY(item_id) REFERENCES items(id) ON DELETE CASCADE` |
| `file_name`  | `TEXT`      | `NOT NULL`, `UNIQUE`                                                      |
| `position`   | `INTEGER`   | `NOT NULL`, `UNIQUE(item_id, position)`                                   |
| `created_at` | `INTEGER`   | `NOT NULL`                                                                |

Index: `idx_item_photos_item_id(item_id)`.

#### `entry_drafts` & `entry_draft_items` (replaces `item_drafts`)

`entry_drafts`:

| Column                | SQLite Type | Constraints / Notes                                 |
| --------------------- | ----------- | --------------------------------------------------- |
| `id`                  | `TEXT`      | `PRIMARY KEY NOT NULL` (draft UUID)                 |
| `entry_id`            | `INTEGER`   | Nullable (`NULL` for new entries)                   |
| `slot`                | `TEXT`      | Nullable (`EntrySlot` name)                         |
| `consumed_at`         | `INTEGER`   | `NOT NULL`                                          |
| `initial_consumed_at` | `INTEGER`   | `NOT NULL`                                          |
| `location_label`      | `TEXT`      | Nullable                                            |
| `location_address`    | `TEXT`      | Nullable                                            |
| `location_latitude`   | `REAL`      | Nullable                                            |
| `location_longitude`  | `REAL`      | Nullable                                            |
| `location_osm_type`   | `TEXT`      | Nullable                                            |
| `location_osm_id`     | `INTEGER`   | Nullable                                            |
| `location_source`     | `TEXT`      | Nullable                                            |
| `updated_at`          | `INTEGER`   | `NOT NULL`, indexed (`idx_entry_drafts_updated_at`) |

`entry_draft_items`:

| Column             | SQLite Type | Constraints / Notes                                                               |
| ------------------ | ----------- | --------------------------------------------------------------------------------- |
| `id`               | `INTEGER`   | `PRIMARY KEY AUTOINCREMENT NOT NULL`                                              |
| `draft_id`         | `TEXT`      | `NOT NULL`, `FOREIGN KEY(draft_id) REFERENCES entry_drafts(id) ON DELETE CASCADE` |
| `item_id`          | `INTEGER`   | Nullable (existing `items.id` when editing)                                       |
| `position`         | `INTEGER`   | `NOT NULL`, `UNIQUE(draft_id, position)`                                          |
| `type`             | `TEXT`      | `NOT NULL DEFAULT 'FOOD'`                                                         |
| `origin`           | `TEXT`      | Nullable                                                                          |
| `description`      | `TEXT`      | `NOT NULL`                                                                        |
| `photo_file_names` | `TEXT`      | `NOT NULL DEFAULT ''` (comma-separated opaque `<uuid>.enc` names)                 |

Index: `idx_entry_draft_items_draft_id(draft_id)`.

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

### Room Migrations (`1 -> 2 -> 3`)

- **`Migration(1, 2)`** (existing): migrates v1 `meals`, `meal_photos`, and `meal_drafts` into v2 `items`, `item_photos`, `item_drafts`, and `saved_places`.
- **`Migration(2, 3)`** MUST run atomically inside Room's migration transaction:
  1. Create `entries`, `entry_drafts`, `entry_draft_items`, and a new `items_v3` table with the `version = 3` schema and indices.
  2. For every row in v2 `items`, insert one corresponding parent row into `entries` (preserving `id` or deterministic mapping), generating a new RFC 4122 UUIDv4 for `entries.uuid`, setting `slot = NULL`, copying `consumed_at`, all `location_*` columns, `created_at`, and `updated_at`.
  3. Copy every row from v2 `items` into `items_v3`, preserving `id`, `uuid`, `type`, `description`, `created_at`, and `updated_at`, setting `entry_id` to its newly created parent `entries.id`, `position = 0`, and `origin = NULL`.
  4. Replace v2 `items` with `items_v3` (re-creating `item_photos` cleanly if needed so its `FOREIGN KEY(item_id) REFERENCES items(id) ON DELETE CASCADE` points to the new `items` table, preserving every `item_photos` row verbatim).
  5. Migrate any active rows from `item_drafts` into `entry_drafts` (`slot = NULL`) + one `entry_draft_items` row (`position = 0`, `origin = NULL`), then drop `item_drafts`.

Destructive fallback migrations (`fallbackToDestructiveMigration`) MUST NOT be enabled. Room schema JSON snapshots (`app/schemas/fyi.morsel.data.db.MorselDatabase/1.json`, `2.json`, `3.json`, and subsequent versions) MUST be committed and verified by automated migration tests.

### Repository & Transactional Rules

- `createEntry`, `updateEntry`, `appendItemToEntry`, `deleteEntry`, and `restoreEntry` MUST execute inside a single database transaction, discarding any associated `draftId` in the same transaction so a saved or deleted draft cannot linger.
- `updateEntry` reconciles the entry's child `items` in order (`position = 0..lastIndex`), preserves existing `item.id` / `item.uuid` for retained items, leaves unchanged `item_photos` rows untouched, and returns `removedPhotoFileNames` (from both edited and removed items) so the caller deletes removed encrypted photo files on an application-scoped I/O coroutine.
- `deleteEntry` MUST return the complete deleted `LogEntry` (including `uuid`, `slot`, `consumedAt`, `location`, and all ordered child `items` with their `uuid`s, `type`, `origin`, and `photos`) for full Undo restoration. Encrypted photo files on disk MUST be deleted only after the Undo snackbar is dismissed or superseded by a newer deletion.
- Recent locations MUST be queried locally from `entries` where `location_label IS NOT NULL`, deduplicated by `(location_osm_type, location_osm_id)` when present or by case-folded `(location_label, rounded latitude, rounded longitude)` otherwise, ordered by most recent `consumed_at DESC`, and capped (e.g., 10 results).
- Abandoned drafts untouched for more than 24 hours (`ABANDONED_DRAFT_MIN_AGE`) and unreferenced encrypted photo files older than 24 hours MUST continue to be swept at startup.

---

## 4. User Flows & Material 3 UX

### Navigation Routes

```text
LogRoute
├── CaptureRoute(itemType: ItemType = FOOD, initialSlot: EntrySlot? = null, maxPhotos: Int = 5, returnToEditor: Boolean = false, targetItemIndex: Int = 0)
└── EditorRoute(entryId: Long? = null, initialItemType: ItemType = FOOD, initialSlot: EntrySlot? = null, initialPhotoFileNames: List<String> = emptyList(), startWithNewItem: Boolean = false)
      └── LocationPicker (modal bottom sheet over the editor, scoped to the editor's back stack entry)
```

### Log Screen (Timeline)

See [`home-calendar-view.md`](./home-calendar-view.md) for the full pinch-to-zoom Day/Week/Month calendar layout. Core entry-level timeline behaviors:

1. **Grouping & ordering:** Entries are ordered reverse-chronologically (`consumed_at DESC, created_at DESC, id DESC`), grouped by local calendar day (`Today`, `Yesterday`, or locale-formatted date). Timezone and date changes while the app is running MUST immediately recompute headers and day buckets.
2. **Type filter (unobtrusive):**
   - When the log contains both `FOOD` and `DRINK` items, a compact connected filter row (`All`, `Food`, `Drinks`) appears above the calendar.
   - Filtering by `Food` or `Drinks` includes any `LogEntry` containing at least one matching item and displays only matching items inside mixed food+drink entries.
3. **Entry card layout** (see [`entry-ui-redesign.md`](./entry-ui-redesign.md) for full visual tokens):
   - **Unified editorial card:** Every `LogEntry` renders on a clean `surfaceContainerLow` card (`20.dp` corners, zero full-card tint wash) with a consistent top rail (slot label, `Food`/`Drink` cue, or `N items` on the start; right-aligned `tabularNumbers()` timestamp on the end).
   - **Single-item entry (`items.size == 1`, slotted or one-off):** Displays the description in `titleMedium` (up to 3 lines), an optional tonal `Origin` micro-pill (`surfaceContainerHigh`), and an optional trailing `72.dp` rounded (`14.dp`) encrypted thumbnail with `+N` badge so the left text margin stays aligned across photo and photo-free entries.
   - **Multi-item entry (`items.size > 1`):** Renders stacked child item rows separated by subtle inset hairline dividers, each with a `24.dp` tonal `ic_food`/`ic_drink` badge, `bodyLarge` description, optional tonal `Origin` micro-pill, and optional trailing `56.dp` rounded (`12.dp`) thumbnail + `+N` badge.
   - **Optional footer:** When `location != null` or (`today` and slotted/multi-item), a single hairline-separated footer row shows `location.label` on the start and the `"+ Add item"` action on the end.
4. **Delete & Undo:**
   - Swipe end-to-start on an entry card (plus TalkBack custom action) deletes the `LogEntry` and its child items and shows an **Undo** snackbar (`"Entry deleted"` / `"Meal deleted"` / `"Drink deleted"`).
   - Tapping **Undo** restores the complete `LogEntry` (including `id`, `uuid`, `slot`, `consumedAt`, `location`, and all child `items` + `photos`).
   - Editor-to-log delete handoff MUST NOT serialize plaintext content into Android `Bundle` / `rememberSaveable` IPC state (see Section 6).
5. **Fast Logging Entry Points (FAB):**
   - **Log food:** Preserves the fast photo-first flow — opens `CaptureScreen(itemType = FOOD)` to snap up to 5 photos, pick from the System Photo Picker, or tap **Skip photo** to open `EditorScreen(initialItemType = FOOD)` pre-populated with 1 food item.
   - **Log drink:** Opens `EditorScreen(initialItemType = DRINK)` directly with 1 drink item (`slot = null`) and the description field focused so `"Drank a glass of water"` saves in seconds.
   - If the device has no camera or `photoStore` is unavailable, **Log food** opens `EditorScreen(initialItemType = FOOD)` directly.

### Capture Screen

Preserves all v1 requirements:

- Optional `CAMERA` permission requested at runtime with a graceful fallback offering **Allow camera**, **Open settings** (when permanently denied), **Gallery** (System Photo Picker, zero storage permissions), and **Skip photo**.
- CameraX captures JPEGs strictly into memory (`ImageCapture.OnImageCapturedCallback`), with EXIF/GPS stripping and Tink streaming encryption per [`on-device-encryption.md`](./on-device-encryption.md) Section 5.
- Supports up to `5` total photos per item (`remainingSlots` scoped to `targetItemIndex` when launched from the editor with `returnToEditor = true`).
- Cancelling or tapping **Skip photo** deletes any uncommitted photos captured during that session.

### Editor Screen (Create & Edit `LogEntry`)

The editor edits a single `LogEntry` and its `1..N` child `LogItem`s in a calm, grouped 3-zone layout (`MaxContentWidth` centered inside the scroll container; see [`entry-ui-redesign.md`](./entry-ui-redesign.md)), keeping single-item logging fast while letting users expand any entry into a multi-item meal:

1. **Items Section (`1..N` tonal `MorselCard`s):**
   - New entries start with `1` item (so single-item logging like `"Glass of water"` requires zero extra taps).
   - Every item card (`surfaceContainerLow`, `20.dp` corners) contains:
     - **Header (multi-item only):** `Item N` label and trailing **Remove item** action (removing an item marks `hasUnsavedChanges = true` and queues its removed photos for cleanup on save).
     - **Item Type Selector:** Material 3 connected button group (`ToggleButton` with `ButtonGroupDefaults.connectedLeadingButtonShapes()` / `connectedTrailingButtonShapes()`, `Role.RadioButton` semantics) with **Food** and **Drink** options. Switching type updates contextual labels (`"What did you eat?"` vs. `"What did you drink?"`) and preserves description and photos.
     - **Photos Carousel (shown at top only when photos are attached):** Horizontal `96.dp` rounded (`14.dp`) encrypted thumbnail strip with `Photos (N/5)` tabular count, tap thumbnail for full-screen encrypted photo preview, remove button per photo, and inline `PhotoAnalysisBar` (**Describe photo**) directly below when Gemma is available.
     - **Description Field:** Paper-filled (`surfaceContainerLowest`) `OutlinedTextField` wrapped in `IncognitoTextInput` (`IME_FLAG_NO_PERSONALIZED_LEARNING`, `IMPORTANT_FOR_AUTOFILL_NO`), sentence capitalization, multi-line (`minLines = 3` single-item, `2` multi-item). Auto-focused once on initial entry for new single-item entries (never re-focused after configuration change).
     - **Photo Actions:** Quiet **Take photo** (when camera available) and **Choose photo** chips beneath the description while `remainingPhotoSlots > 0`.
     - **Preparation (optional):** Single-line horizontally scrollable `LazyRow` of 4 single-select `FilterChip`s (`Home made`, `Pre-made`, `Takeout`, `Dining out`). Tapping the active chip clears `origin` back to `null`. Preserved when switching between `FOOD` and `DRINK`.
   - **`+ Add item` Button:** Compact outlined button below the item list (`+ Add another item`) appending a new item to the entry.
2. **Grouped Occasion & Details Card (`MorselCard`):**
   - **Slot Selector (optional):** Single-line horizontally scrollable `LazyRow` of 5 single-select `FilterChip`s (`Breakfast`, `Morning snack`, `Lunch`, `Afternoon snack`, `Dinner`), each meeting `48.dp` minimum touch-target height. Tapping the active chip clears `slot` back to `null` (one-off entry).
   - **Consumed-At Timestamp Row:** Clickable `56.dp` list row showing contextual overline (`Eaten at` / `Drunk at` / `Time`) above the tabular date/time (`Today, 12:30 PM`). Tapping opens Material 3 `DatePickerDialog` followed by `TimePicker` (respecting system 12/24-hour format).
   - **Location Row:** Clickable `56.dp` list row showing `Location` overline above either `"Add location"` (empty state) or `location.label` + optional `location.address` subtitle and a trailing **Remove location** icon button (attached state). Tapping opens the Location Picker (where users may also star/unstar `SavedPlaces`).
3. **Metadata, Save & Discard:**
   - Top app bar features a `FilledTonalButton` pill **Save** action enabled whenever `!isLoading && !isSaving && !isImportingPhoto && items.isNotEmpty() && items.all { it.description.isNotBlank() }`.
   - Edit mode displays a quiet `bodySmall.tabularNumbers()` footer (`Created <datetime> · Edited <datetime>`).
   - `hasUnsavedChanges` MUST compare entry-level `slot`, `consumedAt`, and `location`, plus the ordered list of items (`type`, `origin`, trimmed `description`, ordered `photoFileNames`) against the initial baseline.
   - Navigating back with unsaved changes prompts a discard confirmation dialog; confirming deletes the encrypted draft (`entry_drafts` + `entry_draft_items`) and any uncommitted photo files.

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
   - Selecting a result attaches an `EntryLocation` with `source = OSM_SEARCH`, coordinates, and `osmType`/`osmId` (when returned by the API).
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
   - Selecting the fix attaches an `EntryLocation` with `source = CURRENT_LOCATION`: the reverse-geocoded place when one is found, otherwise the coordinates themselves, rounded to the fix precision (`5` decimals for fine, `4` for approximate).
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

- Raw Nominatim/Photon responses MUST be parsed defensively and distilled into a concise `EntryLocation`:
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

To stay aligned with [`on-device-encryption.md`](./on-device-encryption.md) Section 7, the encrypted JSON manifest inside `.morsel` archives MUST advance to `schemaVersion = 3` (nesting child `items` inside parent `entries`):

```json
{
  "schemaVersion": 3,
  "exportedAt": "2026-11-21T19:30:00Z",
  "entries": [
    {
      "uuid": "8d1c2e40-9b71-4c9a-a2f1-1234567890ab",
      "slot": "BREAKFAST",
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
      "items": [
        {
          "uuid": "550e8400-e29b-41d4-a716-446655440000",
          "type": "FOOD",
          "origin": "DINING_OUT",
          "description": "Almond croissant",
          "createdAt": "2026-11-21T16:10:05Z",
          "updatedAt": "2026-11-21T16:10:05Z",
          "photos": ["<archive-photo-id-1>"]
        },
        {
          "uuid": "770e8400-e29b-41d4-a716-446655440001",
          "type": "DRINK",
          "origin": "DINING_OUT",
          "description": "Oat milk cortado",
          "createdAt": "2026-11-21T16:10:05Z",
          "updatedAt": "2026-11-21T16:10:05Z",
          "photos": []
        }
      ]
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

- **Backward compatibility (`schemaVersion = 1` & `schemaVersion = 2`):**
  - Importing a v1 archive (`meals` with `eatenAt`) MUST succeed by wrapping each meal in a single-item `LogEntry` (`slot = null`, `consumedAt = eatenAt`, `location = null`) with `type = FOOD` and `origin = null`.
  - Importing a v2 archive (flat `items` with `consumedAt` and `location`) MUST succeed by wrapping each item in a single-item `LogEntry` (`slot = null`, preserving `consumedAt` and `location`) and defaulting absent `origin` to `null`.
- **Validation on import:** Every imported `LogEntry` (`items.isNotEmpty()`, `slot`, `location`, coordinate range, `osmType`/`osmId` pair) and every child `LogItem` (`type`, `origin`, non-blank `description`) MUST pass the same domain invariants defined in Section 2 before committing the Room transaction.
- **Deduplication:** Entries deduplicate by `entry.uuid`, child items deduplicate by `item.uuid`, and `savedPlaces` SHOULD deduplicate by `(osmType, osmId)` or normalized `(label, latitude, longitude)`.

---

## 8. Offline Behavior, Error Handling & Edge Cases

| Scenario                                        | Required Behavior                                                                                                                                                                 |
| ----------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Device offline when opening Location Picker     | Saved places, recent locations, and manual text-only place entry work immediately; search shows polite inline offline hint.                                                       |
| OSM endpoint returns HTTP `429` or `5xx`        | Show polite inline error (`LiveRegionMode.Polite`), honor `Retry-After` if present, keep manual/saved selection active.                                                           |
| Location permission denied / permanently denied | Never block saving or searching; show concise rationale or **Open settings** action if permanently denied.                                                                        |
| Approximate-only location granted               | Center map and run coarse-zoom reverse geocode (`zoom = 14`, 4-decimal rounding) without repeatedly prompting for fine GPS.                                                       |
| GPS disabled or fix times out (> 10 s)          | Cancel request cleanly, show non-blocking inline message, keep manual search and map pan usable.                                                                                  |
| Process death during Photo or Location Picker   | Restore entry (`slot`, `consumedAt`, `location`) and all child items (`type`, `origin`, `description`, photos) from encrypted `entry_drafts` + `entry_draft_items` via `draftId`. |
| Midnight or timezone change while app is open   | Recompute `Today` / `Yesterday` / date groupings and editor date-time chip automatically across all entries.                                                                      |
| Switching Food <-> Drink on an item in editor   | Preserve description, `origin`, and photos for that item; update contextual labels and `hasUnsavedChanges`.                                                                       |

---

## 9. Accessibility & Internationalization

- **Non-map accessibility path:** Every location workflow MUST be fully completable via search, saved/recent places, or manual text entry using TalkBack, Switch Access, or an external keyboard — map pan/pin gestures MUST NEVER be the only way to attach a location.
- **Semantics:**
  - Log entry cards MUST expose clear accessibility labels covering optional slot, time, location (when present), each child item's type (Food/Drink), description, optional preparation, photo count, and custom **Delete** / **Add item** actions.
  - Connected type toggle buttons MUST expose `Role.RadioButton` / `selectableGroup()` semantics and announce selected state cleanly.
  - Inline error banners (save, delete, photo import, OSM search, GPS timeout) MUST use `LiveRegionMode.Polite`.
- **String resources:** All labels, placeholders, plurals, and snackbar messages MUST live in `strings.xml` with separate food/drink wording where helpful (e.g., `"What did you eat?"` vs. `"What did you drink?"`) and proper RTL layout support.

---

## 10. Required Verification & Compliance Checks

A conforming implementation MUST enforce these checks in automated unit, instrumented, and build-time verification:

1. **Domain & Repository Unit Tests:**
   - Create, edit, append-item, delete, and undo-restore flows for single-item one-off entries (`slot = null`) and multi-item slotted entries (mixing `FOOD` and `DRINK` items with different `Origin`s), including per-item photo additions/removals (max 5 per item) and entry-level location attach/change/remove.
   - Domain validation rejecting empty entries (`items.isEmpty()`), blank item descriptions, out-of-range coordinates, half-populated `(latitude, longitude)` or `(osmType, osmId)` pairs, non-positive `osmId`, or `osmType` without coordinates.
   - Snapshot isolation verifying edits/deletions in `saved_places` do not mutate historical `entries`.
   - Recent-location deduplication and ordering from `entries`; encrypted `entry_drafts` + `entry_draft_items` save, restore (including multi-item drafts and `origin`), transactional discard, and 24-hour sweep.
2. **Room Migration Instrumented Tests:**
   - `MigrationTestHelper` test migrating `version = 1` -> `version = 2` -> `version = 3` (`entries`, `items`, `item_photos`, `entry_drafts`, `entry_draft_items`, `saved_places`), verifying every v2 item becomes a 1-item `LogEntry` (`slot = NULL`) with preserved `consumed_at`, `location_*`, `uuid`, `type`, `description`, `item_photos` linkage, and `origin = NULL`.
3. **OpenStreetMap Client & Location Unit Tests:**
   - Verify `User-Agent` header format, HTTPS-only URL validation, client-side rate limiting (`<= 1 req/s`), response size cap, coordinate rounding, Nominatim response normalization, malformed JSON rejection, HTTP `429`/timeout fallback, and hard blocking of all requests when offline-only mode is enabled.
   - Verify no HTTP disk cache or cookies are configured.
4. **Privacy & Build-Time Audit (`verifyReleaseManifestPrivacy`):**
   - Verify the exact permitted release permission allowlist and fail on `ACCESS_BACKGROUND_LOCATION`, `ACCESS_MEDIA_LOCATION`, or any storage/telemetry permission.
   - Verify `network_security_config.xml` sets `cleartextTrafficPermitted="false"`.
   - Instrumented checks verifying zero network calls on startup/log/editor save, in-memory tile cache eviction on background transition, zero plaintext location files in `cacheDir`, no plaintext `description`, `slot`, or `location` in `SavedStateHandle`/undo bundles, and photo EXIF/GPS stripping unchanged.
5. **Compose UI & Accessibility Instrumented Tests:**
   - End-to-end flows: Log Food (camera/skip -> editor -> log), Log Drink (one-off direct to editor -> save -> log), multi-item slotted Breakfast entry (`+ Add item`, mixed `Origin`s, Food + Drink together), filtering by type across mixed entries, attaching/editing/removing a location, and Undo delete restoring the full `LogEntry` with all child items and photos.
   - Accessibility checks verifying TalkBack semantics for single-item and multi-item entry cards, slot chips, connected button type selector, `Origin` filter chips, and keyboard/screen-reader location selection without map gestures.
6. **Export / Import Round-Trip Tests:**
   - Verify `.morsel` v3 round-trip for single-item and multi-item entries (including `slot`, `origin`, drinks, locations, per-item photos, and saved places), plus backward-compatible import of v1 and v2 archives.
