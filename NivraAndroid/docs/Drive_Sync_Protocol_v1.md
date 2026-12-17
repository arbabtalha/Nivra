# Nivra — Drive Sync Protocol v1 (Proposal)

**Status:** Partial prototype now exists: AES-GCM operation payloads, file-backed outbox, Drive REST upload worker, and a first-install recovery path are implemented in source. This proposal is not fully implemented; no validated live transfer or two-device test has run.  
**Controlling requirements:** No app database. Google Drive is the durable canonical store. The app supports offline reads/writes through encrypted local files and uploads automatically after connectivity returns. On-device AI only.

## 1. Design constraints

- Never reuse Notekin's object names, manifest shape, protocol version, encryption key format or sync cursor.
- Google Drive `appDataFolder` is the intended remote namespace; request the narrow `drive.appdata` scope. It is hidden/app-specific, not a user-visible backup folder.
- Keep the local encrypted file replica usable while disconnected. Local save acknowledgement means **saved on this device**, never “uploaded.”
- Upload note/attachment payloads only after client-side encryption. No custom Nivra content backend or remote inference.
- Use immutable remote operation/blob objects for writes and reconciliation. Do not depend on overwriting one shared mutable manifest as the only record; simultaneous devices could lose updates.

## 2. Remote object set

All filenames are random UUIDs and contain no title, note ID, tag, notebook name, username, or content. Drive-visible file sizes and activity timing remain residual metadata; document this privacy limitation.

| Object | Purpose | Content inside authenticated ciphertext |
|---|---|---|
| `op/<random>` | Immutable mutation envelope; idempotent upload unit | protocol version, operation UUID, opaque entity ID, entity type, local revision, parent remote revision(s), operation kind, encrypted full snapshot or tombstone, client timestamp |
| `blob/<random>` | Immutable attachment chunk/object | opaque attachment ID, note ID, MIME/type, plaintext length, chunk index/count, encrypted bytes and integrity metadata |
| `checkpoint/<random>` | Optional acceleration snapshot; rebuildable | encrypted vector of acknowledged operation IDs/cursors and object heads |
| `profile/<random>` | Optional account profile object if user chooses to sync name/settings | encrypted profile schema/data; never rely on SharedPreferences as the synced record |

No plaintext manifest, note title, body, tag, notebook name, OCR text, audio transcript, Vault data, or AI prompt is sent to Drive. Use Drive `appDataFolder` parent metadata and random file names. The encrypted file body carries the Nivra protocol header; only minimum Drive API transport metadata is outside it.

## 3. Identifiers, revision and idempotency

- Each note/attachment has a random UUID generated once locally and preserved across devices after decrypting the envelope.
- Prototype operation IDs are SHA-256 of a local installation UUID, note UUID, and local revision. This prevents two devices at the same revision from colliding; the outbox stages the exact ciphertext for retry. This is a simplification of the independent random operation IDs proposed for a future fully specified protocol.
- Local file has monotonically increasing `localRevision`; a successful local write increments it transactionally with the encrypted local queue representation.
- Each operation records the remote base/head revision(s) it observed. A remote response is acknowledged only after the Drive file ID/revision and operation ID are committed to the encrypted local sync metadata.
- Duplicate operations with the same ID and ciphertext digest are ignored; same ID with different bytes is a protocol error and must not be overwritten.

## 4. Sync cycle

### Upload

1. Check sync consent and valid Drive auth; do not access Drive before the user connects it.
2. Acquire a per-account unique WorkManager reconciliation lease; use exponential backoff and jitter for transient errors.
3. Read pending local file revisions under a file lock/snapshot; build versioned operation envelope, encrypt using the account's sync key, and stage the exact ciphertext locally before network call.
4. Upload immutable operation/blob with random name under the appDataFolder. Require server-confirmed response; persist Drive file ID/revision and acknowledged operation ID to encrypted local metadata.
5. If editing happened during upload, acknowledge only the uploaded revision; keep the newer revision dirty.
6. A process death after remote upload but before local acknowledgement must lead to safe listing/deduplication on next run, not a second logical operation.

### Download and merge

1. List newly visible remote operation/checkpoint objects with pagination; optionally use Drive Changes API cursor only after initial reconciliation rules are tested.
2. Decrypt/authenticate each object; reject malformed/unknown versions without deleting the local cache or advancing the cursor.
3. Apply only operations whose parent heads are known. Missing parents trigger another fetch; invalid chain is quarantined as protocol error.
4. If remote and local heads are independent, preserve both as conflict versions and expose a user resolution copy. Do not resolve with last-write-wins.
5. Atomically update encrypted local working files and sync cursor only after all received objects in a page have been validated and safely applied.
6. On cursor expiry/reset or remote folder deletion, perform full encrypted listing/reconciliation; do not infer that local data should be deleted.

## 5. Conflict and tombstone rules

- Note bodies are not merged automatically in v1. Preserve both revisions as “conflict copies,” carrying source operation IDs and timestamps; user selects/combines.
- A trash action is a reversible state mutation. Permanent deletion is a distinct tombstone with retention/undo period. A tombstone never destroys a divergent content revision silently.
- Folder/object missing remotely may mean user deletion, quota cleanup, app reinstall, or sync reset. Treat missing remote data as unresolved until confirmed by authenticated tombstone/checkpoint rules.
- Attachment upload is content-addressed only inside encrypted content; no plaintext checksum or file name in Drive metadata. Chunks use unique IDs, size limits, authenticated index/count and resumable upload state.

## 6. Network and WorkManager policy

- Default constraint: network connected/validated. Automatic retry after network comes back; no dependence on the app being open.
- Provide optional **Wi-Fi only** switch. If set, require unmetered network for uploads; do not silently use cellular.
- Small note edits do not require charging. Large attachments may be separately constrained and remain visibly pending.
- Unique work per account namespace; coalesce local changes, avoid parallel writes to the same entity, and honor exponential backoff.
- OAuth revoked, user signed out, quota, permission denied, malformed data, no network and transient server failures are distinct states. Retain local encrypted files and pending operations for every failure.
- Never store OAuth tokens in the encrypted note manifest or operation payload. Use Android's supported credential/token storage.

## 7. Key and recovery dependency

Protocol cannot be implemented safely until these are chosen and tested:

- Account sync root key generation and device-pairing/restore flow. The user selected a user-created passphrase for cross-device recovery.
- Password KDF library (Argon2id is the candidate), parameters, salt, wrapping format and lost-secret messaging; see `Nivra_Passphrase_Recovery_Key_Design.md`.
- Key rotation and adding/removing devices.
- Vault-specific key exclusion and which metadata remains visible to Drive.

Local-cache Keystore key is installation-specific and is not the Drive sync key. Do not upload the Keystore key or use it as cross-device key material.

## 8. Versioning and forward compatibility

- Protocol major/minor is authenticated inside every envelope and included in AAD.
- Unknown major version is preserved as opaque ciphertext; stop applying it and show an actionable unsupported-version message. Do not advance past it if that could hide required prior operations.
- Keep encrypted local queue durable across app upgrade; migrations write a new staged file, verify, then atomically replace.
- Use a synthetic two-device test account, never user production Drive, during protocol development.

## 9. Acceptance / go-live gate

1. Two clean installs, both connected to a dedicated test Drive appDataFolder, create/edit offline and converge after reconnect.
2. Same note independently edited on both devices creates both conflict versions; user resolution leaves a new operation with both parent heads.
3. Kill after upload but before ack; retry is idempotent with no duplicate note or lost change.
4. Kill during download/apply; cursor does not skip an unapplied object.
5. OAuth revocation, user sign-out, cleared Drive appDataFolder, quota and cursor reset never erase local files.
6. Inspect Drive object names, metadata, payloads, logs, backups and app files for plaintext titles/body, credentials, tokens, tags, OCR, transcript and Vault data.
7. Test cellular, metered Wi-Fi, unmetered Wi-Fi, no network, airplane mode, roaming, low battery, low storage and background restrictions.
8. Test encrypted export/recovery and new-phone restoration before claiming data durability. Drive appDataFolder alone is not an independent backup.

## 10. Sources

- [Google Drive app data](https://developers.google.com/workspace/drive/api/guides/appdata)
- [Google Drive OAuth scope guidance](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)
- [Drive upload guide](https://developers.google.com/workspace/drive/api/guides/manage-uploads)
- [Drive changes guide](https://developers.google.com/workspace/drive/api/guides/manage-changes)
- [WorkManager constraints](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Android offline-first architecture principles](https://developer.android.com/topic/architecture/data-layer/offline-first)

**Important:** This document proposes a new protocol; it does not prove compatibility, security or implementation. Independent cryptographic review and two-device failure testing are required before release.
