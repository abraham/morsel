# On-Device Encryption

Morsel encrypts all persisted user data—meal entries, timestamps, photo metadata, full-size photos, and thumbnails—at the application layer before writing to disk. This complements Android's OS-level File-Based Encryption (FBE) with per-app hardware-backed keys, authenticated encryption, and strict controls to prevent plaintext data from leaking into caches, backups, or system snapshots.

Morsel targets `minSdk = 34` (Android 14+) and operates entirely offline with zero network permissions.

## Architecture Overview

User data is split across two independent cryptographic domains, each rooted in its own non-exportable master key inside `AndroidKeyStore`:

```text
AndroidKeyStore
├── fyi.morsel.db.master_key (AES-256-GCM, StrongBox preferred / TEE fallback)
│     └── wraps 32-byte random passphrase ──▶ noBackupFilesDir/morsel_db.key
│           └── keys SQLCipher ──▶ databases/morsel.db (meals, meal_photos)
│
└── fyi.morsel.photo.master_key (Tink AndroidKeysetManager master key)
      └── wraps Tink StreamingAead keyset ──▶ shared_prefs/morsel_photo_keyset_prefs.xml
            └── AES256_GCM_HKDF_4KB (with filename/role AAD)
                  ├── filesDir/photos/<uuid>.enc
                  └── filesDir/photos/<uuid>.thumb.enc
```

### On-Disk Storage Layout

| Artifact              | Path (app-private)                                                       | Protection                                                            |
| --------------------- | ------------------------------------------------------------------------ | --------------------------------------------------------------------- |
| Meal database         | `databases/morsel.db`                                                    | SQLCipher full-database encryption (`TRUNCATE` journal mode)          |
| Wrapped DB passphrase | `noBackupFilesDir/morsel_db.key`                                         | Versioned binary blob encrypted with `AndroidKeyStore` AES-256-GCM    |
| Photo keyset          | `shared_prefs/morsel_photo_keyset_prefs.xml` (key `morsel_photo_keyset`) | Tink keyset encrypted by `AndroidKeyStore` master key                 |
| Full-size meal photos | `filesDir/photos/<uuid>.enc`                                             | Tink Streaming AEAD (`AES256_GCM_HKDF_4KB`), AAD = `<uuid>.enc`       |
| Meal photo thumbnails | `filesDir/photos/<uuid>.thumb.enc`                                       | Tink Streaming AEAD (`AES256_GCM_HKDF_4KB`), AAD = `<uuid>.enc:thumb` |

Debug builds set `applicationIdSuffix = ".debug"` (`fyi.morsel.debug`), isolating debug Keystore aliases and app-private storage from release installs (`fyi.morsel`).

---

## 1. Database Encryption

Structured meal data (`meals` and `meal_photos` tables) is stored in a Room database backed by SQLCipher (`net.zetetic:sqlcipher-android`).

**Implementation:**

- [`MorselDatabase.kt`](../app/src/main/java/fyi/morsel/data/db/MorselDatabase.kt)
- [`DatabaseKeyProvider.kt`](../app/src/main/java/fyi/morsel/data/db/DatabaseKeyProvider.kt)
- [`DeferredOpenHelperFactory.kt`](../app/src/main/java/fyi/morsel/data/db/DeferredOpenHelperFactory.kt)
- [`AtomicFiles.kt`](../app/src/main/java/fyi/morsel/data/AtomicFiles.kt)

### Master Key (`AndroidKeystoreKeyWrapper`)

- **Keystore provider:** `AndroidKeyStore`
- **Alias:** `fyi.morsel.db.master_key`
- **Algorithm & parameters:** AES-256 (`KEY_ALGORITHM_AES`, 256-bit), `BLOCK_MODE_GCM`, `ENCRYPTION_PADDING_NONE`, `PURPOSE_ENCRYPT | PURPOSE_DECRYPT`, `setRandomizedEncryptionRequired(true)`
- **Hardware backing:** Key generation first attempts `setIsStrongBoxBacked(true)` to place the key in a dedicated hardware security module. If the device lacks StrongBox or rejects the key specification (`ProviderException`), it falls back to the TEE-backed Android Keystore.
- **Cipher transformation:** `AES/GCM/NoPadding` with a 128-bit GCM authentication tag and Keystore-generated IV.

### Database Passphrase Generation & Wrapping (`DatabaseKeyProvider`)

On first database open (synchronized under an internal lock):

1. Generates a 32-byte cryptographically random passphrase using `java.security.SecureRandom`.
2. Encrypts the 32 bytes with `AndroidKeystoreKeyWrapper`.
3. Encodes the wrapped key into a versioned binary envelope and writes it atomically to `noBackupFilesDir/morsel_db.key`.
4. Returns a defensive copy of the passphrase and zeroes its own local buffer in `finally`.

#### Wrapped Key File Format (`morsel_db.key`)

```text
+---------------+---------------+----------------------+---------------------------+
| Byte 0        | Byte 1        | Bytes 2 .. 2+ivLen-1 | Bytes 2+ivLen .. EOF      |
+---------------+---------------+----------------------+---------------------------+
| version (0x01)| ivLen (uint8) | GCM IV (1..255 B)    | Ciphertext + 16-B GCM tag |
+---------------+---------------+----------------------+---------------------------+
```

On subsequent opens, `DatabaseKeyProvider` reads and validates the file before unwrapping:

- Rejects truncated files, unknown format versions (`!= 1`), invalid IV lengths (`0` or exceeding remaining bytes), and unwrapped passphrases whose length is not `32` bytes.
- Tampered IV or ciphertext bytes fail GCM authentication with a `GeneralSecurityException`.

### Deferred Initialization & Passphrase Scrubbing

- **Off-main-thread startup:** `DeferredOpenHelperFactory` defers `System.loadLibrary("sqlcipher")` and Keystore/disk key access until Room opens the database on its background executor, preventing cold-start main-thread blocking. Debug builds enforce this via `StrictMode` (crashing on main-thread disk reads/writes originating from `fyi.morsel.*`).
- **Connection keying and memory hygiene:** SQLCipher retains a reference to the `ByteArray` passed into `SupportOpenHelperFactory` and reuses it whenever a connection is opened or reopened. `MorselDatabase` allocates a reusable 32-byte `passphraseBuffer` paired with a `SQLiteDatabaseHook`:
  - `preKey`: unwraps the passphrase from `DatabaseKeyProvider`, copies it into `passphraseBuffer`, and immediately zeroes the temporary array.
  - `postKey`: zeroes `passphraseBuffer` immediately after SQLCipher finishes keying the connection.
  - This ensures every connection (initial open, reopen, or pool connection) receives the real key without leaving the passphrase resident in the JVM heap between opens.
- **Journal mode:** `RoomDatabase.JournalMode.TRUNCATE` is configured explicitly rather than WAL, avoiding separate uncheckpointed `-wal` / `-shm` files while keeping SQLCipher connection behavior predictable.
- **R8 minification:** [`app/proguard-rules.pro`](../app/proguard-rules.pro) keeps `net.zetetic.**` so SQLCipher's JNI bindings remain intact in release builds.

---

## 2. Photo & Thumbnail Encryption

Meal photos and their thumbnails are encrypted as individual files using Google Tink (`com.google.crypto.tink:tink-android`) Streaming AEAD. Plaintext image bytes are processed strictly in memory and never written to disk.

**Implementation:**

- [`PhotoCipher.kt`](../app/src/main/java/fyi/morsel/data/photo/PhotoCipher.kt)
- [`PhotoStore.kt`](../app/src/main/java/fyi/morsel/data/photo/PhotoStore.kt)
- [`PhotoProcessor.kt`](../app/src/main/java/fyi/morsel/data/photo/PhotoProcessor.kt)
- [`EncryptedPhotoFetcher.kt`](../app/src/main/java/fyi/morsel/data/photo/EncryptedPhotoFetcher.kt)
- [`CaptureScreen.kt`](../app/src/main/java/fyi/morsel/ui/capture/CaptureScreen.kt)

### Cryptographic Primitive & Key Management (`TinkStreamingPhotoCipher`)

- **Primitive:** Tink `StreamingAead`
- **Key template:** `AES256_GCM_HKDF_4KB`
  - Uses HKDF-SHA256 with a fresh per-file random salt to derive a 256-bit AES-GCM content encryption key for each encrypted file.
  - Encrypts plaintext in 4 KB authenticated chunks with per-segment nonces and final-segment binding (preventing truncation, reordering, or modification).
- **Keyset management:** `AndroidKeysetManager` stores the Tink keyset encrypted inside `SharedPreferences` (`morsel_photo_keyset_prefs`, entry `morsel_photo_keyset`), wrapped by the `AndroidKeyStore` master key at `android-keystore://fyi.morsel.photo.master_key`.
- **Lazy initialization:** `StreamingAeadConfig.register()` and keyset loading run lazily on first encrypt/decrypt call, which occurs on `Dispatchers.IO`.

### In-Memory Capture, Processing & EXIF Stripping

1. **Camera capture (`CaptureScreen.captureToMemory`):** CameraX captures JPEGs directly into an in-memory `ByteArray` via `ImageCapture.OnImageCapturedCallback` on `Dispatchers.Default`. No temporary file is written to disk.
2. **Photo Picker import (`PhotoStore.importUri` / `importUris`):** Reads gallery images through `ContentResolver.openInputStream` using Android's System Photo Picker (requiring zero storage permissions).
3. **Single-pass decoding & metadata stripping (`AndroidPhotoProcessor`):**
   - Reads the source stream once into memory up to a `64 MiB` safety cap (`MAX_ENCODED_BYTES`).
   - Reads EXIF orientation and decodes via `ImageDecoder` (subsampled, software allocator), then zeroes the raw input byte array in `finally` because it may contain EXIF/GPS metadata.
   - Applies orientation without double-rotating CameraX captures, scales down without upscaling to:
     - Full photo: longest edge `<= 2048 px`, JPEG quality `85`
     - Thumbnail: longest edge `<= 320 px`, JPEG quality `80`
   - Re-encodes fresh JPEG byte arrays from pixel data, stripping all EXIF, GPS, camera model, and timestamp metadata.
4. **Heap scrubbing:**
   - `PhotoStore.importJpeg` zeroes the caller-supplied captured JPEG buffer in `finally`.
   - `PhotoStore.importStream` zeroes both `processed.fullJpeg` and `processed.thumbnailJpeg` in `finally` immediately after encryption completes.

### Filename Validation & Associated Data (AAD) Binding

- Generated filenames have the form `<UUID>.enc` (full) and `<UUID>.thumb.enc` (thumbnail), stored under `filesDir/photos/`.
- Every read and write validates the filename against a strict allowlist (`[A-Za-z0-9][A-Za-z0-9._-]*`, max length 200, disallowing `..`), preventing path traversal, hidden files, or separator injection.
- Each encrypted file is bound to its filename and role via Tink Streaming AEAD Associated Authenticated Data (AAD):
  - Full photo AAD: UTF-8 bytes of `<fileName>` (e.g., `550e8400-...enc`)
  - Thumbnail AAD: UTF-8 bytes of `<fileName>:thumb` (e.g., `550e8400-...enc:thumb`)
- Renaming a ciphertext file on disk or swapping a thumbnail with a full photo causes decryption authentication to fail.

### Decryption & Memory-Only Image Caching

- `MorselImageLoader` configures Coil with `.diskCache(null)` so decrypted image bytes are never cached to disk.
- `MorselApplication` implements `SingletonImageLoader.Factory` returning the same no-disk-cache `ImageLoader`, preventing any `AsyncImage` call that omits an explicit `imageLoader` parameter from falling back to Coil's default disk-caching singleton.
- `EncryptedPhotoFetcher` streams decrypted bytes directly from `PhotoStore.openDecryptedStream` into Coil's decoder. If a thumbnail file is missing, it falls back to decrypting the full photo using the full photo's AAD.
- `EncryptedPhotoKeyer` assigns distinct memory-cache keys (`<fileName>:full` vs. `<fileName>:thumb`).

### Cleanup & Orphan Sweeping

- Explicit photo deletions run on an application-owned `CoroutineScope` (`Dispatchers.IO`) so deletion finishes even if a screen's `viewModelScope` is cancelled immediately after navigation pop.
- If a multi-photo import is cancelled mid-batch, any files already written during that call are deleted before `CancellationException` propagates.
- On app startup (`MorselApplication.onCreate`), `PhotoStore.sweepOrphans` deletes any file in `filesDir/photos/` (including interrupted `.tmp` files) that is not referenced in `meal_photos` and has a `lastModified()` age exceeding 24 hours (`ORPHAN_MIN_AGE`). The 24-hour grace window prevents deleting uncommitted photos belonging to an active draft restored across process death.

---

## 3. Atomic & Durable Encrypted Writes

Both `DatabaseKeyProvider` (for `morsel_db.key`) and `PhotoStore` (for `.enc` and `.thumb.enc` files) write through [`writeFileAtomically`](../app/src/main/java/fyi/morsel/data/AtomicFiles.kt):

1. Writes data to a sibling temporary file (`<target>.tmp`), wrapping the underlying `FileOutputStream` so inner encrypting streams closing does not close the file descriptor prematurely.
2. Flushes the stream and calls `fileOut.fd.sync()` to persist file contents to storage.
3. Atomically renames `<target>.tmp` over `<target>`.
4. Performs a best-effort `FileChannel.force(true)` on the parent directory to make the rename durable across power loss.
5. Cleans up `<target>.tmp` in `finally` if any step fails before rename.

For photo imports, if writing the thumbnail fails after the full photo succeeds, both files are deleted in `finally`.

---

## 4. Supporting Privacy & Anti-Leakage Controls

Encryption at rest is paired with manifest, runtime, and build-time controls so plaintext data does not leave the encrypted boundary:

- **Cloud backup & device transfer disabled:** [`AndroidManifest.xml`](../app/src/main/AndroidManifest.xml) sets `android:allowBackup="false"` and references [`data_extraction_rules.xml`](../app/src/main/res/xml/data_extraction_rules.xml), which excludes `root`, `file`, `database`, `sharedpref`, and `external` from both `<cloud-backup>` and `<device-transfer>`.
- **Zero network, storage, or location permissions:** Only optional `CAMERA` is declared (`android:required="false"`). `ACCESS_NETWORK_STATE` (which libraries may attempt to merge) is explicitly removed via `tools:node="remove"`.
- **Recents screenshot protection:** [`MainActivity.onCreate`](../app/src/main/java/fyi/morsel/MainActivity.kt) calls `setRecentsScreenshotEnabled(false)` so the OS does not save unencrypted Recents preview snapshots containing meal descriptions or photos.
- **Release manifest audit:** The `verifyReleaseManifestPrivacy` Gradle task in [`app/build.gradle.kts`](../app/build.gradle.kts) inspects the merged release manifest (`SingleArtifact.MERGED_MANIFEST`) and `data_extraction_rules.xml`, failing the build if any unexpected permission appears, `allowBackup` is not `false`, `debuggable` is `true`, or any required backup/transfer exclusion domain is missing.

---

## 5. Threat Model & Known Boundaries

### Protected Against

- Offline inspection or extraction of app-private storage (database files, photo files, or key files) without access to the device's hardware-backed Android Keystore.
- Accidental leakage via Android cloud backups, device-to-device transfers, Coil disk caches, temporary camera files, EXIF/GPS metadata, or Android Recents screenshots.
- On-disk tampering with wrapped keys, SQLCipher pages, or encrypted photo chunks, as well as swapping or renaming photo files across meals or between full/thumbnail roles.
- Prolonged retention of raw SQLCipher passphrases or uncompressed/EXIF-bearing JPEG `ByteArray`s on the JVM heap.

### Intentional Trade-Offs & Limitations

- **No separate app passphrase or biometric lock:** Android Keystore master keys are not configured with `setUserAuthenticationRequired(true)` and there is no user-supplied app PIN. Access relies on the Android device lock screen; once the device is unlocked and the app is running, data decrypts transparently.
- **No key rotation or encrypted export/recovery:** Keys are non-exportable and bound to the local device's Android Keystore. Clearing app data, uninstalling Morsel, or resetting the device Keystore makes existing encrypted data permanently unrecoverable.
- **Transient in-memory and process-death state:** Decoded photos reside in Coil's in-memory cache and Android `Bitmap` allocations while the app is open, and JVM/ART `String` objects (such as meal descriptions in UI state) cannot be deterministically zeroed in memory. Unsaved editor/capture drafts (draft description text, eaten-at timestamp, and encrypted photo filenames) are stored in `SavedStateHandle` to survive Android process death.
- **Active runtime compromise:** Application-layer encryption cannot defend against an attacker with root privileges or runtime instrumentation on an unlocked device while Morsel is running.

---

## 6. Verification & Tests

| Test / Check                                                                                                         | Type              | What It Verifies                                                                                                                                                                                                                               |
| -------------------------------------------------------------------------------------------------------------------- | ----------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| [`DatabaseKeyProviderTest`](../app/src/test/java/fyi/morsel/data/db/DatabaseKeyProviderTest.kt)                      | JVM unit          | Key generation, non-plaintext persistence, consistency across instances, caller zeroing isolation, rejection of truncated/unsupported/tampered key files                                                                                       |
| [`DatabaseKeyProviderAndroidTest`](../app/src/androidTest/java/fyi/morsel/data/db/DatabaseKeyProviderAndroidTest.kt) | Instrumented      | Round-trip wrapping/unwrapping using real `AndroidKeyStore` across provider instances                                                                                                                                                          |
| [`MorselDatabaseTest`](../app/src/androidTest/java/fyi/morsel/data/db/MorselDatabaseTest.kt)                         | Instrumented      | Disk file does not begin with `SQLite format 3`, deferred off-main-thread key loading, connection close/reopen re-keying after `postKey` buffer wipe, cross-session persistence                                                                |
| [`PhotoStoreTest`](../app/src/test/java/fyi/morsel/data/photo/PhotoStoreTest.kt)                                     | JVM unit          | Encrypted full/thumbnail round-trip (no JPEG magic bytes or plaintext on disk), AAD rejection on file rename, plaintext buffer zeroing, filename allowlist / path-traversal rejection, cancellation cleanup, orphan sweeping with grace window |
| [`PhotoStoreAndroidTest`](../app/src/androidTest/java/fyi/morsel/data/photo/PhotoStoreAndroidTest.kt)                | Instrumented      | Real Tink + `AndroidKeyStore` encryption, un-decodable ciphertext on disk, downscaling, and EXIF GPS stripping                                                                                                                                 |
| [`EncryptedPhotoFetcherTest`](../app/src/androidTest/java/fyi/morsel/data/photo/EncryptedPhotoFetcherTest.kt)        | Instrumented      | Coil `diskCache == null`, full/thumbnail decryption with distinct cache keys, thumbnail-to-full fallback                                                                                                                                       |
| `verifyReleaseManifestPrivacy`                                                                                       | Gradle build task | Merged release manifest permissions, `allowBackup="false"`, `debuggable != "true"`, and complete `data_extraction_rules.xml` domain exclusions                                                                                                 |
| `StrictMode` (debug builds)                                                                                          | Runtime check     | Fails debug runs if `fyi.morsel.*` performs Keystore/DB/file I/O on the main thread                                                                                                                                                            |
