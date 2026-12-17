# Nivra — Security, Encryption and Recovery Design

> **Architecture supersession note:** The Room/SQLCipher database gate in Sections 5 and 9 is historical and no longer applies after the user chose no app database. See `Nivra_Drive_Canonical_File_Storage_Architecture.md` for the current direction: Drive canonical storage plus encrypted local files for offline work.

**Status:** Engineering proposal; not a security-reviewed implementation.  
**Product constraint:** Nivra is a new application. Do not reuse Notekin code, key formats, ciphertext envelopes, identifiers or sync protocol.  
**Critical implementation status (updated):** The user rejected an app-owned database. The Room prototype has been removed and replaced by an AES-GCM encrypted file-based offline cache. The app now has a provisional Argon2id/AES-GCM passphrase gate and local-only key envelope; Drive key transfer/sync and independent security review are not complete. Use synthetic/test content only; do not put real private notes in the starter.  
**AI boundary:** Inference must remain on-device, with no cloud fallback or hidden upload.

## 1. Security goals

1. Protect note content and attachment bytes at rest on a powered-off/lost device, subject to Android compromise and device-unlock caveats.
2. Keep local editing/search usable offline.
3. If Drive sync is later enabled, encrypt content on the device before upload; Drive must not receive readable note content, attachments, Vault content, titles or tags.
4. Make device loss, Keystore invalidation, forgotten recovery secret, corrupted database and revoked Drive authorization explicit recovery states. Never silently wipe user data.
5. Keep local database encryption, Vault isolation, Drive end-to-end encryption and encrypted export as distinct layers with distinct keys/purpose separation.

## 2. Threat model

### Protect against

- Casual inspection of app-private files, SQLite files, backups and temporary exports after the device is locked or app process has stopped.
- A copied Drive app-data folder or leaked encrypted sync object without the user's recovery secret.
- Accidental logging, crash diagnostics, clipboard, notification, widget and recents-screen disclosure.
- Partial writes, duplicate retries, wrong password, malformed archive, interrupted restore and stale sync operations.
- Ordinary device loss where the user still has a separate recovery kit or a second already-authorized device.

### Out of scope / residual risk

- A compromised or rooted OS while the user has unlocked the device; an attacker controlling the running process can potentially read content and keys in use.
- Shoulder-surfing, coercion, screenshots taken by an authorized user, or physical observation.
- Password guessing when a weak recovery password is used; the app must enforce a strong KDF and communicate the limits.
- Availability of Google Drive, Android Keystore, a particular on-device model, or vendor system services.
- Claiming that “encrypted at rest” prevents all forensic recovery from flash storage or all memory disclosure.

## 3. Key hierarchy proposal (requires security review)

Use independent, random 256-bit keys generated with a cryptographically secure random source; use distinct keys per purpose. Never use a user's name, email, device ID or note ID as key material.

```text
Android Keystore non-exportable device wrapping key (per install)
  └─ wraps local database key (DBK) and local attachment cache key (LAK)

User-held recovery secret / recovery kit (not the Drive OAuth token)
  └─ KDF + per-account salt → recovery wrapping key (RWK)
       └─ wraps random sync root key (SRK)
            ├─ derives versioned note-envelope keys (HKDF context separation)
            ├─ derives attachment-envelope keys
            └─ derives encrypted manifest / tombstone keys

Separate Vault credential and salt
  └─ memory-hard password KDF → Vault wrapping key (VWK)
       └─ wraps random Vault data key (VDK)
```

### Key lifecycle rules

- Keystore key is non-exportable and used only to wrap local random keys. No raw user content key is stored in preferences or source constants.
- Local database and cache keys are generated independently from the Drive sync root. This prevents a local DB key from becoming a cross-device account credential.
- Recovery secret is shown once as a user-held recovery kit; the app must explain that losing it and all authorized devices may make remote ciphertext unrecoverable. Never transmit it to Nivra or Drive.
- Use a vetted KDF/library selected for Android compatibility; benchmark parameters on minimum-supported devices and record the concrete algorithm, version, salt length and work factors in an ADR. Do not invent parameters in UI code.
- Use a vetted HKDF for purpose-separated derived keys, with fixed domain-separation labels and protocol version.
- Vault data is separately keyed. Vault lock removes the in-memory key reference as best effort and clears sensitive transient UI state; disclose that runtime-memory guarantees are limited.
- Key rotation re-wraps or re-encrypts through a staged, validated process. Preserve the old key/envelope until the new copy is confirmed and recovery tested.

## 4. Cipher and envelope policy proposal

- For content encryption, use an audited authenticated-encryption library and AES-256-GCM with a 96-bit nonce, 128-bit tag, and strict per-key nonce uniqueness. Track a per-key monotonic counter or use a vetted random nonce design with collision analysis; never concatenate an unchecked random nonce and assume uniqueness without a usage limit.
- Bind envelope version, object type, opaque object ID, schema version and key epoch into AEAD associated data (AAD). AAD is authenticated but not secret.
- Every encrypted object includes a format version, key epoch, nonce and ciphertext/tag. Reject unknown versions and invalid tags without trying plaintext fallback.
- Store only the minimum routing metadata outside ciphertext. The exact Drive-visible metadata must be documented and consented before sync release.
- Never use home-grown encryption, unauthenticated CBC, custom password hashing, static IVs, or silent downgrade to plaintext.

## 5. Database encryption decision gate

The current app uses Room 2.8.5, which produces a plain SQLite database unless an encrypted driver/helper is configured. Do not claim it is encrypted.

Before implementing an encrypted DB, compare and spike:

- Room 2 + a currently maintained SQLCipher Android integration that supports Room's SQLite APIs.
- Room 3 + SQLCipher Android's SQLiteDriver integration, including exact stable versions, SQLCipher 16 KB page-size support, Android ABIs, license/edition implications, migrations, FTS support, performance, build size and native-library maintenance.
- An application-level encrypted content store with a non-sensitive index, only if database-level SQLCipher is not maintainable; explicitly analyze metadata leakage and query/index integrity.

Do not select a deprecated SQLCipher Android artifact or assume older `SupportSQLiteOpenHelper` examples work with Room 3. Verify the exact upstream release notes and integration examples before pinning versions. Add a build test proving that the DB file header is not standard plaintext SQLite and that wrong/missing keys fail closed without deleting or recreating it.

**No production user data until this gate is passed.** Any migration from the current plain test DB must either discard synthetic fixtures or use a tested, transactional encrypt-and-verify migration. Never silently reinterpret an old plaintext DB as encrypted.

## 6. Local data and file handling

- Use `noBackupFilesDir` or explicit Android backup/data-extraction exclusions for encrypted DBs, WAL/SHM files, attachment cache and key wrappers until a deliberate restore path is proven.
- Temporary decrypted exports are created only after user confirmation, in app-private cache, with narrow lifetime and cleanup; tell the user that external destinations may be unencrypted.
- Never place plaintext note bodies or key material in logs, analytics, clipboard history, notification text, widget previews, filenames, URI query parameters or crash breadcrumbs.
- Use opaque random attachment storage keys. Validate file type/size, atomically stage writes and commit the DB reference only after integrity/authentication checks.
- Keep Android `allowBackup` disabled for the starter; define explicit data-extraction rules before release.

## 7. Recovery and failure behavior

| Event | Required behavior |
|---|---|
| Keystore key missing/invalidated | Preserve DB/ciphertext; stop opening; explain recovery options. Never auto-delete or recreate the DB. |
| Wrong Vault credential | Generic authentication failure; bounded delay/rate limiting; no key/data deletion. |
| Recovery secret missing | Do not pretend Drive can restore; preserve local content and explain that remote ciphertext may remain unrecoverable. |
| Corrupt DB or AEAD tag failure | Quarantine copy, stop writes, offer verified export/recovery diagnostics without plaintext leakage. |
| Disk full / interrupted save | Roll back transaction or retain previous valid copy; no false “saved” state. |
| Drive revoked or offline | Keep local data unchanged, pause sync, retain outbox and show state. |
| Unknown envelope/schema version | Preserve opaque bytes; report unsupported version; do not downgrade or overwrite. |
| Restore archive invalid | Stage, validate manifest/counts/checksums/authentication; do not touch active DB. |

## 8. Test plan / release gates

- Unit tests for KDF parameter/version parsing, HKDF domain separation, AAD binding and envelope version rejection.
- Property/fuzz tests for envelope parser, archive paths, sizes, truncated payloads, wrong key, modified nonce/tag/AAD, duplicate IDs and unknown versions.
- Instrumented test on supported API levels/ABIs: create encrypted DB, close/reopen with right key, fail with wrong key, preserve after Keystore invalidation simulation, verify no silent destructive migration.
- SQLCipher page-size/16 KB packaging test and Google Play native-library inspection.
- Process kill during DB transaction, key wrapping, attachment staging, rotation, restore and sync acknowledgment.
- Accessibility/privacy review for Vault excluded from previews, notifications, widgets, search, AI context and normal export.
- Independent security review of key hierarchy, KDF, nonce strategy, recovery UX, migration and SQLCipher integration before real-user data.

## 9. Immediate implementation order

1. Keep starter labelled test-only and use synthetic fixture data.
2. Create ADR comparing exact Room 2/Room 3 + SQLCipher versions; confirm upstream support/licensing and 16 KB page behavior.
3. Build a throwaway crypto spike with no production data; get wrong-key/restore/migration tests passing.
4. Freeze key hierarchy and recovery UX after competent security review.
5. Integrate encrypted persistence before shipping user notes, then add attachment encryption and encrypted export.
6. Only after local security is sound, implement new Nivra-specific Drive E2EE protocol. Local AI remains on-device and must not ingest Vault data by default.

## Sources reviewed

- Android cryptography guidance: https://developer.android.com/privacy-and-security/cryptography
- Android backup guidance: https://developer.android.com/privacy-and-security/risks/backup-best-practices
- Room 3 release notes: https://developer.android.com/jetpack/androidx/releases/room3
- Room 2 release notes: https://developer.android.com/jetpack/androidx/releases/room
- SQLCipher for Android integration notes: https://www.zetetic.net/sqlcipher/sqlcipher-for-android/
- SQLCipher Room 3 support release note: https://www.zetetic.net/blog/2026/08/18/sqlcipher-4.18.0-release/

Research is used to identify integration choices only. This document is a proposal, not a cryptographic audit or proof of product security.
