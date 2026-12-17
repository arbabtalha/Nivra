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

This is an early prototype, not production-ready sync. It has **not** passed a successful Android build, unit-test run, emulator/device run, live Google Drive transfer, or two-device recovery test. Source inspection is not proof that the app works. Configure Google OAuth for the Android application ID `app.nivra.notes`, enable Drive API, and test using a dedicated account before relying on it.

Automatic conflict merging is not implemented. Divergent revisions are preserved as separate recovered copies for manual reconciliation. Drive deletion/replay/rollback detection, resumable uploads, attachment sync, tombstones, passphrase changes, key rotation, a Wi-Fi-only setting, sync status notifications, and a full remote changes cursor are not implemented. Background authorization may require reopening the app to reconnect; pending encrypted files remain local. The passphrase envelope must match the existing Drive account key; a mismatch halts upload rather than replacing the remote key.

Before the first successful upload, uninstalling the app or resetting the phone can lose pending local changes. Drive `appDataFolder` is private to this app and account; deleting the app's Drive data can remove the remote copy.

## Build

See `BUILD_GUIDE.md` for Android Studio/JDK/SDK setup and commands. The development workspace repeatedly terminated Gradle with out-of-memory kills during Android resource processing or Kotlin compilation. Its temporary JDK and Android SDK were removed, so no APK or verified build result is included.

The name and application ID are provisional. Check name/trademark and Play Store availability before publication; do not use this prototype as a production release.
