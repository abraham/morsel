# On-Device Encryption Specification

## 1. Purpose, Scope, and Principles

This specification defines the target on-device encryption and data-protection architecture for **Morsel**, an offline-first Material 3 Android food-logging application targeting `minSdk = 34` (Android 14+).

The key words **MUST**, **MUST NOT**, **REQUIRED**, **SHALL**, **SHOULD**, **SHOULD NOT**, and **MAY** in this document are to be interpreted as described in RFC 2119.

### Design Principles

1. **Application-layer encryption everywhere:** All persisted user data—meal descriptions, timestamps, photo metadata, full-size photos, thumbnails, drafts, and user-initiated exports—MUST be encrypted with authenticated encryption before touching persistent storage, layering per-app cryptographic isolation on top of Android's OS-level File-Based Encryption (FBE).
2. **Hardware-rooted keys, zero-friction unlock:** Device-local keys MUST be rooted in non-exportable `AndroidKeyStore` keys backed by StrongBox when available (TEE fallback) and restricted to unlocked device state. No separate app PIN, password, or biometric prompt is required so fast meal logging remains frictionless whenever the device is unlocked.
3. **Zero plaintext leakage:** Plaintext meal text, unencrypted images, EXIF/GPS metadata, temporary camera captures, image disk caches, OS backups, and Recents thumbnails MUST NOT be written to persistent storage.
4. **Domain separation and context binding:** Every storage domain uses independent key material and binds ciphertext to explicit domain, version, and object metadata via Associated Authenticated Data (AAD).
5. **Fail closed:** Corrupted, truncated, downgraded, or tampered keys, database files, photos, or export archives MUST fail authentication and MUST NOT silently fall back to plaintext or silently reset user data.
6. **User-controlled portable backups:** Automatic OS cloud backups and device transfers MUST remain disabled; backup and migration are supported exclusively through explicit, user-initiated, passphrase-encrypted `.morsel` archives.

---

## 2. Cryptographic Architecture & Key Hierarchy

Morsel MUST separate cryptographic material into three independent domains: two hardware-rooted device-local domains and one ephemeral passphrase-derived domain for portable exports.

```text
AndroidKeyStore (non-exportable, AES-256-GCM, StrongBox preferred / TEE fallback, unlockedDeviceRequired=true)
├── fyi.morsel.db.kek.v<N>
│     └── wraps 32-byte random DBK (AAD: domain + version + kekVersion)
│           └── noBackupFilesDir/morsel_db.key
│                 └── SQLCipher 4 raw 256-bit key ──▶ databases/morsel.db
│                       (meals, meal_photos, meal_drafts)
│
└── fyi.morsel.photo.kek.v<N>
      └── wraps Tink StreamingAead keyset (AAD: domain + version + kekVersion)
            └── noBackupFilesDir/morsel_photo.keyset
                  └── AES256_GCM_HKDF_4KB (AAD: domain + version + fileName + role)
                        ├── filesDir/photos/<uuid>.enc
                        └── filesDir/photos/<uuid>.thumb.enc

User-Initiated Export (ephemeral, device-independent)
└── User Passphrase + 16-byte random salt
      └── Argon2id ──▶ 32-byte ephemeral Export Key (EXK)
            └── Streaming AEAD (AES256_GCM_HKDF_4KB, AAD: raw archive header)
                  └── User-selected SAF URI (<name>.morsel)
```

### On-Disk Storage Layout

| Artifact              | Location (app-private)                 | Protection                                                                |
| --------------------- | -------------------------------------- | ------------------------------------------------------------------------- |
| Meal & draft database | `databases/morsel.db`                  | SQLCipher 4 AES-256-CBC + HMAC-SHA512 (`TRUNCATE` journal mode)           |
| Wrapped database key  | `noBackupFilesDir/morsel_db.key`       | Versioned envelope wrapped by `AndroidKeyStore` AES-256-GCM + AAD         |
| Wrapped photo keyset  | `noBackupFilesDir/morsel_photo.keyset` | Tink keyset serialized and wrapped by `AndroidKeyStore` AES-256-GCM + AAD |
| Full-size meal photos | `filesDir/photos/<uuid>.enc`           | Tink `AES256_GCM_HKDF_4KB`, AAD bound to filename and `full` role         |
| Meal photo thumbnails | `filesDir/photos/<uuid>.thumb.enc`     | Tink `AES256_GCM_HKDF_4KB`, AAD bound to filename and `thumb` role        |
| User-initiated backup | User-chosen SAF document (`*.morsel`)  | Argon2id + Streaming AEAD, AAD bound to serialized archive header         |

Debug builds MUST use a distinct application ID (`applicationIdSuffix = ".debug"`) so debug Keystore aliases and app-private files are completely isolated from release installs.

---

## 3. Hardware Key Management (`AndroidKeyStore`)

### Key Encryption Key (KEK) Generation

Every `AndroidKeyStore` KEK (`fyi.morsel.db.kek.v<N>`, `fyi.morsel.photo.kek.v<N>`) MUST be generated with `KeyGenParameterSpec`:

- **Provider:** `AndroidKeyStore`
- **Algorithm:** `KEY_ALGORITHM_AES`, `256` bits
- **Purposes:** `PURPOSE_ENCRYPT | PURPOSE_DECRYPT`
- **Block mode & padding:** `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`
- **Cipher transformation:** `AES/GCM/NoPadding` with a `128`-bit authentication tag
- **Nonce enforcement:** `setRandomizedEncryptionRequired(true)` (Keystore generates a fresh 96-bit IV on every encrypt call; caller-supplied IVs MUST NOT be used for encryption)
- **Device unlock requirement:** `setUnlockedDeviceRequired(true)` so hardware rejects key operations while the device is locked
- **Hardware backing:** Generation MUST first request `setIsStrongBoxBacked(true)`. On `ProviderException` (such as `StrongBoxUnavailableException`), it MUST fall back to the TEE-backed `AndroidKeyStore`.
- **No app-level biometric gating:** `setUserAuthenticationRequired` MUST NOT be enabled, keeping unlock transparent whenever the device itself is unlocked.

### Wrapped Key Envelope Format

Both `morsel_db.key` and `morsel_photo.keyset` MUST use a self-describing, authenticated binary envelope:

```text
+---------------+-------------------+---------------+--------------------+---------------------------+
| Byte 0        | Bytes 1..2        | Byte 3        | Bytes 4..4+ivLen-1 | Bytes 4+ivLen .. EOF      |
+---------------+-------------------+---------------+--------------------+---------------------------+
| formatVersion | kekVersion (u16)  | ivLen (uint8) | GCM IV (1..255 B)  | Ciphertext + 16-B GCM tag |
+---------------+-------------------+---------------+--------------------+---------------------------+
```

- All multi-byte integers MUST be encoded in big-endian byte order.
- The KEK alias for decryption MUST be derived from `kekVersion` (e.g., `fyi.morsel.db.kek.v1`).
- The AES-GCM encryption and decryption calls MUST supply domain-bound AAD containing the domain tag, `formatVersion`, and `kekVersion` (e.g., UTF-8 `"fyi.morsel:db-key:v1:kek=1"` or `"fyi.morsel:photo-keyset:v1:kek=1"`).
- On read, the loader MUST validate minimum byte length, supported `formatVersion`, non-zero `ivLen`, and remaining ciphertext length (`>= 16` bytes for the GCM tag) before invoking the cipher, failing closed on any violation.

### Key Rotation & Failure Handling

- **KEK rotation:** Generating a new KEK (`v<N+1>`), re-wrapping the existing secret into a new envelope, durably writing the envelope via atomic rename, and deleting the old KEK alias (`v<N>`) MUST be supported without re-encrypting bulk data.
- **Data key rotation:**
  - **Photos:** Tink keysets natively support adding a new primary `AES256_GCM_HKDF_4KB` key while retaining previous keys in the keyset for transparent decryption of existing files. New photos MUST always encrypt under the primary key.
  - **Database:** Database key rotation MUST use SQLCipher's `PRAGMA rekey` paired with a two-phase durable commit (write pending wrapped key file, execute `PRAGMA rekey`, atomically replace `morsel_db.key`, delete pending file) so power loss at any point leaves the database recoverable.
- **Unrecoverable key loss:** If an `AndroidKeyStore` KEK is missing or corrupted while encrypted data files exist on disk, the app MUST fail closed and surface a clear recovery error to the user (offering restore from a `.morsel` export or explicit user-confirmed reset). It MUST NOT silently delete data or regenerate keys behind the user's back.

---

## 4. Database Encryption (SQLCipher)

Structured meal records, photo associations, and active editor drafts MUST reside in a Room database backed by SQLCipher (`net.zetetic:sqlcipher-android`).

### Cryptographic & SQLite Configuration

- **Database key (DBK):** `32` bytes (256 bits) generated from `java.security.SecureRandom`.
- **Keying mode:** Because the DBK has full 256-bit cryptographic entropy, it SHOULD be passed to SQLCipher in raw 256-bit key mode (`x'<64 hex chars>'`) so SQLCipher uses the 256-bit key directly (with SQLCipher's random per-database salt for HMAC key derivation) without unnecessary PBKDF2 startup latency.
- **SQLCipher 4 parameters:**
  - Cipher: AES-256-CBC with per-page `HMAC_SHA512` authentication (`cipher_page_size = 4096`, `cipher_plaintext_header_size = 0`).
  - `PRAGMA cipher_memory_security = ON` MUST be enabled so SQLCipher zeroes freed native memory pages.
- **SQLite anti-leakage pragmas:**
  - `PRAGMA secure_delete = ON` MUST be enabled so deleted meal entries and overwritten draft text are zeroed on disk rather than left in SQLite freelist pages.
  - `PRAGMA temp_store = MEMORY` MUST be enabled so SQLite never spills temporary sort or query tables to unencrypted files on disk.
  - `RoomDatabase.JournalMode.TRUNCATE` MUST be used so uncheckpointed `-wal` / `-shm` sidecar files do not linger on disk.
- **R8 / ProGuard:** Release builds MUST retain SQLCipher JNI classes and methods (`-keep class net.zetetic.** { *; }`).

### Deferred Initialization & Passphrase Buffer Lifecycle

- **Off-main-thread opening:** Loading `libsqlcipher`, reading `morsel_db.key`, and invoking `AndroidKeyStore` MUST be deferred via a lazy `SupportSQLiteOpenHelper.Factory` until Room opens the database on its background executor. No Keystore IPC or database file I/O may occur on the main thread.
- **Just-in-time keying & zeroing:** Because SQLCipher retains a reference to the key `ByteArray` supplied to `SupportOpenHelperFactory` across connection opens and reopens, the factory MUST pair a reusable key buffer with a `SQLiteDatabaseHook`:
  - `preKey`: unwraps the DBK from `morsel_db.key`, encodes/copies it into the reusable buffer, and immediately zeroes all intermediate key arrays in `finally`.
  - `postKey`: zeroes the reusable key buffer immediately after SQLCipher completes connection keying.
- **Closed-connection hygiene:** Every unwrapped key copy returned by the key provider MUST be zeroed in `finally` immediately after use.

---

## 5. Photo & Thumbnail Encryption (Tink Streaming AEAD)

Meal photos and thumbnails MUST be encrypted individually on disk using Google Tink `StreamingAead`. Plaintext image bytes MUST NEVER touch persistent storage.

### Primitive & Keyset Storage

- **Primitive:** Tink `StreamingAead` with template `AES256_GCM_HKDF_4KB` (HKDF-SHA256 per-file key derivation with fresh random salt, 256-bit AES-GCM, 4 KB authenticated ciphertext segments, and final-segment authentication preventing truncation or reordering).
- **Keyset persistence:** The Tink keyset MUST be persisted inside `noBackupFilesDir/morsel_photo.keyset` using the authenticated wrapped-key envelope (Section 3) and written atomically (Section 6), rather than stored in `SharedPreferences`.
- **Lazy off-main-thread initialization:** Tink registration and keyset unwrapping MUST occur lazily on `Dispatchers.IO`.

### In-Memory Capture, Import & Metadata Stripping

1. **Camera capture:** CameraX MUST capture JPEGs directly into an in-memory `ByteArray` via `ImageCapture.OnImageCapturedCallback` on a background executor. Temporary files MUST NOT be used.
2. **Gallery import:** Library photos MUST be imported via Android's System Photo Picker (`ContentResolver.openInputStream`) with zero storage permissions.
3. **Bounded single-pass decoding:** Image sources MUST be read once into memory with a strict upper bound (`64 MiB` maximum encoded input) to prevent OOM denial-of-service from hostile providers.
4. **EXIF/GPS stripping & normalization:**
   - EXIF orientation MUST be applied once (avoiding double rotation on CameraX JPEGs that carry both EXIF orientation and `ImageInfo.rotationDegrees`).
   - Images MUST be decoded via `ImageDecoder` (subsampled to bound peak memory), scaled down without upscaling to full (`<= 2048 px` longest edge, JPEG quality `85`) and thumbnail (`<= 320 px` longest edge, JPEG quality `80`), and re-encoded as fresh JPEGs from raw pixels so all EXIF, GPS, camera, timestamp, IPTC, XMP, and embedded thumbnail metadata is stripped.
5. **Memory scrubbing:**
   - Raw captured JPEG bytes, encoded source bytes, and processed plaintext full/thumbnail JPEG `ByteArray`s MUST all be zeroed in `finally` blocks immediately after processing or encryption completes.
   - Intermediate `Bitmap` instances MUST be recycled in `finally`.

### Naming, Path Safety & AAD Binding

- Encrypted photo files MUST reside in `filesDir/photos/` with random UUIDv4 filenames:
  - Full photo: `<uuid>.enc`
  - Thumbnail: `<uuid>.thumb.enc`
- Every read, write, and delete MUST validate the filename against a strict allowlist (`[A-Za-z0-9][A-Za-z0-9._-]*`, max length `200`, no `..`) AND verify that the resolved canonical path remains strictly inside `filesDir/photos/`.
- Every encryption and decryption stream MUST bind domain, version, filename, and role via AAD:
  - Full photo AAD: UTF-8 `"fyi.morsel:photo:v1:<fileName>:full"`
  - Thumbnail AAD: UTF-8 `"fyi.morsel:photo:v1:<fileName>:thumb"`
- Renaming a file on disk, substituting one meal's photo for another, or swapping a thumbnail with a full photo MUST fail AEAD decryption.

### Decryption, Caching & Memory Eviction

- The image loader (Coil) MUST disable disk caching (`.diskCache(null)`) and MUST be registered as the application-wide `SingletonImageLoader.Factory` so no UI code path can accidentally create a disk-caching fallback loader.
- Full photos and thumbnails MUST use distinct memory-cache keys (`<fileName>:full` vs. `<fileName>:thumb`).
- If a thumbnail file is missing on disk, decryption MAY fall back to the full photo using the full photo's AAD.
- The in-memory decoded image cache SHOULD be cleared when the app moves to the background (`ProcessLifecycleOwner` `ON_STOP` / `onTrimMemory(TRIM_MEMORY_UI_HIDDEN)`) so decrypted bitmaps do not linger in RAM while the app is unused.

### Deletion & Orphan Garbage Collection

- Explicit photo deletions MUST execute on an application-scoped `CoroutineScope` (`Dispatchers.IO`) so UI navigation or `ViewModel` cancellation cannot abort disk deletion.
- Cancelling a multi-photo import mid-batch MUST delete all files already written by that batch before `CancellationException` propagates.
- Startup/periodic orphan cleanup MUST delete unreferenced files and interrupted `.tmp` files in `filesDir/photos/` only once their `lastModified()` age exceeds a safety grace window (`24 hours`), ensuring in-flight imports and active drafts survive process death.

---

## 6. Atomic & Durable File Writes

Every write to a key file (`morsel_db.key`, `morsel_photo.keyset`) or encrypted photo file (`*.enc`, `*.thumb.enc`) MUST use a durable atomic write protocol:

1. Create a sibling temporary file (`<target>.tmp`) inside the target directory with owner-only permissions (`0600`).
2. Stream ciphertext through a wrapper that prevents inner encrypting streams from closing the underlying `FileOutputStream` prematurely.
3. Flush all buffers and call `FileDescriptor.sync()` (`fsync`) on the temporary file before closing it.
4. Atomically rename `<target>.tmp` over `<target>`.
5. Perform a best-effort `FileChannel.force(true)` on the parent directory so the rename is durable across power loss.
6. Delete `<target>.tmp` in `finally` if any step fails before rename succeeds.

Compound writes (such as full photo + thumbnail) MUST delete all created sibling files if any file in the group fails to write.

---

## 7. User-Initiated Encrypted Export & Import

Because OS cloud backups and device transfers are disabled, users MUST be able to create and restore portable encrypted backups (`.morsel` archives) on demand without granting storage permissions.

### Access & Passphrase Handling

- Export and import MUST use Android's Storage Access Framework (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`).
- Exports MUST be encrypted with a user-controlled passphrase—either an app-generated high-entropy recovery passphrase (`>= 128` bits of entropy, displayed once to the user) or a user-chosen passphrase meeting a minimum strength requirement (`>= 12` characters with strength feedback).
- Passphrase inputs MUST use `CharArray` / mutable UTF-8 `ByteArray` buffers (avoiding long-lived `String` copies where possible) and MUST be zeroed in `finally` immediately after key derivation.

### Key Derivation (Argon2id)

Each export MUST derive a fresh 32-byte ephemeral Export Key (EXK) using **Argon2id** (RFC 9106):

- **Salt:** `16` bytes from `java.security.SecureRandom` (unique per export)
- **Memory cost (`m`):** `>= 65,536 KiB` (`64 MiB`)
- **Time cost (`t`):** `>= 3` iterations
- **Parallelism (`p`):** `1`
- **Output length:** `32` bytes (256 bits)

The EXK MUST be zeroed in `finally` immediately after constructing the streaming cipher.

### Archive Container Format (`.morsel`)

An export file consists of an unencrypted, self-describing binary header followed immediately by a Tink `AES256_GCM_HKDF_4KB` ciphertext stream:

```text
+-------------------------------------------------------------------+
| Header (unencrypted, passed verbatim as Streaming AEAD AAD)       |
|   Bytes 0..7    : Magic ("MORSEL01", 8 bytes ASCII)               |
|   Bytes 8..9    : Format version (uint16, 0x0001)                 |
|   Byte  10      : KDF ID (0x01 = Argon2id)                        |
|   Byte  11      : Cipher ID (0x01 = AES256_GCM_HKDF_4KB)          |
|   Bytes 12..15  : Argon2id memory KiB (uint32)                    |
|   Bytes 16..19  : Argon2id iterations (uint32)                    |
|   Byte  20      : Argon2id parallelism (uint8)                    |
|   Byte  21      : Salt length (uint8, 16)                         |
|   Bytes 22..37  : Random salt (16 bytes)                          |
+-------------------------------------------------------------------+
| Encrypted Payload (Streaming AEAD, AAD = raw Header bytes 0..37)  |
|   Length-prefixed UTF-8 JSON manifest (schemaVersion, exportedAt, |
|   meals with stable UUIDs, timestamps, descriptions, photo list)  |
|   followed by length-prefixed EXIF-stripped full JPEG entries     |
+-------------------------------------------------------------------+
```

- All multi-byte integers MUST be big-endian.
- The **entire raw header** MUST be passed as AAD to the Streaming AEAD primitive so any modification or KDF-downgrade attempt on the header fails authentication.
- Exports MUST stream directly into the SAF output stream; plaintext archive payloads MUST NOT be staged on disk.
- Thumbnails SHOULD be omitted from the archive and regenerated during import to minimize export size.

### Import Validation & Restoration

1. **Header & DoS bounds:** Before running Argon2id, the importer MUST verify the magic bytes, format version, algorithm IDs, salt length (`16`), and enforce upper bounds on KDF parameters (`m <= 262,144 KiB`, `t <= 16`, `p <= 4`) so a hostile archive cannot exhaust device memory or CPU.
2. **Fail-closed verification:** Wrong passphrases or tampered headers/chunks MUST fail AEAD decryption before any local meal or photo records are modified.
3. **Re-encryption under device keys:** Every imported photo MUST be re-validated (size bounds, JPEG decoding, EXIF stripping, regenerated thumbnail) and encrypted under the target device's local Tink photo keyset with fresh local UUID filenames.
4. **Transactional atomicity:** Database inserts MUST commit inside a single Room transaction. If import fails or is cancelled mid-stream, all newly written photo files MUST be deleted and the transaction rolled back.
5. **Deduplication:** Meals SHOULD carry a stable UUIDv4 so importing an archive into a non-empty log can skip or merge duplicate entries deterministically.

---

## 8. Process-Death State, UI & Platform Anti-Leakage Controls

### Encrypted Draft Persistence

- Unsaved meal drafts (description text, eaten-at timestamp, attached photo list) MUST NOT be stored in plaintext inside Android `SavedStateHandle` bundles, which are serialized across IPC into `system_server` across process death.
- Active drafts MUST be persisted in an encrypted `meal_drafts` table inside SQLCipher, with `SavedStateHandle` storing only an opaque draft UUID and encrypted photo filenames. Draft rows MUST be deleted once saved or discarded (and swept if abandoned past the orphan grace window).

### Screen, Input & System Surface Hardening

- **Recents thumbnails:** `MainActivity.onCreate` MUST call `setRecentsScreenshotEnabled(false)` so the OS never saves unencrypted Recents preview bitmaps.
- **Optional screenshot blocking:** The app MAY expose an opt-in setting enabling `WindowManager.LayoutParams.FLAG_SECURE` for users who also want to block manual screenshots and screen recording.
- **Keyboard & autofill hygiene:** Meal description text inputs SHOULD disable personalized keyboard learning (`IME_FLAG_NO_PERSONALIZED_LEARNING`) and mark fields `IMPORTANT_FOR_AUTOFILL_NO` so third-party keyboards and autofill providers do not cache or cloud-sync meal entries.
- **No sensitive logging:** Release builds MUST NOT log meal descriptions, photo filenames, file paths, keys, passphrases, or decrypted sizes.

### Manifest, Backup & Permission Invariants

- **Permissions:** Only optional `android.permission.CAMERA` (`android:required="false"`) and `android.permission.INTERNET` (exclusively for user-initiated OpenStreetMap lookups, governed by [`item-logging.md`](./item-logging.md) Section 6) MAY be declared. Storage permissions MUST NOT be present, and location permissions are limited to those allowed by `item-logging.md` Section 6. `ACCESS_NETWORK_STATE` MUST be explicitly stripped (`tools:node="remove"`).
- **Backup & transfer exclusions:** `AndroidManifest.xml` MUST set `android:allowBackup="false"` and reference `data_extraction_rules.xml` excluding `root`, `file`, `database`, `sharedpref`, and `external` for both `<cloud-backup>` and `<device-transfer>`.
- **Release hardening:** Release builds MUST set `isMinifyEnabled = true`, `isShrinkResources = true`, and `debuggable = false`.

---

## 9. Threat Model & Boundaries

### In-Scope Threats (Mitigated)

- Offline extraction or inspection of app-private files (`databases/`, `files/photos/`, `noBackupFilesDir/`) when the device is locked or without access to the device's `AndroidKeyStore`.
- Unintended plaintext persistence via OS cloud backup, automatic device transfer, temporary camera files, EXIF/GPS metadata, image disk caches, SQLite temp/freelist/WAL files, Recents snapshots, keyboard learning caches, or `SavedStateHandle` IPC bundles.
- On-disk tampering, truncation, ciphertext swapping/renaming across photos or roles, wrapped-key substitution, and `.morsel` export header downgrade attacks.
- Lingering raw database keys, export passphrases, or EXIF-bearing JPEG byte buffers on the JVM heap after operations complete.

### Out-of-Scope Threats (Explicit Boundaries)

- **Physical access to an unlocked device:** By design, keys unlock transparently while the device is unlocked to preserve fast meal logging; protection against physical access relies on the Android device lock screen.
- **Compromised runtime or rooted device:** Application-layer encryption cannot defend against an attacker with root privileges, kernel compromise, or active runtime instrumentation while the device is unlocked and Morsel is running.
- **Weak user-chosen export passphrases:** Argon2id raises offline brute-force cost substantially, but a short or dictionary passphrase chosen by the user remains vulnerable to offline guessing if the `.morsel` file is exposed.
- **Permanent data loss without export:** Because device-local keys are non-exportable and OS cloud backups are disabled, uninstalling Morsel, clearing app data, or losing the device without a user-initiated `.morsel` export renders local data permanently unrecoverable.

---

## 10. Required Verification & Compliance Checks

A conforming implementation MUST enforce these invariants in automated verification:

1. **Key wrapping & envelope tests (unit + instrumented):** Verify AES-256-GCM wrapping with `AndroidKeyStore`, `setUnlockedDeviceRequired(true)`, StrongBox-with-TEE-fallback handling, domain-bound AAD rejection, format-version/length validation, tamper rejection, and KEK rotation.
2. **Database encryption tests (instrumented):** Verify `morsel.db` does not begin with `SQLite format 3`, `secure_delete` and `temp_store = MEMORY` are active, `libsqlcipher` and Keystore calls never run on the main thread, `preKey`/`postKey` buffer scrubbing works across connection close/reopen and pooling, and `PRAGMA rekey` succeeds atomically.
3. **Photo encryption & pipeline tests (unit + instrumented):** Verify no JPEG magic bytes or plaintext appear on disk, EXIF/GPS metadata is stripped, full/thumbnail AAD rejects file renames and role swaps, path traversal and invalid filenames are rejected, all plaintext `ByteArray` buffers are zeroed after import, cancellation cleans up partial batches, and orphan sweeping respects the 24-hour grace window.
4. **Image loader tests (instrumented):** Verify Coil `diskCache == null`, `SingletonImageLoader.Factory` returns the no-disk-cache loader, full and thumbnail memory cache keys are distinct, and memory cache evicts on background transition.
5. **Export / import tests (unit + instrumented):** Verify `.morsel` round-trip across separate keystores/devices, wrong-passphrase rejection without mutating existing data, header-tamper / KDF-downgrade AAD failure, hostile KDF parameter bounds rejection, transactional rollback on mid-import failure, and passphrase/key buffer zeroing.
6. **Build-time privacy audit:** A Gradle verification task MUST inspect the merged release manifest (`SingleArtifact.MERGED_MANIFEST`) and `data_extraction_rules.xml`, failing the build on any unexpected permission, `allowBackup != "false"`, `debuggable == "true"`, or missing exclusion domain.
7. **Debug runtime enforcement:** Debug builds MUST enable `StrictMode` failing on any main-thread disk I/O originating from `fyi.morsel.*`, ensuring key unwrapping and database initialization remain strictly off the main thread.
