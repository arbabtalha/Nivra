# Nivra — Drive-Canonical Storage and Offline File Cache

**Decision update:** The user does not want an app-owned database. User content must be stored in their Google Drive. The app must still allow reading and writing while offline, then upload automatically when a network connection returns. This supersedes earlier Room/SQLCipher recommendations for Nivra's product direction.

## 1. Product interpretation

“Drive is the user's storage” means **Google Drive is the durable canonical remote copy and sync destination**, not that the Android device can contain no bytes. Offline reading and writing are impossible without some local representation. Therefore:

- No Room, SQLite, SQLDelight, or other app database for note content or sync state.
- Use a **file-based, encrypted local replica/work queue** in app-private no-backup storage. It is required for offline use, but is not the user's canonical archive or a separate cloud service.
- Google Drive `appDataFolder` stores the durable sync objects once the user connects Google Drive and grants the app scope. Until then, explain that the user's new content exists only in the encrypted local working copy and is not yet in Drive.
- Local data must not be auto-deleted after upload by default, because offline read/write requires a local working copy. If a user later asks for cloud-only storage, that requires an explicit online-only mode and different offline guarantees.
- The current Drive implementation is not present yet. The local file store now tracks monotonically increasing local revisions, last acknowledged revision, a pending-upload enumeration and an exact-revision acknowledgement hook; these are not yet connected to WorkManager or Drive. No note is currently uploaded, and “synced” must never be shown until the Drive acknowledgement and local manifest/cursor commit both succeed.

## 2. Canonical objects and local file layout

### Local encrypted working set

Use `noBackupFilesDir/nivra-cache/` with one versioned encrypted object per note/attachment. Keep local revision and last-acknowledged remote revision inside each encrypted note object; a future encrypted manifest/outbox may accelerate reconciliation but is not implemented yet. No plaintext titles, bodies, tags, OCR text, audio transcript, or Vault content in filenames, folder names, logs, or public storage.

Each note object should contain: opaque UUID, object format version, entity revision, created/updated timestamps, note type, title/body/document, notebook/tag IDs, starred/pinned/archive/trash flags, and referenced attachment IDs. The local manifest records object revisions, dirty/pending status, last acknowledged remote revision and retry metadata. All manifest content is encrypted; only random file IDs and necessary filesystem metadata are visible locally.

### Google Drive canonical replica

Use Drive's application-specific hidden `appDataFolder` for a Nivra-only namespace, versioned encrypted manifests and immutable/versioned object blobs. Never inspect or import Notekin objects. The exact OAuth client, `drive.appdata` scope, object key names, manifest format and conflict protocol require a separate implementation spike and review.

## 3. Offline edit and automatic upload behavior

1. Read from the local encrypted replica immediately; never block note editing on Drive.
2. Save each change atomically to its encrypted local object, then mark its opaque revision dirty in the encrypted outbox/manifest. UI says “Saved on this device” (not “synced”).
3. Schedule unique durable background reconciliation through WorkManager with `NetworkType.CONNECTED`. Coalesce repeated edits, use exponential backoff, and treat a dropped response as an idempotent retry.
4. On a connection, authenticate only if the user previously connected Drive; encrypt the content before upload; upload immutable/versioned blobs; verify remote acknowledgement; then update the encrypted local manifest/cursor in one safe local commit.
5. If there is no Google account/consent, keep the local encrypted queue and clearly show “Drive not connected.” Never ask for full Drive access if `drive.appdata` is sufficient.
6. On simultaneous edit, preserve both variants and produce a conflict copy. Never last-write-wins silently.
7. Deleting a note creates a tombstone object; it is not immediately erased from Drive. Retention and permanent purge are explicit policies.
8. On reconnect after the app was force-stopped, process pending changes and remote changes; a network callback alone is not the sync engine.

## 4. Android network policy

Default sync when a validated internet-capable network is available, not merely when the Wi-Fi radio is enabled. Offer a user setting “Wi-Fi only” for people who want to avoid mobile data; when enabled, schedule only on unmetered connectivity. Do not require charging by default for small note edits. Large media uploads may use a separate unmetered/charging policy and report pending state.

The user's wording was interpreted as automatic upload once the phone regains usable internet, with Wi-Fi-only as an optional restriction. Confirm exact default before release if data-cost preference is unresolved.

## 5. Security and recovery

- Local cache encryption and Drive end-to-end encryption are separate layers/keys.
- The starter implements an AES-GCM encrypted local file cache using a non-exportable Android Keystore key. That key is installation-local; losing/invalidation may make cache-only unsynced notes inaccessible. Do not reset or delete ciphertext when a key is missing.
- Before production, add a recovery path for locally pending data and account-level encryption keys. Explain that a new phone cannot decrypt Drive objects unless the user restores the independent recovery secret or authorizes an existing device.
- Exclude cache files from Android Auto Backup; never put OAuth tokens or plaintext notes in logs. Ensure temporary decrypted content is cleared best-effort.
- Drive sync must encrypt titles, bodies, attachments, tags, Vault data and sensitive metadata client-side. The user wants one Nivra passphrase for app re-entry and cross-device recovery. The starter now has a provisional Argon2id/AES-GCM local key envelope and passphrase gate; the envelope is not uploaded to Drive, and KDF parameters are not device-benchmarked or independently reviewed. See `Nivra_Passphrase_Recovery_Key_Design.md` and `Nivra_Argon2id_KDF_ADR.md`.

## 6. Current code status and limits

- Removed the proposed Room database from the Android starter. There is no app-owned SQL database in the current code.
- Added `OfflineNoteStore`: separate AES-GCM encrypted files under `noBackupFilesDir`, using Android Keystore, UUID-based opaque filenames, file format versioning, AAD binding, atomic same-directory replacement, local revisions, pending-upload enumeration and exact-revision acknowledgement hooks.
- The UI reads and saves note files locally behind a passphrase setup/unlock gate. The passphrase is entered twice at first setup and the gate locks on app stop. The Sync screen has a user-triggered Google `AuthorizationClient` request for `drive.appdata`, but it reports permission only; it makes no Drive API call and the data is **not uploaded to Google Drive yet**. No Google sign-in/profile flow, Drive API client, WorkManager sync, remote encryption protocol, conflict handling or migration exists.
- A dismissible plain-Urdu warning is shown across destinations while unsynced local revisions exist. Its close control hides the warning only and does not delete data.
- Profile name is still stored in local preferences and will need to move into the encrypted app profile object/sync plan if “all user data” is to be represented in Drive.
- No real private content should be used until Drive sync/recovery is implemented and tested. Current cache encryption protects local files on a normal supported Android Keystore device, but has not had a security review or device test.

## 7. Acceptance tests before calling Drive sync usable

- Offline: create/read/edit several notes, force-stop/restart, verify encrypted local files remain and no database is created.
- Reconnect: pending edits upload automatically and only then show synced status.
- Exactly-once behavior: duplicate work, process death after remote upload but before cursor commit, and server timeout do not duplicate/corrupt data.
- Conflict: same note edited offline on two phones yields both versions and a user resolution flow.
- Consent: no Drive requests before connect/consent; revoke access pauses sync but keeps the local copy.
- Privacy: inspect app files, backups, logcat and Drive objects for plaintext; verify no note content in filenames/metadata.
- Delete/restore: tombstone propagates; trash restore preserves content; sign-out does not delete local copy.
- Network policy: cellular upload when unrestricted; no cellular upload when Wi-Fi-only is selected; retry/backoff behavior visible and testable.
- Recovery: reinstall/new device with recovery secret, missing/invalid Keystore key, and incomplete upload all have explicit safe paths.

## 8. Sources

- [Google Drive appDataFolder](https://developers.google.com/workspace/drive/api/guides/appdata)
- [Google Drive least-privilege OAuth](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)
- [Android offline-first data layer](https://developer.android.com/topic/architecture/data-layer/offline-first) — design principles adapted to encrypted files, not a Room database.
- [WorkManager network constraints](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)
- [Android cryptography](https://developer.android.com/privacy-and-security/cryptography)

This is an architecture decision, not proof of complete cloud sync or a security certification.
