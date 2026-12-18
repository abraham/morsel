# End-to-End Encrypted Device Sync Specification

## 1. Purpose, Scope, and Design Principles

This specification defines **Device Sync (v1)**—an optional, end-to-end encrypted (E2EE) synchronization architecture for **Morsel** (`fyi.morsel`) over a user-owned **WebDAV (HTTPS)** folder. It targets Android (`minSdk = 34`) while defining a **platform-agnostic cryptographic, wire, and merge protocol** so future clients (iOS, desktop, web) can interoperate against the same encrypted vault.

This specification preserves every encryption, privacy, domain, navigation, UI, and device-support invariant in [`on-device-encryption.md`](./on-device-encryption.md), [`item-logging.md`](./item-logging.md), [`meal-planning.md`](./meal-planning.md), [`shopping-list.md`](./shopping-list.md), [`goals.md`](./goals.md), [`meal-balance.md`](./meal-balance.md), [`locations.md`](./locations.md), [`signals.md`](./signals.md), [`meal-notifications.md`](./meal-notifications.md), [`routing.md`](./routing.md), [`ui-style.md`](./ui-style.md), [`device-support.md`](./device-support.md), and [`glossary.md`](./glossary.md).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** are interpreted as described in RFC 2119 and RFC 8174 when, and only when, they appear in all capitals.

### Design Principles

1. **No Morsel servers or accounts:** Morsel MUST NOT operate a sync service, require accounts, or collect email addresses or hardware identifiers. Sync v1 targets user-owned WebDAV over HTTPS (Nextcloud, ownCloud, Fastmail Files, Koofr, Synology, or a self-hosted Caddy/Nginx WebDAV share). `deviceId` is a random, app-scoped UUID generated per vault membership. Storage calls sit behind a small `SyncStorage` interface so other backends MAY be added without changing the vault format.
2. **End-to-end encryption with standard primitives:** Every manifest, segment, and photo MUST be encrypted and authenticated client-side using **HKDF-SHA256**, **AES-256-GCM**, **HMAC-SHA256**, and **SHA-256**. The server sees only opaque ciphertext and coarse structural metadata (Section 9.2).
3. **State-based replication, not operation logs:** Each device publishes its **complete merged state**, split into 256 encrypted buckets. Merging two states is a per-field-group maximum over hybrid logical clock (HLC) versions, which is commutative, associative, and idempotent by construction. Devices converge regardless of delivery order, duplication, or how long a device was offline—without hash chains, snapshots, causal delivery, or tombstone expiry.
4. **Single-writer remote files:** Every remote file is either immutable with a unique name, or owned and overwritten only by one device. The only shared files are content-addressed photo blobs (identical plaintext by construction) and the vault pointer (written only on vault creation, re-key, or deterministic repair).
5. **Replica store separate from app tables:** Synced data lives in a foreign-key-free `sync_records` table. Morsel's existing Room tables become a deterministic **projection** of those records, so out-of-order arrivals, deletes, undo, and domain invariants (one logged entry per `(localDate, slot)`, one active plan per `(plannedDate, slot)`) are resolved by pure functions of state rather than by destructive writes.
6. **Offline-first:** Logging, planning, editing, and viewing MUST NEVER block on sync or network availability.
7. **Hardware-rooted local isolation preserved:** `morsel_db.key` and `morsel_photo.keyset` NEVER leave the device. Sync secrets and WebDAV credentials live in a dedicated `AndroidKeyStore`-wrapped `morsel_sync.key` with `setUnlockedDeviceRequired(true)`. Background sync respects locked-device boundaries.
8. **Strict opt-in, fail closed:** Sync is disabled by default with zero network activity until the user configures WebDAV and creates or joins a vault. Authentication failures on complete downloads MUST NOT mutate `morsel.db` or `filesDir/photos/`.

---

## 2. Cryptographic Architecture & Key Hierarchy

### 2.1 Local Android Key Isolation

Sync adds a third `AndroidKeyStore` domain alongside `fyi.morsel.db.kek` and `fyi.morsel.photo.kek` ([`on-device-encryption.md`](./on-device-encryption.md) Section 3):

```text
AndroidKeyStore (non-exportable AES-256-GCM, StrongBox preferred / TEE fallback, unlockedDeviceRequired=true)
├── fyi.morsel.db.kek.v<N>     ──▶ noBackupFilesDir/morsel_db.key        (never synced)
├── fyi.morsel.photo.kek.v<N>  ──▶ noBackupFilesDir/morsel_photo.keyset  (never synced)
└── fyi.morsel.sync.kek.v<N>   ──▶ noBackupFilesDir/morsel_sync.key      (sync secret bundle)
      AAD: "fyi.morsel:sync-state:v1:kek=<N>"
      Contains: vaultId (16 B), vaultKey (32 B), deviceId (16 B),
                webDav { baseUrl, username, passwordOrToken }
```

- **Storage & durability:** `morsel_sync.key` MUST use [`WrappedKeyFile`](../apps/android/app/src/main/java/fyi/morsel/data/crypto/WrappedKeyFile.kt) (`domain = "sync-state"`) with atomic `fsync` + rename writes ([`on-device-encryption.md`](./on-device-encryption.md) Section 6).
- **No credentials in `SharedPreferences`:** WebDAV URLs, usernames, passwords/app tokens, and `vaultKey` MUST NEVER be stored in `SharedPreferences` or `morsel.db`. Non-sensitive toggles (sync enabled, cadence, Wi-Fi-only photos, last status summary, recovery-phrase-backed-up flag) MAY live in `morsel_sync_prefs`.
- **Local re-encryption:** Downloaded records and photos are decrypted in memory and re-encrypted under the receiving device's own SQLCipher database and Tink `StreamingAead` photo keyset with fresh local `<uuid>.enc` filenames.
- **Buffer hygiene:** Unwrapped `vaultKey`, derived subkeys, recovery words, and WebDAV credentials MUST be zeroed in `finally` blocks immediately after use.

### 2.2 Vault Key Hierarchy

Each vault has a random 128-bit `vaultId` (UUIDv4) and a static 256-bit **`vaultKey`** from a CSPRNG. All subkeys MUST be derived with **HKDF-SHA256** (RFC 5869), `IKM = vaultKey`, `salt = vaultIdBytes` (16 raw bytes), `L = 32`:

| Subkey          | HKDF `info` (UTF-8)            | Purpose                                                                                  |
| --------------- | ------------------------------ | ---------------------------------------------------------------------------------------- |
| `vaultMacKey`   | `"morsel-sync:v1:vault-mac"`   | Authenticates the plaintext vault pointer (Section 4.2) and verifies recovery phrases.   |
| `deviceIdKey`   | `"morsel-sync:v1:device-id"`   | `deviceHash = hex(HMAC-SHA256(deviceIdKey, deviceIdBytes)[0..16])` (32 lowercase hex).   |
| `photoIdKey`    | `"morsel-sync:v1:photo-id"`    | `blobId = hex(HMAC-SHA256(photoIdKey, SHA-256(jpegBytes)))` (64 lowercase hex).          |
| `fileMasterKey` | `"morsel-sync:v1:file-master"` | Root for per-file AES-256-GCM keys bound to `fileSalt` and `relativePath` (Section 4.3). |

Every vault member holds `vaultKey`; there are no per-device signing keys. Any member can therefore write any record (Section 9.2).

### 2.3 Lost Devices & Re-Keying

1. **Server-side revocation (recommended):** Setup copy recommends a **per-device WebDAV app password**. Revoking a lost device's app password blocks it immediately without affecting other devices.
2. **Remove device:** **Settings → Device sync → Paired devices → Remove** lists the device in this device's manifest `removedDevices` (Section 4.4). A removed device that later reconnects pauses sync and requires re-pairing; its remote files are garbage-collected per Section 7.7.
3. **Reset & re-key vault:** Rotates `vaultKey` from a trusted device:
   1. Requires every visible photo blob to be present locally first (offering a one-time download that overrides Wi-Fi-only), because blobs must be re-encrypted under the new key.
   2. Generates a fresh `vaultId`, `vaultKey`, and `deviceId`, then uploads this device's full state, manifest, and photo blobs into `vaults/<newVaultId>/`.
   3. Only after all uploads succeed, overwrites `morsel-vault.json` to point at the new vault (the single atomic switch-over), then best-effort deletes `vaults/<oldVaultId>/`.
   4. Clears the local "Recovery phrase backed up" flag and prompts the user to record the new phrase, revoke any shared WebDAV password, and re-pair remaining devices.
   - Devices still holding the old key detect the pointer change (Section 7.5 step 2), pause, and re-pair via the **Merge** join flow, which preserves their local `sync_records` and HLC versions so edits made in the meantime merge exactly.

---

## 3. Device Pairing & Recovery Phrase

### 3.1 Mode A: QR Code Pairing (Primary)

```mermaid
sequenceDiagram
    participant A as Existing Device (A)
    participant U as User
    participant B as New Device (B)
    participant S as WebDAV Server (HTTPS)

    U->>A: Settings → Device sync → Pair another device
    A->>U: FLAG_SECURE QR code with PairingPayload (120 s auto-hide)
    U->>B: Scan QR code
    B->>S: GET morsel-vault.json, verify MAC with vaultKey
    B->>U: Show WebDAV host + vault ID prefix (+ Merge/Replace prompt if local data exists)
    U->>B: Confirm "Join vault"
    B->>B: New deviceId, write morsel_sync.key
    B->>S: Read all manifests, merge buckets, publish own manifest + segments
    A->>S: Next sync discovers B's manifest and merges B's state
```

1. **No PIN wrapper:** The QR code carries `PairingPayload` (Section 4.6) directly over the line-of-sight channel. A short PIN wrapper MUST NOT be used (a `10^6` keyspace is brute-forceable offline). Device A MUST hide and clear the QR from screen and memory after `120 s`, offering **"Show new QR code"**.
2. **Credentials:** Device A MAY omit `passwordOrToken` when the user prefers per-device app passwords; Device B then prompts for its own app password before joining.
3. **Confirmation:** Device B verifies the pointer MAC (Section 4.2), then displays the WebDAV host and an 8-character vault ID prefix before **"Join vault"**. No synthetic verification code derived from `vaultKey` is shown (anyone holding the QR payload could derive it).
4. **Scanner & hardening:** QR generation and scanning MUST use offline **ZXing Core (`com.google.zxing:core`, Apache-2.0)** over CameraX `ImageAnalysis` frames (no Google Play services or ML Kit downloads). `SyncPairDeviceRoute` MUST enforce `FLAG_SECURE` while mounted.

### 3.2 Mode B: 24-Word Recovery Phrase

The Recovery Phrase serves both as disaster recovery and as the pairing path for devices without a camera (`hasCamera == false`, per [`device-support.md`](./device-support.md)).

- **Encoding:** The phrase is the **BIP-39 English mnemonic encoding of the raw 32-byte `vaultKey`** (256 bits + 8-bit SHA-256 checksum = 24 words). Only the BIP-39 _entropy ↔ mnemonic_ mapping is used: there is **no** PBKDF2 seed derivation and **no** BIP-39 passphrase. Weak user-chosen passphrases MUST NOT protect sync vaults.
- **Viewing:** **Settings → Device sync → Recovery phrase** behind `FLAG_SECURE`: 24 numbered words in a 2-column grid with an optional 3-word confirmation quiz. Words are derived on demand from `morsel_sync.key` and are not persisted by the app. **Copy recovery phrase** explicitly copies all 24 words in order, separated by spaces, to the Android clipboard. The clip is marked sensitive to hide its preview. Copying does not mark the phrase as backed up.
- **Restore / cameraless join flow:**
  1. **Settings → Device sync → Join or restore vault → Use recovery phrase** (also offered on `StorageRecoveryScreen`).
  2. User enters the WebDAV URL and credentials; the app reads `morsel-vault.json`.
  3. User enters 24 words in an `IncognitoTextInput`-hardened field with BIP-39 prefix suggestions and live checksum validation.
  4. The app derives `vaultMacKey` for the pointer's `vaultId` and verifies the pointer MAC. Wrong words fail closed without creating keys or modifying local storage.
  5. On success, the device generates a fresh `deviceId`, writes `morsel_sync.key`, and runs the join flow (Section 7.4).

---

## 4. Remote Storage Layout & Wire Format

### 4.1 Directory Layout

```text
<sync-root>/                                   # user-configured WebDAV folder URL
├── morsel-vault.json                          # plaintext, MAC-authenticated pointer to the current vault
└── vaults/
    └── <vaultId>/
        ├── devices/
        │   └── <deviceHash>.mdev              # single-writer manifest, overwritten by its owner
        ├── segments/
        │   └── <deviceHash>/
        │       └── <bucket>-<segmentId>.mseg  # immutable, uniquely named encrypted bucket state
        └── blobs/
            └── <blobId[0..1]>/
                └── <blobId>.mblob             # immutable, content-addressed encrypted JPEG
```

- `bucket` is 2 lowercase hex characters (`00`–`ff`); `segmentId` is 32 lowercase hex characters from a CSPRNG.
- Readers MUST ignore unrecognized entries and hidden files (such as `.DS_Store`, `.part`, or `.tmp`).
- Every vault-relative path MUST match `^[a-z0-9._/-]+$`, contain no `..` segment or leading `/`, and be at most `256` characters.

### 4.2 Vault Pointer (`morsel-vault.json`)

```json
{
  "protocolVersion": 1,
  "vaultId": "550e8400-e29b-41d4-a716-446655440000",
  "mac": "<64-hex>"
}
```

- `mac = hex(HMAC-SHA256(vaultMacKey, utf8("morsel-vault:v1:" + vaultId)))`. Clients MUST verify `mac` with constant-time comparison before trusting `vaultId`.
- The pointer contains no user data, device names, counts, or timestamps. Because `mac` is a deterministic function of `vaultKey` and `vaultId`, any member MAY rewrite an identical pointer if it is missing.
- **Writes:** Created with `If-None-Match: *` on vault creation and overwritten only by **Reset & re-key vault**. After writing, the client MUST re-read the pointer and confirm it names its own `vaultId`; if another device won a concurrent creation, the client discards its new vault and offers to join the existing one.

### 4.3 Encrypted File Container (`MSYNC001`)

Every encrypted file—`.mdev`, `.mseg`, and `.mblob`—uses one big-endian, chunked **AES-256-GCM** stream with `64 KiB` plaintext chunks:

```text
+-----------------------------------------------------------------------+
| Unencrypted Header (71 bytes)                                         |
|   Bytes  0..7   : Magic ("MSYNC001", ASCII)                           |
|   Bytes  8..9   : formatVersion (uint16 = 0x0001)                     |
|   Byte  10      : cipherSuite (uint8, 0x01 = HKDF-SHA256+AES-256-GCM) |
|   Bytes 11..26  : vaultId (16 B raw UUID)                             |
|   Bytes 27..58  : fileSalt (32 B CSPRNG, unique per write)            |
|   Bytes 59..62  : chunkPlaintextSize (uint32 = 65536)                 |
|   Bytes 63..70  : totalPlaintextBytes (uint64)                        |
+-----------------------------------------------------------------------+
| Authenticated chunks i = 0 .. N-1, N = max(1, ceil(total / 65536))    |
|   fileKey = HKDF-SHA256(ikm  = fileMasterKey, salt = fileSalt,        |
|                         info = "morsel-sync:v1:file-key:" ||          |
|                                vaultIdBytes || utf8(relativePath))    |
|   nonce_i = be32(0) || be64(i)                                        |
|   aad_i   = Header[0..70] || utf8(relativePath) || be64(i) ||         |
|             finalByte (0x01 for i = N-1, else 0x00)                   |
|   chunk_i = AES-256-GCM(fileKey, nonce_i, plaintext_i, aad_i)         |
|             (ciphertext || 16-byte tag)                               |
+-----------------------------------------------------------------------+
expectedFileLength = 71 + totalPlaintextBytes + 16 × N
```

- **Path binding:** `relativePath` is relative to `vaults/<vaultId>/` (e.g., `segments/<hash>/3f-<id>.mseg`). Binding it into both `fileKey` and every chunk's AAD prevents renaming or substituting files across paths or types. A fresh `fileSalt` per write makes nonce reuse impossible even when a path is overwritten.
- **Size limits:** `totalPlaintextBytes` MUST be `<= 4 MiB` for `.mdev` and `<= 16 MiB` for `.mseg` and `.mblob`.
- **Payloads:** `.mdev` and `.mseg` contain **GZIP-compressed UTF-8 JSON**, streamed through the chunker. `.mblob` contains **raw EXIF-stripped JPEG bytes** (`<= 2048 px` longest edge, quality `85`, sourced from [`PhotoStore`](../apps/android/app/src/main/java/fyi/morsel/data/photo/PhotoStore.kt)); thumbnails are never uploaded.
- **Header validation:** Readers MUST check magic, `formatVersion == 1`, `cipherSuite == 1`, `vaultId`, `chunkPlaintextSize == 65536`, and size limits before decrypting.
- **Transient vs. integrity failures:**
  - **Transient (retry with backoff):** transport errors, timeouts, `5xx`, `404` for a file a manifest still references (owner may have just republished), or a download shorter than `expectedFileLength`.
  - **`.mseg` integrity failure (fail closed):** A complete download whose SHA-256 or length differs from the manifest entry, whose GCM tag fails, or whose decrypted content hash differs from `contentHash`. Segments are immutable and uniquely named, so this indicates tampering: the client MUST skip that peer bucket without mutating local state and surface an integrity error.
  - **`.mdev` / `.mblob` integrity failure:** These paths can be overwritten in place (`.mdev` by its owner, `.mblob` by concurrent identical uploads), so a torn read on a non-atomic server is possible. A complete-length authentication failure is retried on later cycles and surfaced as an integrity error only after it persists across `3` attempts spanning at least `1 hour`.
- **Photo verification:** Receivers MUST stream-decrypt `.mblob` into memory, verify `HMAC-SHA256(photoIdKey, SHA-256(bytes)) == blobId`, re-validate the JPEG via `PhotoProcessor`, regenerate the thumbnail, write both under local `PhotoCipher`, and zero plaintext buffers in `finally`.

### 4.4 Device Manifest (`devices/<deviceHash>.mdev`)

Owned and overwritten only by its device. It announces the device and the current encrypted segment for each non-empty bucket of its merged state.

```json
{
  "schemaVersion": 1,
  "minWriterSchemaVersion": 1,
  "deviceId": "9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f",
  "displayName": "Pixel 10",
  "platform": "ANDROID",
  "status": "ACTIVE",
  "manifestSeq": 57,
  "publishedAtMs": 1795717748254,
  "coveredManifests": {
    "<peerDeviceId>": 41
  },
  "removedDevices": [],
  "buckets": {
    "3f": {
      "contentHash": "<64-hex SHA-256 of canonical bucket bytes>",
      "recordCount": 212,
      "segmentId": "<32-hex>",
      "ciphertextSha256": "<64-hex>",
      "ciphertextLength": 18342
    }
  }
}
```

- **Authorship:** Readers MUST verify `deviceHash(deviceId)` equals the file name; a mismatch is an integrity failure.
- **`manifestSeq`:** Strictly increasing per device. Readers MUST remember the highest `manifestSeq` seen per peer and ignore (with a rollback warning) any lower value.
- **`status`:** `ACTIVE` or `LEFT` (best-effort final publish when the user turns sync off).
- **`coveredManifests`:** For each peer, the highest `manifestSeq` whose buckets this device has fully merged. Used only for garbage collection (Section 7.7).
- **`removedDevices`:** `deviceId`s this device's user removed. A device that finds itself listed in any `ACTIVE` manifest MUST pause and require re-pairing.
- **`minWriterSchemaVersion`:** The minimum `schemaVersion` a client must support to publish into this vault. A client whose maximum supported version is lower than the maximum of this value across `ACTIVE` manifests MUST switch to read-only sync and prompt the user to update Morsel.
- **Empty buckets** are omitted.

### 4.5 Bucket Segments (`segments/<deviceHash>/<bucket>-<segmentId>.mseg`) & Canonical Encoding

A segment contains every record (including deleted ones) in one bucket of the authoring device's merged state:

```json
{ "bucket": "3f", "records": [ ... ], "schemaVersion": 1 }
```

- **Bucket assignment:** `bucket = hex(SHA-256(utf8(entityType + "\n" + entityKey))[0])`. The bucket count is fixed at `256` for protocol v1.
- **Canonical bytes:** The plaintext before GZIP MUST be **canonical JSON**: object keys sorted by UTF-16 code units, no insignificant whitespace, strings escaped per RFC 8785, and **integers only** (no floating-point numbers anywhere in the wire format). `records` MUST be sorted by the ordinal UTF-8 byte order of `entityType + "\n" + entityKey`.
- **`contentHash`** = `hex(SHA-256(canonicalBytes))`. Because merged states are byte-identical once converged, peers whose bucket `contentHash`es match never re-download that bucket.
- **Record shape:**

  ```json
  {
    "entityKey": "550e8400-e29b-41d4-a716-446655440000",
    "entityType": "ENTRY",
    "groups": {
      "header": { "hlc": "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f", "value": { "...": "..." } },
      "lifecycle": {
        "hlc": "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f",
        "value": { "deleted": false }
      }
    }
  }
  ```

  Each **field group** is an independent last-writer-wins register `{ hlc, value }`. Field groups per entity type are defined in Section 5.2.

### 4.6 Pairing Payload (`morsel-pair://v1/<base64url>`)

```json
{
  "protocolVersion": 1,
  "vaultId": "<uuid>",
  "vaultKeyBase64": "<base64-32B-vault-key>",
  "webDav": {
    "baseUrl": "https://files.example.com/dav/morsel/",
    "username": "abraham",
    "passwordOrToken": "<optional>"
  }
}
```

---

## 5. Replicated Data Model & Merge

### 5.1 Sync Inclusion Matrix

| Data store / table                            | Synced? | Entity type(s)          | Notes                                                                                                                  |
| --------------------------------------------- | ------- | ----------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| `entries`                                     | **Yes** | `ENTRY`                 | Logged eating/drinking occasions. Local autoincrement `id`s are never serialized.                                      |
| `items`                                       | **Yes** | `ITEM`                  | Food and drink items.                                                                                                  |
| `item_photos`                                 | **Yes** | `ITEM_PHOTO`            | Metadata syncs in segments; JPEGs sync lazily as `.mblob`.                                                             |
| `saved_places`                                | **Yes** | `SAVED_PLACE`           | Starred places (UUID added in migration).                                                                              |
| `planned_entries` + `planned_entry_items`     | **Yes** | `PLANNED_ENTRY`         | Planned items embedded in the plan's `content` group, each with its own UUID.                                          |
| `goals`                                       | **Yes** | `GOAL`                  | SMART goals.                                                                                                           |
| `item_plate_overrides`                        | **Yes** | `ITEM_PLATE_OVERRIDE`   | Meal Balance overrides bound to a logged or planned item.                                                              |
| `phrase_plate_overrides`                      | **Yes** | `PHRASE_PLATE_OVERRIDE` | Personal Healthy Eating Plate rules.                                                                                   |
| `shopping_list_state` + `shopping_list_items` | **No**  | —                       | Ephemeral checklist, excluded from backups ([`shopping-list.md`](./shopping-list.md)); regenerates locally from plans. |
| `entry_drafts` + `entry_draft_items`          | **No**  | —                       | Process-death editor state ([`on-device-encryption.md`](./on-device-encryption.md) Section 8).                         |
| `signal_events`                               | **No**  | —                       | Local interaction counts; Signals derive from synced tables.                                                           |
| `SharedPreferences` (reminders, AI, OSM, UI)  | **No**  | —                       | Device-specific settings; a future protocol version MAY add opt-in preferences.                                        |

### 5.2 Entity Types, Keys & Field Groups

Every entity type has a `lifecycle` group (`{ "deleted": Boolean }`) plus the groups below. Fields marked `?` are omitted when null. Coordinates are encoded as integers `latitudeE7` / `longitudeE7` (degrees × 10⁷, rounded half away from zero). Enums serialize as canonical `UPPER_SNAKE_CASE` per [`glossary.md`](./glossary.md). Civil dates are `YYYY-MM-DD`; instants are UTC epoch milliseconds.

| `entityType`            | `entityKey`                                       | Groups and `value` fields                                                                                                                                                                                                                                                                                          |
| ----------------------- | ------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `ENTRY`                 | `entry.uuid`                                      | `header`: `slot?`, `consumedAt`, `localDate`, `location?` (`label`, `address?`, `latitudeE7?`, `longitudeE7?`, `osmType?`, `osmId?`, `source`), `createdAt`                                                                                                                                                        |
| `ITEM`                  | `item.uuid`                                       | `fields`: `entryUuid`, `position`, `type`, `origin?`, `description`, `createdAt`                                                                                                                                                                                                                                   |
| `ITEM_PHOTO`            | `photo.uuid`                                      | `fields`: `itemUuid`, `blobId`, `position`, `createdAt`                                                                                                                                                                                                                                                            |
| `SAVED_PLACE`           | `saved_place.uuid`                                | `fields`: `label`, `address?`, `latitudeE7?`, `longitudeE7?`, `osmType?`, `osmId?`, `createdAt`                                                                                                                                                                                                                    |
| `PLANNED_ENTRY`         | `planned_entry.uuid`                              | `content`: `batchId?`, `plannedDate`, `slot`, `plannedTime?`, `items` (`[{ uuid, position, type, description }]`), `createdAt`; `status`: `status` (`PLANNED`\|`SKIPPED`\|`LOGGED`), `loggedEntryUuid?`, `loggedAsPlanned?`                                                                                        |
| `GOAL`                  | `goal.uuid`                                       | `definition`: `title`, `motivationNote?`, `category`, `operator`, `targetCount`, `targetUnit`, `period`, `originsCsv?`, `slotId?`, `maxDriftMinutes?`, `cutoffMinute?`, `maxWindowMinutes?`, `keyword?`, `itemTypeFilter?`, `requireFlag`, `startDate`, `endDate?`, `createdAt`; `state`: `status`, `pinnedToHome` |
| `ITEM_PLATE_OVERRIDE`   | `LOGGED_ITEM:<itemUuid>` or `PLANNED_ITEM:<uuid>` | `fields`: `descriptionHash`, `spansJson`, `source`                                                                                                                                                                                                                                                                 |
| `PHRASE_PLATE_OVERRIDE` | `normalizedPhrase`                                | `fields`: `displayPhrase`, `categoriesCsv`                                                                                                                                                                                                                                                                         |

- Splitting groups lets concurrent edits to independent concerns both survive: an entry's time vs. one of its items' text, a plan's items vs. its logged/skipped status, a goal's definition vs. pinning it to Home.
- Room `updated_at` columns are projected as the wall-clock component of the record's greatest group HLC; they are not part of the wire format.

### 5.3 Hybrid Logical Clock (HLC)

Every group version is an HLC encoded as a fixed-width string so that ordinal string comparison equals tuple comparison:

```text
hlc = hex16(wallMs) "." hex8(counter) "." deviceId      // lowercase hex, canonical lowercase UUID
e.g. "000001a2191e561e.00000000.9f8c2a1b-4d3e-4f6a-9b8c-1a2b3c4d5e6f"
```

Each device persists its clock `(l, c)` in `sync_local_state`, updated in the same transaction as the write that uses it. With physical time `pt = Clock.millis()`:

- **Local write:** `l' = max(l, pt)`; `c' = (l' == l) ? c + 1 : 0`. The new group version is `(l', c', selfDeviceId)`.
- **Observing remote versions** (after merging a segment, using its greatest version `(lm, cm)`): `l' = max(l, lm, pt)`; `c'` = `max(c, cm) + 1` if `l' == l == lm`, `c + 1` if `l' == l`, `cm + 1` if `l' == lm`, else `0`.
- Because the local clock is always at least every version it has merged, **a local edit always beats every version this device has seen**, regardless of wall-clock skew. Wall time only decides between truly concurrent edits.
- A record with `wallMs >= 2^53` or `counter == 0xffffffff` is malformed; the containing segment MUST be rejected as an integrity failure (a deterministic, time-independent rule).
- **Clock warnings (advisory only):** If local time differs from the server's HTTP `Date` header by more than `5 minutes`, `SyncSettingsScreen` shows **"Check device clock"**. If a merged version's `wallMs` exceeds server-adjusted now by more than `5 minutes`, it shows **"Another device's clock is ahead"**. Neither warning blocks sync, because HLC ordering stays correct.

### 5.4 Merge Rule

`merge(a, b)` for two copies of the same `(entityType, entityKey)` takes, **for each group name present in either copy**, the register with the greater `hlc`. If both have the same `hlc` but different `value`s (only possible through a bug or tampering), the value whose canonical bytes compare greater wins. Unknown group names and unknown value fields are merged and preserved verbatim.

`merge` is commutative, associative, and idempotent, so any set of devices exchanging buckets in any order and any number of times converges to byte-identical canonical buckets. Records are never pruned: deleted records keep their last values (typically under 1 KB of text), so there is no tombstone expiry and no resurrection after long offline periods.

### 5.5 Projection into Room Tables

`SyncProjector` deterministically renders `sync_records` into the existing Room tables. Projection is a pure function of the record set.

1. **Visibility.** Define `alive(r) = !r.lifecycle.deleted || max(hlc of r's other groups) > r.lifecycle.hlc`, so **an edit concurrent with a delete restores the record**. A delete issued after seeing an edit always has the greater HLC and stays deleted.
   - `ENTRY` is visible if `alive`, or if any `alive` child `ITEM` has a `fields.hlc` greater than the entry's `lifecycle.hlc` (an item edited concurrently with its entry's deletion restores the entry with its retained header).
   - `ITEM` is visible if `alive` and its parent `ENTRY` is visible. `ITEM_PHOTO` is visible if `alive` and its parent `ITEM` is visible.
   - `PLANNED_ENTRY`, `SAVED_PLACE`, `GOAL`, and `PHRASE_PLATE_OVERRIDE` are visible if `alive`.
   - `ITEM_PLATE_OVERRIDE` is visible if `alive` and its target logged or planned item is visible.
   - Records whose parent has not arrived yet are retained and projected as soon as the parent becomes visible. Foreign keys exist only in Room tables, never in `sync_records`.
2. **Logged entries per `(localDate, slot)`.** Visible `ENTRY` records with a non-null `slot` are grouped by `(localDate, slot)`. Each group projects to **one** `entries` row:
   - Canonical member = smallest `(createdAt, entityKey)`; the row's `uuid`, `slot`, `consumedAt`, and `localDate` come from it.
   - `location` comes from the member with the greatest `header.hlc` among those with a non-null location.
   - Items of all members attach to the row, ordered by `(position, createdAt, itemUuid)` and compacted to `0..N-1`.
   - **Local edits to a merged entry** write the canonical member's `header`. Editing an item re-parents it to the canonical member (`fields.entryUuid`). Moving the merged entry to another date/slot re-parents all member items to the canonical member and deletes the other members. Deleting the merged entry deletes every member.
3. **Active plans per `(plannedDate, slot)`.** Visible `PLANNED_ENTRY` records are grouped by `(plannedDate, slot)` and project to **one** `planned_entries` row:
   - Canonical member = smallest `(createdAt, entityKey)`; content from the canonical member, with planned items unioned across members (members ordered by `(createdAt, entityKey)`, then item `position`), deduplicated by item UUID.
   - Displayed status uses precedence `LOGGED > SKIPPED > PLANNED` across members, taking `loggedEntryUuid`/`loggedAsPlanned` from the chosen member. This is a display rule only—each member's `status` group remains plain last-writer-wins, so **Undo (back to `PLANNED`) propagates normally**.
   - **Any local action on a merged plan** (edit, log, skip, undo, delete) first absorbs the members into the canonical member—copying the unioned items into its `content`—and deletes the non-canonical members, in one transaction. No sync collision ever surfaces as a user-skipped meal.
4. **Ordering & limits.** `items` and `item_photos` positions are compacted deterministically by `(position, createdAt, uuid)` to satisfy Room's `UNIQUE(parent, position)` indexes. If concurrent additions leave more than `EntryRepository.MAX_PHOTOS_PER_ITEM` (`5`) visible photos on one item, all MUST be retained, viewable, and deletable; the editor disables adding photos until the count drops below `5` and shows **"6 photos synced · remove one to add more"**.
5. **References.** `loggedEntryUuid` and override targets are resolved to local row IDs through the `(localDate, slot)` grouping. Unresolved references project as `null` and are re-projected when the referenced record becomes visible.
6. **Pending photos.** A visible `ITEM_PHOTO` whose blob is not yet stored locally projects with `file_name = NULL` and is enqueued for download; the UI shows a placeholder (Section 7.5 step 5).
7. **Side effects.** Projection MUST NOT capture into `sync_records` (no echo), MUST NOT emit `signal_events`, and after commit calls `mealReminderScheduler.rescheduleAll()`. Removing a photo row deletes its local encrypted files.

**Projection invariant:** After any sequence of local writes and remote merges, re-projecting every record from scratch MUST yield the same Room table contents (excluding autoincrement IDs). This is enforced by property tests (Section 11).

### 5.6 Forward Compatibility

- Unknown group names, value fields, and entity types are stored and republished verbatim. When a client rewrites a group, it MUST preserve unknown fields inside that group's `value`.
- A record with an unknown enum value or entity type is retained in `sync_records` but not projected, and the settings screen suggests updating Morsel.
- Incompatible semantic changes bump `minWriterSchemaVersion` (Section 4.4).

---

## 6. WebDAV (HTTPS) Transport

### 6.1 `SyncStorage` Interface

```kotlin
interface SyncStorage {
    suspend fun probe(): SyncProbeResult
    suspend fun get(relativePath: String): ByteArray?
    suspend fun openStream(relativePath: String): InputStream?
    suspend fun head(relativePath: String): RemoteObjectMeta?
    suspend fun put(relativePath: String, content: ByteArray, ifNoneMatch: Boolean = false): PutResult
    suspend fun putStream(relativePath: String, contentLength: Long, openSource: () -> InputStream): PutResult
    suspend fun list(relativeCollection: String): List<RemoteObjectMeta> // name, length, etag, lastModified
    suspend fun delete(relativePath: String)
}
```

All paths are validated per Section 4.1. A deterministic in-memory fake backs JVM tests.

### 6.2 `WebDavSyncStorage` Requirements

- **HTTP client:** MUST use **OkHttp** (`com.squareup.okhttp3:okhttp`, Apache-2.0, added to the version catalog). Android's `HttpURLConnection` rejects WebDAV methods such as `PROPFIND` and `MKCOL`. The client MUST set `followRedirects(false)` and `followSslRedirects(false)`, use no `Cache`, and keep the default no-op `CookieJar`. The existing OSM transport is unchanged.
- **Methods:** `OPTIONS`, `PROPFIND` (`Depth: 1`), `MKCOL`, `GET`, `HEAD`, `PUT`, `DELETE` (RFC 4918).
- **Authentication:** Vault-scoped OAuth 2.0 Bearer tokens (RFC 9728 Protected Resource Metadata + RFC 8414 Authorization Server Metadata + RFC 7591 public-client Dynamic Client Registration + RFC 7636 PKCE `S256` + RFC 8707 `resource` + RFC 9207 `iss` + `dav_url` token extension, performed in the device browser via `${applicationId}://oauth/callback`, with serialized OAuth 2.1 rotating refresh tokens persisted in `morsel_sync.key` format v2 and best-effort RFC 7009 revocation on disconnect/replacement), falling back to HTTP Basic (username + password/app token) or static Bearer token when a server does not advertise OAuth — always over TLS 1.2/1.3 only. OAuth tokens are never exported in QR pairing payloads; newly paired devices obtain their own per-device OAuth grant.
- **Probe:** Verifies HTTPS connectivity, authentication, write permission (write and delete a probe file), and availability of the HTTP `Date` header.
- **Collections:** Missing parent collections are created lazily with `MKCOL`, treating `201`, `301`, and `405` as present and caching known collections per sync cycle.
- **Conditional writes:** Only pointer creation uses `If-None-Match: *`. Protocol correctness never depends on servers honoring it; uniqueness comes from single-writer paths and random `segmentId`s.
- **Change detection:** Clients SHOULD skip downloading a manifest whose `getetag` (or `getlastmodified` + `getcontentlength`) is unchanged since the last cycle.
- **XML hygiene:** `PROPFIND` responses MUST be parsed with `DOCTYPE`/external entities disabled and a `<= 8 MiB` size bound.
- **Transport privacy:** Base URLs MUST use `https://`; URLs with embedded credentials MUST be rejected. Cross-origin redirects (scheme, host, or port change) MUST be rejected so credentials never leak; a single same-origin HTTPS redirect (e.g., trailing `/`) MAY be followed. Connect timeout `15 s`, read timeout `60 s`.
- **TLS:** Honors [`network_security_config.xml`](../apps/android/app/src/main/res/xml/network_security_config.xml) (system CAs only, no cleartext). **Deliberate v1 boundary:** self-signed and private-CA servers are unsupported; self-hosted servers need a publicly trusted certificate (e.g., Let's Encrypt or Tailscale HTTPS).

---

## 7. Android Sync Engine

### 7.1 Database Migration (`v8 -> v9`)

`MorselDatabase` increments from `8` to `9` with `MigrationTestHelper` coverage and exported schema JSON per [`CONTRIBUTING.md`](../CONTRIBUTING.md#database-migrations).

1. **Existing tables:**
   - `entries`: add `local_date TEXT NOT NULL` (ISO `YYYY-MM-DD`, backfilled from `consumed_at` in the device's current `ZoneId`) with index `(local_date, slot)`. All day- and slot-scoped queries (including `EntryRepository.findEntryForSlotOnDate` and calendar/Signals/Goals day bucketing) MUST switch to `local_date`, so entries logged in another time zone land on the day the writer saw.
   - `saved_places`: add `uuid TEXT NOT NULL` (unique index, backfilled).
   - `planned_entry_items`: add `uuid TEXT NOT NULL` (unique index, backfilled).
   - `item_photos`: add `uuid TEXT NOT NULL` (unique index, backfilled) and `blob_id TEXT` (computed lazily while sync is enabled); make `file_name` nullable (still unique) so pending remote photos can be represented.
2. **New sync tables** (all inside encrypted `morsel.db`, empty while sync is disabled):
   - `sync_records` (`entity_type`, `entity_key`, `bucket`, `record_json` (canonical), `max_hlc`, `parent_key`, `group_key`; PK `(entity_type, entity_key)`; indexes on `bucket`, `parent_key`, `group_key`). `parent_key` indexes parent/target references; `group_key` indexes `(localDate, slot)` / `(plannedDate, slot)` collision groups.
   - `sync_bucket_state` (`bucket` PK, `dirty`, `content_hash`, `published_content_hash`, `segment_id`, `ciphertext_sha256`, `ciphertext_length`, `record_count`).
   - `sync_own_segments` (`segment_id` PK, `bucket`, `state` (`PENDING` | `LIVE` | `RETIRED`), `changed_at`).
   - `sync_peers` (`device_id` PK, `device_hash`, `display_name`, `platform`, `status`, `max_manifest_seq`, `merged_manifest_seq`, `manifest_etag`, `min_writer_schema_version`, `last_seen_at`).
   - `sync_peer_buckets` (`device_id`, `bucket`, `content_hash`; PK `(device_id, bucket)`): the last merged hash per peer bucket.
   - `sync_local_state` (singleton: `hlc_wall_ms`, `hlc_counter`, `next_manifest_seq`, `last_synced_at`).
   - `sync_blob_queue` (`blob_id` PK, `photo_uuid`, `direction` (`UPLOAD` | `DOWNLOAD`), `state` (`PENDING` | `IN_PROGRESS` | `DONE` | `FAILED`), `byte_size`, `attempt_count`, `next_retry_at`).

All sync DAOs and services (`SyncRecordWriter`, `SyncProjector`, `SyncEngine`, `SyncRepository`) MUST live in `AppContainer.DatabaseGraph` so `EncryptedStorage.reset()` closes and recreates them.

### 7.2 Local Change Capture (`SyncRecordWriter`)

While sync is enabled, every repository mutation of a synced table (`EntryRepository`, `SavedPlaceRepository`, `PlannedEntryRepository`, `GoalRepository`, `MealBalanceOverrideRepository`) MUST call `SyncRecordWriter` **inside the same Room transaction**:

- Builds each affected group's canonical `value` from the new row state, compares it with the stored group, and bumps the HLC **only for groups whose canonical value changed**.
- Deletes set `lifecycle = { deleted: true }`. Cascaded child rows (items of a deleted entry, overrides of a deleted item) are **not** captured individually—projection hides them via visibility rules, so they can be restored if the parent is.
- Marks the affected buckets `dirty` and requests a debounced sync.
- When sync is disabled, capture is a no-op: offline-only users accumulate no sync rows.

### 7.3 Seeding

When records are created from pre-existing rows (vault creation, Merge join, or `.morsel` import while sync is enabled), each group's HLC is **seeded** as `(row.updated_at, 0, selfDeviceId)` (or `created_at` where no `updated_at` exists), then merged with any existing record by the normal rule. Imported historical data therefore never overrides newer edits or deletions already in the vault, and the local clock is advanced past the greatest seeded version.

### 7.4 Vault Creation & Joining

1. **Create:** After a successful probe with no pointer present, generate `vaultId`, `vaultKey`, and `deviceId`; write `morsel_sync.key`; seed `sync_records` from all synced tables (Section 7.3); compute `blob_id`s and enqueue all photos (`UPLOAD`); publish segments and manifest; then create the pointer (Section 4.2).
2. **Join with no local data** (`!hasExistingUserData`): Read every manifest, merge every bucket, project, enqueue visible photos (`DOWNLOAD`), then publish this device's manifest.
3. **Join with existing local data:** Before modifying anything, the setup flow MUST offer:
   - **Merge with this vault (default):** Seed local records (or keep existing `sync_records` when re-pairing after a re-key), merge all remote buckets, and project. Local `saved_places` matching a remote place by [`PlaceKey`](../apps/android/app/src/main/java/fyi/morsel/data/PlaceKey.kt) adopt the remote UUID instead of duplicating. Same-slot entries and same-slot plans combine through projection (Section 5.5). Enqueue local-only photos (`UPLOAD`).
   - **Replace local data with vault:** Delete local synced tables and photo files in one transaction, then join as in step 2.
   - **Cancel:** Abort without writing `morsel_sync.key` or changing local data.
4. **`.morsel` import while sync is enabled:** Imported rows are seeded and merged (Section 7.3), affected keys are re-projected, and imported photos are enqueued (`UPLOAD`).

### 7.5 Sync Cycle

A process-wide `Mutex` in `SyncEngine` serializes all cycles (manual, foreground, WorkManager).

1. **Preconditions:** `EncryptedStorage.status == StorageStatus.Ready`, device unlocked, sync enabled, and `morsel_sync.key` unwraps. If locked, skip and return `Result.success()` (never `Result.retry()`).
2. **Pointer check:** `GET morsel-vault.json`; verify `mac` and that `vaultId` matches. If it names another vault or fails verification, pause with **"Sync vault was re-keyed · Pair again"**. If missing while `vaults/<vaultId>/` exists, rewrite the identical pointer. Compare the server `Date` header for the clock warning (Section 5.3).
3. **Discover peers:** `PROPFIND vaults/<vaultId>/devices/`. For each `.mdev` other than its own whose ETag changed, download, decrypt, verify authorship and `manifestSeq` monotonicity, and update `sync_peers`. If this device appears in an `ACTIVE` peer's `removedDevices`, pause and require re-pairing. Enforce `minWriterSchemaVersion` (Section 4.4).
4. **Pull & merge:** For each peer bucket whose `contentHash` differs from both the local `content_hash` and `sync_peer_buckets`, download the segment, verify length and SHA-256 against the manifest, decrypt, verify `contentHash`, and validate records (bucket assignment, HLC well-formedness). Then, in **one Room transaction per segment**: merge records, re-project affected keys and their dependents (`parent_key`, `group_key`), observe HLCs, update `sync_peer_buckets`, mark the local bucket dirty if its content changed, and enqueue newly visible photos without local files (`DOWNLOAD`). When all of a peer's buckets are merged, set `merged_manifest_seq`.
5. **Photos (decoupled):**
   - Respects **"Sync photos on Wi-Fi only"** (default **ON**, via `ConnectivityManager.isActiveNetworkMetered`), with at most `2` concurrent transfers and per-blob exponential backoff (`30 s`, `2 min`, `10 min`, `1 h` cap).
   - **Upload:** `HEAD` the blob path; if a file with the expected length exists, mark `DONE`. Otherwise stream `PhotoStore.openDecryptedStream` into `.mblob` and `PUT`. Concurrent identical uploads are harmless because the plaintext is identical.
   - **Download:** verify per Section 4.3, write local encrypted files, set `item_photos.file_name`, and zero buffers.
   - **Placeholder UX:** `DayEntryCards` and `EditorPhotoSection` render a calm `surfaceContainerHigh` tile with a muted photo/Wi-Fi icon and a **"Download photo"** action that overrides Wi-Fi-only for that photo.
6. **Publish:** If any bucket is dirty, or `coveredManifests`/status changed:
   1. For each dirty bucket, build canonical bytes and `content_hash`. If it equals `published_content_hash`, clear `dirty`. Otherwise seal it to a new `segmentId`, record it as `PENDING` in `sync_own_segments`, and `PUT` it.
   2. Reserve the next `manifestSeq` (persist the increment first), then build and `PUT` the manifest.
   3. On success, in one transaction: mark new segments `LIVE`, mark replaced segments `RETIRED`, update `sync_bucket_state`, and clear `dirty` only for buckets whose `content_hash` is unchanged since sealing (edits made during upload stay dirty).
   - A crash before the manifest `PUT` leaves buckets dirty; the next cycle reseals with new `segmentId`s and the orphaned uploads are collected (Section 7.7). Readers never see a partially published state because a manifest is written only after all of its segments exist.
7. **Garbage collection** per Section 7.7.

### 7.6 Cadence (`WorkManager`)

| Trigger                 | Behavior                                                                                                                                           | Constraints                                                                                                        |
| ----------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------ |
| **App foreground**      | Debounced full cycle (`30 s` minimum since the last completed cycle).                                                                              | Active network.                                                                                                    |
| **Local mutation**      | Debounced `5 s` cycle while in foreground, coalescing rapid edits.                                                                                 | Active network; dirty buckets persist offline.                                                                     |
| **Periodic background** | `PeriodicWorkRequest` (`ExistingPeriodicWorkPolicy.UPDATE`); default every **6 hours** (options: `1 hour`, `6 hours`, `Daily`, `Foreground only`). | `NetworkType.CONNECTED` + `requiresBatteryNotLow = true`. The photo worker adds `UNMETERED` when Wi-Fi-only is on. |
| **Manual ("Sync now")** | Immediate cycle from `SyncSettingsScreen`, bypassing debounce with live progress.                                                                  | Warns if offline, or metered for photos.                                                                           |

- **Locked device:** All three wrapped keys require an unlocked device, so workers MUST check `KeyguardManager.isDeviceLocked` first and return `Result.success()` silently. Background sync therefore runs opportunistically while unlocked; foreground triggers keep day-to-day freshness.
- Sync MUST NOT use foreground services, high-priority wake locks, or ongoing notifications.
- `WorkManager` MUST use on-demand initialization (`Configuration.Provider` on `MorselApplication`, default `androidx.startup` initializer removed).

### 7.7 Remote Garbage Collection

Each rule only deletes files whose contents are provably covered elsewhere. All deletes are idempotent.

1. **Own segments (every cycle):** Delete own segments that are `RETIRED` or orphaned `PENDING` for more than `24 hours` (the grace period lets readers finish downloads referenced by the previous manifest). A weekly `PROPFIND` of the device's own segment collection removes unrecorded strays older than `24 hours`.
2. **Departed devices (at most daily):** A peer that is `LEFT`, or listed in any `ACTIVE` manifest's `removedDevices`, has its `.mdev` and segment collection deleted by any `ACTIVE` device once **every** `ACTIVE` manifest's `coveredManifests[peer]` is at least that peer's latest `manifestSeq`. Its records already live in every active device's merged state.
3. **Photo blobs (at most daily):** A device MAY delete `blobs/<xx>/<blobId>.mblob` only if, in its own merged state—having merged every `ACTIVE` peer's latest manifest in this cycle—every `ITEM_PHOTO` record referencing `blobId` is not visible and was hidden by a deletion whose HLC wall time is more than `30 days` old, **and** the blob's `getlastmodified` is more than `7 days` old (protecting uploads whose records are not yet published). Blobs with no referencing record at all also require the `7-day` age. A photo restored after the `30-day` window shows **"Photo unavailable"**.

No remote GC waits on offline peers: a device that returns after any amount of time simply merges current buckets.

---

## 8. Navigation, Routes & User Interface

### 8.1 Route Contracts

Four `@Serializable` routes join [`MorselRoutes.kt`](../apps/android/app/src/main/java/fyi/morsel/navigation/MorselRoutes.kt) and [`routing.md`](./routing.md):

```kotlin
@Serializable
data object SyncSettingsRoute

@Serializable
data class SyncSetupRoute(val mode: SyncSetupMode = SyncSetupMode.CHOOSE)

@Serializable
data object SyncPairDeviceRoute

@Serializable
data object SyncRecoveryPhraseRoute
```

- **No secrets in route arguments or `SavedStateHandle`:** WebDAV credentials, `vaultKey`, QR payloads, and recovery words live only in `ViewModel` memory and are cleared in `onCleared()`.
- **`SettingsScreen` entry point:** A **Device sync** row in [`SettingsScreen`](../apps/android/app/src/main/java/fyi/morsel/ui/settings/SettingsScreen.kt) (`Icons.Filled.Sync`) with a factual summary:
  - Disabled: `"Off · Data stays on this device only"`
  - Synced: `"Synced 4 min ago · 2 devices"` (locale-aware via `DateTimeFormatting`)
  - Syncing: `"Syncing…"`
  - Photos pending: `"Synced · 3 photos waiting for Wi-Fi"`
  - Error (`isErrorSummary = true`): `"Sync paused · Check storage connection"`, `"Sync vault was re-keyed · Pair again"`, or `"Update Morsel to keep syncing"`

### 8.2 Screens

All screens follow [`ui-style.md`](./ui-style.md): tonal cards (`surfaceContainerLow` on `surface`), sentence-case copy, no idle animations, `MaxContentWidth` on large screens, `48.dp` minimum touch targets, `IncognitoTextInput` on every text field, and TalkBack descriptions.

#### `SyncSettingsScreen` (hub)

```text
+--------------------------------------------------+
| <-  Device sync                                  |
|--------------------------------------------------|
|  +--------------------------------------------+  |
|  |  Synced · Today, 12:25 PM                  |  |
|  |  WebDAV · files.example.com                |  |
|  |  [ Sync now ]   [ Pair another device ]    |  |
|  +--------------------------------------------+  |
|                                                  |
|  PAIRED DEVICES (2)                              |
|  +--------------------------------------------+  |
|  |  Pixel 10 (This device)         Synced now |  |
|  |  ----------------------------------------- |  |
|  |  Pixel Tablet              Today, 12:10 PM |  |
|  +--------------------------------------------+  |
|                                                  |
|  SYNC OPTIONS                                    |
|  Background sync                  Every 6 hrs  > |
|  Sync photos on Wi-Fi only               [ ON ]  |
|  WebDAV server              files.example.com  > |
|                                                  |
|  RECOVERY & SAFETY                               |
|  Recovery phrase                  Not backed up >|
|  Reset & re-key vault                            |
|  Turn off sync on this device                    |
|  Delete remote sync data                         |
+--------------------------------------------------+
```

- **Sync off:** A calm explanation card ("Sync your encrypted food log across your own devices using your WebDAV server—no Morsel account or server") with **"Set up WebDAV sync"** and **"Join existing vault"**.
- **Paired devices:** Each peer row shows its last published time; a peer's overflow menu offers **Remove device** (Section 2.3), double-confirmed with a reminder to revoke its WebDAV app password.
- **WebDAV server:** Opens a dialog to test and update URL, username, or a rotated password/app token inside `morsel_sync.key` without re-pairing.
- **Reset & re-key vault:** Double-confirmed; runs Section 2.3 step 3.
- **Turn off sync on this device:** Best-effort publishes a final manifest with `status = "LEFT"`, then deletes `morsel_sync.key`, clears sync tables, and cancels WorkManager while keeping local meals and photos. Turning sync back on later joins as a new device using the Merge flow.
- **Delete remote sync data:** Double-confirmed; deletes `vaults/<vaultId>/` and `morsel-vault.json`, keeping local data intact, then turns sync off.

#### `SyncSetupScreen` (two steps)

- **Step 1 — Connect:** Starts with **WebDAV folder URL** (`https://…`) and **"Continue"**. Morsel probes for RFC 9728 / RFC 8414 OAuth support (including root server URLs and vault URLs). If OAuth is supported, it registers a public client and launches the device browser (`${applicationId}://oauth/callback`) with a fallback option to enter a username and password instead. If OAuth is not supported, it reveals **Username** and **Password or app token** (masked, show/hide) plus **"Test connection"** (`SyncStorage.probe()`), with actionable errors (`"HTTPS is required"`, `"Could not verify server certificate"`, `"Authentication failed"`, `"Folder is read-only"`).
- **Step 2 — Create or join:** If no pointer exists, create a vault (Section 7.4) and offer **"Pair another device"** and **"Back up recovery phrase"**. If a pointer exists, route to **"Join this vault"** (QR scan or recovery phrase) so an existing vault is never overwritten, including the Merge / Replace / Cancel prompt when local data exists.

#### `SyncPairDeviceScreen` & `SyncRecoveryPhraseScreen`

- Both MUST enable `FLAG_SECURE` in a `DisposableEffect` and restore the prior window flags on disposal.
- `SyncPairDeviceScreen` renders a black-on-white QR code (even in dark theme) inside a white quiet-zone container, a `120 s` auto-hide timer, and a **Use recovery phrase instead** link. The scanning device shows the WebDAV host and vault ID prefix before joining.
- `SyncRecoveryPhraseScreen` shows 24 numbered words in tabular-numeral cards with the warning "Anyone with these 24 words and access to your WebDAV folder can read your synced food log" and an optional **"Verify 3 words"** flow.

---

## 9. Privacy, Security & Threat Model

### 9.1 Manifest, Audit & Policy Alignment

1. **Manifest & `verifyReleaseManifestPrivacy`:** `INTERNET` and `ACCESS_NETWORK_STATE` are already allowlisted. `androidx.work:work-runtime-ktx` merges `WAKE_LOCK`, `FOREGROUND_SERVICE`, and `SystemForegroundService`. The app manifest MUST remove `FOREGROUND_SERVICE` and `SystemForegroundService` with `tools:node="remove"` (Morsel never calls `setForeground`), and `verifyReleaseManifestPrivacy` MUST allow `android.permission.WAKE_LOCK` (commented as WorkManager-only). All other invariants are unchanged (`allowBackup="false"`, complete `data_extraction_rules.xml`, HTTPS-only system-CA `network_security_config.xml`, `debuggable="false"`, optional `<uses-feature>`). Update the `network_security_config.xml` comment to mention sync.
2. **`EncryptedStorage.reset()`:** A confirmed wipe MUST cancel all sync work, destroy `morsel_sync.key` and `fyi.morsel.sync.kek.*` aliases, and clear `morsel_sync_prefs`. It MUST NOT delete remote files, so recovery onto another device remains possible.
3. **`PRIVACY.md`:** Section 3 (_Optional User-Initiated Network Features_) MUST document opt-in E2EE Device Sync to a user-configured HTTPS WebDAV server: Morsel runs no sync servers, data and photos are encrypted on-device before upload, and background sync runs only when enabled.
4. **No sensitive logging:** Release builds strip `android.util.Log` (`proguard-rules.pro`); debug logs MUST NEVER include `vaultKey`, recovery words, pairing payloads, WebDAV credentials, record contents, or photo filenames.

### 9.2 Threat Model

#### In Scope (Mitigated)

- **Honest-but-curious or compromised WebDAV server:** Cannot read meal text, times, locations, goals, plans, photos, or device names; cannot forge or modify segments, manifests, or blobs without failing authentication; cannot move files across paths; cannot run cross-vault photo confirmation attacks (vault-keyed `blobId`); cannot roll back a peer's manifest below a `manifestSeq` the reader has already seen.
- **Network attacker:** Mandatory TLS 1.2/1.3 with system CAs, plus application-layer encryption.
- **Lost or stolen device:** Server-side app-password revocation, **Remove device**, and optional **Reset & re-key vault**.
- **Locked-device extraction:** Sync keys and credentials are hardware-wrapped with `setUnlockedDeviceRequired(true)`.
- **Local leakage:** `FLAG_SECURE` on QR and phrase screens, `IncognitoTextInput` for credentials and words, and in-memory photo decryption with zeroed buffers.

#### Out of Scope (Explicit Boundaries)

- **Freeze, first-contact rollback, and split-view attacks:** Without an external witness, a malicious server can withhold new manifests, serve an old manifest to a device that has never seen a newer one, or show different devices different views. Merging is monotonic, so these attacks delay convergence but cannot roll back merged state.
- **Malicious vault member:** All members share `vaultKey` and can write any record with any HLC. Re-keying is the remedy.
- **Server metadata:** The host can observe sync timing, the number of device collections, segment counts, bucket churn, file sizes, and photo counts.
- **Compromised unlocked or rooted device:** Out of scope, as is data already synced to a lost device that an attacker unlocks.
- **Availability:** The server can delete ciphertext. Every device keeps a full local copy, and users retain `.morsel` exports.
- **Self-signed / private-CA servers:** Unsupported in v1 (Section 6.2).
- **Total device loss without a recovery phrase or `.morsel` archive:** The vault is permanently unrecoverable.

---

## 10. Cross-Platform Interoperability Contract

A conforming client implements:

1. **Primitives:** HKDF-SHA256 (RFC 5869), AES-256-GCM (NIST SP 800-38D, 96-bit nonce, 128-bit tag), HMAC-SHA256, SHA-256, and BIP-39 English entropy↔mnemonic encoding (no seed derivation).
2. **Container:** The 71-byte `MSYNC001` header, `64 KiB` chunk framing, nonce and AAD construction, `relativePath` binding, and exact HKDF `info` strings (Sections 2.2 and 4.3).
3. **Layout & manifests:** Sections 4.1, 4.2, and 4.4, including authorship checks and `manifestSeq` monotonicity.
4. **Canonical records:** Integer-only canonical JSON, bucket assignment, record ordering, `contentHash`, field groups, `E7` coordinates, and the HLC string format (Sections 4.5, 5.2, and 5.3).
5. **Merge & projection:** The merge rule (Section 5.4) and visibility/collision rules (Section 5.5), including unknown-field preservation and `minWriterSchemaVersion`.
6. **Conformance vectors:** This repository MUST ship golden vectors under `app/src/test/resources/sync/vectors/` covering HKDF derivations, pointer MAC, `deviceHash`, `blobId`, `MSYNC001` encode/decode, canonical bucket bytes and `contentHash`, HLC encoding and ordering, merge results, visibility and collision projections, and BIP-39 round-trips.

---

## 11. Implementation Plan & Verification

### Phases

Each step SHOULD land as its own pull request that leaves `main` releasable. Nothing is user-visible until step 5.3: the **Device sync** Settings row stays hidden in release builds until then. "Done when" names the checks from Required Verification below that each step must add and pass.

#### Phase 1 — Foundations (no network, no UI)

- **1.1 Schema migration:** Migration `v8 -> v9` adding the columns and sync tables in Section 7.1 (sync tables stay empty). _Done when:_ `MigrationTestHelper` preserves all records, generates unique UUIDs, backfills `local_date`, and allows null `file_name`.
- **1.2 `local_date` queries:** Switch `EntryRepository.findEntryForSlotOnDate` and all calendar, Signals, and Goals day bucketing to `entries.local_date`; set it on every insert and update. _Done when:_ existing logging, planning, and Goals tests pass, plus a test for an entry written in another time zone.
- **1.3 Key hierarchy:** HKDF subkeys, pointer MAC, `deviceHash`, and `blobId` (Section 2.2). _Done when:_ domain-separation tests and golden vectors pass.
- **1.4 `MSYNC001` codec:** Streaming encrypt/decrypt with path binding, size limits, and transient vs. integrity classification (Section 4.3). _Done when:_ tamper, truncation, cross-path, and cross-type tests and golden vectors pass with bounded memory.
- **1.5 Canonical records:** Record model, field groups, canonical JSON writer, bucket assignment, record ordering, and `contentHash` (Sections 4.5 and 5.2). _Done when:_ canonical-bytes stability tests and golden vectors pass.
- **1.6 HLC:** Clock rules, string encoding, malformed-value rejection, and persistence in `sync_local_state` (Section 5.3). _Done when:_ ordering, skew, and persistence tests and golden vectors pass.
- **1.7 BIP-39 codec:** Entropy ↔ mnemonic with the bundled English word list (Section 3.2). _Done when:_ round-trip, checksum-rejection, and golden-vector tests pass.
- **1.8 `SyncKeyManager`:** `fyi.morsel.sync.kek.*`, `morsel_sync.key` via `WrappedKeyFile`, and `EncryptedStorage.reset()` cleanup (Sections 2.1 and 9.1). _Done when:_ instrumented wrap/unwrap and reset tests pass.

#### Phase 2 — Local replica (no network)

- **2.1 Record mappers:** Row ↔ group-value mapping for every entity type, including `E7` coordinates and prefixed override keys. _Done when:_ round-trip tests show unchanged rows produce identical canonical values.
- **2.2 Merge:** The per-group merge rule with unknown-field and unknown-group preservation (Section 5.4). _Done when:_ property tests show commutativity, associativity, and idempotency.
- **2.3 Projector — independent entities:** `SAVED_PLACE`, `GOAL`, and `PHRASE_PLATE_OVERRIDE` with the `alive` rule. _Done when:_ edit-concurrent-with-delete and re-project-from-scratch tests pass.
- **2.4 Projector — entries, items & photos:** Parent visibility, entry restore via a newer item edit, children before parents, position compaction, more than `5` photos, and pending photos with null `file_name`. _Done when:_ the corresponding targeted cases in Required Verification item 2 pass.
- **2.5 Projector — collisions & references:** `(localDate, slot)` entry groups, `(plannedDate, slot)` plan groups with display-only status precedence, `loggedEntryUuid` and override resolution, and dependent re-projection via `parent_key`/`group_key`. _Done when:_ collision and reference tests pass, including no false `SKIPPED`.
- **2.6 Capture — independent entities:** `SyncRecordWriter` in `SavedPlaceRepository`, `GoalRepository`, and `MealBalanceOverrideRepository`, gated on the sync-enabled flag (Section 7.2). _Done when:_ capture is a no-op while disabled, and the projection invariant holds after random local writes.
- **2.7 Capture — entries & plans:** `SyncRecordWriter` in `EntryRepository` and `PlannedEntryRepository`, including absorbing members of merged entries and plans and Undo paths. _Done when:_ property tests mixing local writes and merges keep the projection invariant, and plan Undo propagates.
- **2.8 Seeding & import:** Seeded HLCs from existing rows, `PlaceKey` adoption for Merge, and `.morsel` import while enabled (Sections 7.3 and 7.4). _Done when:_ seeding never overrides newer vault state and import tests pass.

#### Phase 3 — Remote protocol

- **3.1 Storage abstraction:** `SyncStorage` and a deterministic in-memory fake with fault injection (truncated reads, `404`s, failed `PUT`s). _Done when:_ the fake passes a shared contract test suite that `WebDavSyncStorage` will also run.
- **3.2 Publish:** Dirty buckets, sealing segments, reserving `manifestSeq`, manifest upload, and post-commit bookkeeping (Section 7.5 step 6). _Done when:_ a crash before the manifest `PUT` exposes no partial state, and edits made during publish stay dirty.
- **3.3 Pull:** Peer discovery, manifest authorship and rollback checks, segment verification, merge + project transactions, unchanged-bucket skipping, and `coveredManifests` (Section 7.5 steps 3–4). _Done when:_ three instances on the fake converge byte-for-byte under random schedules.
- **3.4 Engine & vault lifecycle:** `SyncEngine` mutex, preconditions, pointer check and repair, vault creation, joining with Merge, Replace, and Cancel, concurrent-creation resolution, and `minWriterSchemaVersion` gating (all headless). _Done when:_ the engine and join tests in Required Verification item 3 pass.
- **3.5 Photo blobs:** `sync_blob_queue` upload and download, `HEAD`-based upload skip, verification, thumbnail regeneration, and backoff. _Done when:_ a two-instance photo round-trip leaves no plaintext on disk.
- **3.6 Garbage collection:** Own segments, departed devices, and blobs (Section 7.7). _Done when:_ GC tests for each grace window and coverage rule pass.
- **3.7 WebDAV over OkHttp:** `WebDavSyncStorage` with `PROPFIND`/`MKCOL`, ETag skipping, redirect and HTTPS rules, and XML hygiene (Section 6.2). _Done when:_ it passes the 3.1 contract suite and the WebDAV transport tests against a fake HTTP server.

#### Phase 4 — Scheduling & UI

- **4.1 WorkManager:** On-demand `Configuration.Provider`, manifest removals, `verifyReleaseManifestPrivacy` allowing `WAKE_LOCK`, `SyncWorker` with locked-device skip, periodic, foreground, and debounced triggers, and reminder rescheduling after merges (Sections 7.6 and 9.1). _Done when:_ `verifyReleaseManifestPrivacy` passes and the locked-device skip test passes.
- **4.2 Setup & Settings entry:** `SyncSetupRoute` (connect, test, create vault) and the **Device sync** row with status summaries, hidden in release builds. _Done when:_ Compose and accessibility tests pass for setup errors and success.
- **4.3 Sync hub:** `SyncSettingsRoute` with status, **Sync now**, paired devices, cadence, Wi-Fi-only toggle, and clock warnings. _Done when:_ UI tests cover the synced, syncing, error, and update-required states.
- **4.4 QR pairing:** `SyncPairDeviceRoute` (ZXing, `FLAG_SECURE`, `120 s` auto-hide), scanning, confirmation, and the Merge/Replace/Cancel prompt. _Done when:_ UI tests verify `FLAG_SECURE` and the join prompt.
- **4.5 Recovery phrase:** `SyncRecoveryPhraseRoute` viewer and 3-word check, plus phrase-based join and restore (including from `StorageRecoveryScreen`). _Done when:_ UI tests verify `FLAG_SECURE`, `IncognitoTextInput`, and wrong-phrase rejection.
- **4.6 Photo placeholders:** Pending-photo tiles and **Download photo** in `DayEntryCards` and `EditorPhotoSection`. _Done when:_ UI tests cover pending and downloaded states.
- **4.7 Management actions:** Update WebDAV credentials, Remove device, Turn off sync, Delete remote sync data, and Reset & re-key vault (Sections 2.3 and 8.2). _Done when:_ re-key switch-over, stale-device pause, and removed-device pause tests pass.

#### Phase 5 — Release

- **5.1 Documentation:** Update `PRIVACY.md`, `glossary.md`, `routing.md`, and the `network_security_config.xml` comment.
- **5.2 Field verification:** Multi-device runs against Nextcloud, Fastmail Files, and a Caddy WebDAV share, including offline edits, long-offline return, re-key, and photo sync on metered networks; `StrictMode` clean; `assembleRelease` passes.
- **5.3 Enable:** Show the **Device sync** row in release builds.

### Required Verification

1. **Crypto & wire (JVM):** HKDF domain separation; pointer MAC accept/reject; BIP-39 round-trip and checksum rejection; `MSYNC001` tamper, truncation, cross-path, and cross-type rejection; short-read vs. complete-length failure classification; manifest authorship and `manifestSeq` rollback detection; canonical-bytes stability and golden `contentHash` values; buffer zeroing.
2. **Merge & projection (JVM, property-based):**
   - Randomized operation sequences on 2–4 replicas, exchanged in random orders with duplication and arbitrary delays, MUST converge to byte-identical buckets and identical projected tables.
   - Re-projecting from scratch MUST equal incrementally maintained tables after any interleaving of local writes and merges.
   - Targeted cases: HLC beats wall-clock skew; concurrent header vs. item edits; plan content vs. status; goal definition vs. pin; edit-concurrent-with-delete restores; item edit restores a deleted entry; plan Undo (`LOGGED → PLANNED`, `SKIPPED → PLANNED`) propagates; same-slot entry and plan collisions combine without deletion or false `SKIPPED`; local actions on merged entries/plans absorb members correctly; children arriving before parents; more than `5` photos retained; unknown fields, groups, and entity types preserved; `minWriterSchemaVersion` read-only gate; seeding never overrides newer vault state.
3. **Engine & GC (JVM, in-memory `SyncStorage`):** Crash between segment `PUT`s and manifest `PUT` recovers without exposing partial state; edits made during publish stay dirty; unchanged buckets are not re-downloaded; own-segment GC respects the `24-hour` grace; departed-device GC waits for full coverage; blob GC respects the `30-day` deletion and `7-day` upload windows; `Remove device` pauses a returning removed device; re-key switch-over and stale-device pause; concurrent vault creation resolves to one vault; capture is a no-op when sync is disabled; Merge (with `PlaceKey` deduplication), Replace, and Cancel join flows; `.morsel` import while enabled.
4. **WebDAV transport (JVM, fake HTTP server):** `PROPFIND` parsing with XXE disabled and size bound, `MKCOL` handling, ETag-based manifest skipping, `HEAD`-based blob upload skip, `Date` parsing, cross-origin redirect rejection, and HTTPS enforcement.
5. **Instrumented (`androidTest`):**
   - `MigrationTestHelper` for `v8 -> v9`, preserving records, generating unique UUIDs, backfilling `local_date`, and allowing null `file_name`.
   - `AndroidKeyStore` wrapping of `morsel_sync.key`, locked-device worker skip, and `EncryptedStorage.reset()` cleanup.
   - Two isolated database + `PhotoStore` instances syncing through a shared in-memory `SyncStorage`: EXIF-stripped photo transfer, thumbnail regeneration, and no plaintext on disk.
   - Compose UI tests with `enableAccessibilityChecks()` for all four screens, verifying `FLAG_SECURE`, `IncognitoTextInput`, and empty, error, re-keyed, and update-required states.
6. **Build checks:** `npm run format:check`, `./gradlew spotlessCheck detektMain detektTest detektDebugAndroidTest lintDebug testDebugUnitTest verifyReleaseManifestPrivacy`, and `./gradlew assembleRelease`.
