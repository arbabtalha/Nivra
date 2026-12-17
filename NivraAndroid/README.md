# Nivra Android prototype

An independent Android/Jetpack Compose notes app. It uses encrypted app-private files for offline work (not an app-owned database) and is designed to store encrypted remote copies in the user's Google Drive `appDataFolder`.

## Included implementation

- Five primary bottom destinations and a navigation drawer with All notes, Starred, Notebooks, Tags, Reminders, Vault, Templates, Archive, Trash and Settings.
- Time-based greeting, local profile-name preference, and search restricted to All notes.
- `OfflineNoteStore`: encrypted per-note files, Android Keystore local-cache key, atomic writes, local and synced revisions.
- Passphrase setup/unlock using Argon2id v1.3 and an AES-GCM key envelope. A device-wrapped key is used by the background worker after a local unlock.
- `DrivePayloadCrypto`: versioned AES-GCM snapshots and HKDF-SHA-256 per-operation keys. Operation IDs include device/revision information.
- `EncryptedDriveOutbox`: durable file-based staging that preserves exact ciphertext bytes across retries.
- `DriveRestClient` and `DriveSyncWorker`: Drive authorization, encrypted key-envelope and note-snapshot transfer, acknowledgement after Drive confirms the object, and connectivity-constrained work.
- New-install recovery: authorize the same Google account, fetch/install the passphrase envelope, verify the original passphrase, and retrieve remote note snapshots without overwriting existing local files.
- Urdu warning when local changes have not yet been confirmed by Drive; dismissing it does not delete local files.

## Prototype limitations — do not trust with real private notes yet

This is an early prototype, not production-ready sync. The debug APK and unit tests have built successfully in GitHub Actions, but the app has **not** been tested on an emulator or device, with live Google Drive transfers, or with two-device recovery. A successful build is not proof that the app works correctly. Configure Google OAuth for the Android application ID `app.nivra.notes`, enable Drive API, and test using a dedicated account before relying on it.

Automatic conflict merging is not implemented. Divergent revisions are preserved as separate recovered copies for manual reconciliation. Drive deletion/replay/rollback detection, resumable uploads, attachment sync, tombstones, passphrase changes, key rotation, a Wi-Fi-only setting, sync status notifications, and a full remote changes cursor are not implemented. Background authorization may require reopening the app to reconnect; pending encrypted files remain local. The passphrase envelope must match the existing Drive account key; a mismatch halts upload rather than replacing the remote key.

Before the first successful upload, uninstalling the app or resetting the phone can lose pending local changes. Drive `appDataFolder` is private to this app and account; deleting the app's Drive data can remove the remote copy.

## Build

See `BUILD_GUIDE.md` for Android Studio/JDK/SDK setup and commands. A debug APK is also available from successful runs of the repository’s **Android debug APK** GitHub Actions workflow. Open the run and download the `Nivra-debug-apk` artifact. CI debug signing keys may change between runs; such APKs cannot necessarily update one another and have different OAuth fingerprints.

The name and application ID are provisional. Check name/trademark and Play Store availability before publication; do not use this prototype as a production release.
