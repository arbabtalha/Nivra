# Nivra — App Passphrase, Cross-Device Key and Unsynced-Data Warning

**Status:** Passphrase setup/unlock screens, local Argon2id key envelope, foreground lock gate and dismissible warning are now in the starter. Drive key-envelope transfer/recovery and runtime validation remain unimplemented.  
**User decision:** User will create a Nivra passphrase by entering it twice for confirmation. The app must ask for it whenever the user re-enters the protected notes area. A new phone also requires the secret previously created after Google Drive authorization.  
**Interpretation for implementation:** Treat this as one Nivra secret that unlocks the protected app and is used to recover the account sync key on another phone. It is not the user's Google password. If the user intended separate app-lock and Drive-recovery secrets, they can correct this before implementation.

## 1. First-use and lock behavior

1. First launch asks the user to set a Nivra passphrase.
2. User enters it twice. Continue only if the two entries match and minimum strength rules are met.
3. Explain in short, plain language: this passphrase protects access to notes and is needed to open encrypted Drive data on a new phone. Nivra cannot reset it.
4. Every time the app returns to the foreground after leaving it, show a blocking passphrase screen before displaying notes, previews, search results, or editor content. Keep the lock across app process death and device restart.
5. Do not provide a biometric bypass in the first implementation because the user specifically asked for the passphrase on every re-entry. A separate opt-in may be considered later only with confirmation.
6. Never save the passphrase itself. A reviewed KDF/verifier or key-unlock result is used; do not rely on plain-text SharedPreferences or a constant-time-unsafe string comparison.
7. Keep app lock separate from Google account authorization. The passphrase never goes to Google; Google credentials/tokens never unlock note content.

### Cross-device unlock

On a new phone, the user first authorizes their Google account for Nivra's app-specific Drive storage, then enters the same Nivra passphrase. The passphrase-derived recovery wrapping key unwraps the encrypted random sync root key from Drive. The app then caches a device-wrapped copy in Android Keystore for future offline/background work. Google sign-in alone must never decrypt note contents.

### Background auto-sync

App lock gates the foreground UI, not already-authorized background upload. After user unlocks and enables Drive sync, an Android Keystore-protected device copy of the sync key may be used by WorkManager. If the device has restarted and Keystore state is unavailable until first unlock, keep work pending without data loss. Never pass raw keys/passphrases in WorkManager input data.

## 2. Uninstall, reset and lost-data cases

| Situation | Expected result |
|---|---|
| Notes fully uploaded to Drive | Reinstall/new phone: authorize the same Google account, enter the Nivra passphrase, download/decrypt remote notes. |
| Pending local note changes exist; app removed or phone factory-reset before upload | The encrypted local files and device Keystore key may be removed. Those pending-only changes can be lost. The app cannot reliably block Android uninstall or factory reset. |
| No Drive connection yet | All notes are local-only. Show a clear unsynced warning while pending notes exist; do not imply backup. |
| Passphrase forgotten but an already unlocked/trusted device remains | That device may allow an explicit re-wrap/passphrase-change recovery flow after full validation. |
| Passphrase forgotten and no trusted device/recovery path exists | Drive ciphertext is unrecoverable; tell the user before setup and never claim a password reset can restore it. |
| User dismisses the warning | Hide the banner for the current set of pending revisions. Show it again if new/edited unsynced notes appear; show again after app restart while pending data still exists. |

## 3. Dismissible warning banner

Show a small, inline warning when `pending local revisions > last acknowledged Drive revision`. Plain-language Urdu copy in the initial Nivra locale:

> **یہ نوٹس ابھی گوگل ڈرائیو پر اپلوڈ نہیں ہوئے۔ ایپ ہٹانے یا فون ری سیٹ کرنے سے یہ ضائع ہو سکتے ہیں۔**

Requirements:

- Keep it visible on Notes and relevant data/settings screens while unsynced changes exist.
- Include a clear `×` control in a corner with a TalkBack label such as “انتباہ بند کریں”. It dismisses only the notice; it does not discard notes or queue entries.
- Re-show after a new note/revision becomes pending. On app restart, show again if pending revisions remain.
- When all local revisions are acknowledged by Drive, remove the warning automatically and show a separate, accurate synced status.
- Do not show “uploaded,” “synced,” or “backed up” before Drive confirms the encrypted object and local acknowledgement update.
- Never rely on an uninstall callback; Android does not guarantee the app can intercept uninstall or factory reset.

## 4. Security implementation gate

- Use the selected passphrase for both app unlock and cross-device account-key recovery only if confirmed as the intended single secret. Keep Google sign-in credentials independent.
- The starter provisionally uses Bouncy Castle Argon2id v1.3 with a versioned local AES-GCM key envelope and random salt; verify library/dependency and benchmark the 64 MiB/3-pass setting before production. Store no passphrase.
- Derive a recovery wrapping key, not the content key directly; wrap a random sync root key with AEAD and use key separation for notes, attachments and operation envelopes.
- Persist the sync root locally only inside Android Keystore-wrapped bytes to permit background upload; local note cache has its own installation-local encryption key.
- On invalid passphrase, Keystore error, missing Drive envelope or corrupt file, preserve data and show clear recovery options. Never reset keys or clear encrypted files automatically.
- Lock screen must obscure note content in recents/screenshots; clear sensitive UI state best-effort when app backgrounds.

## 5. Current implementation status

- The Android starter now has a two-entry passphrase setup screen and a passphrase-unlock gate. A Bouncy Castle Argon2id-derived key wraps a random local account key in a versioned AES-GCM envelope. The envelope currently stays on this device; Drive envelope upload/restore is not implemented.
- The gate locks on Activity `ON_STOP` and app process restart. Authorization UI temporarily defers locking, then locks on return. This lifecycle behavior has not been built or tested on a device.
- The note home now has a small Urdu unsynced-data warning with a close button. It is shown across app destinations while local revisions are pending and reappears when the pending-revision signature changes. It hides after the current pending signature is dismissed. Since Drive transfer is not implemented, saved notes remain local-only.
- The warning cannot prevent uninstall/reset. The code and KDF have not been validated with Android SDK/emulator runtime tests or independent security review.

## 6. Required tests

- First setup requires two matching entries; mismatches reveal no note content.
- Re-entry after background/process death blocks all note previews/editor/search until passphrase succeeds.
- Wrong passphrase never deletes local files or overwrites the Drive key envelope.
- New device requires both Google authorization and Nivra passphrase; Google password alone is insufficient.
- Local notes and passphrase are not visible in logs, preferences, notifications, recents screenshots or public storage.
- Unsynced warning appears on pending local work, closes with × without deleting data, reappears after a new revision, returns after app restart, and clears only after confirmed Drive acknowledgement.
- Uninstall/factory-reset copy accurately explains that pending-only notes may be lost; never claims the app can detect or block uninstall.
