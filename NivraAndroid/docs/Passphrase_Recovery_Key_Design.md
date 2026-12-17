# Nivra — Passphrase-Based Cross-Device Key Recovery

**Status:** A provisional local-only Argon2id/AES-GCM key envelope and passphrase gate are now present in the starter; Drive upload/restore, device benchmarks and independent review remain outstanding.  
**User decision:** The user wants to enter their own Nivra passphrase twice to confirm setup, be asked for it whenever re-entering the protected notes app, and use that same pre-created secret after Google Drive authorization on a new phone. This is distinct from the Google account password.  
**Scope:** Account-level sync-key envelope only. This is not the device-local offline-cache key and is not a Google password/token.

## 1. Required behavior

- On first Drive setup, generate a cryptographically random 256-bit Sync Root Key (SRK) on-device.
- Ask the user to create and confirm a strong Nivra recovery passphrase. Explain plainly: **Nivra cannot reset it; if the passphrase and every already-authorized device are lost, encrypted Drive notes cannot be recovered.**
- Use a per-account random salt and a versioned, memory-hard password KDF (the starter provisionally uses Bouncy Castle Argon2id v1.3, 64 MiB/3 iterations/1 lane) to derive a 256-bit Recovery Wrapping Key (RWK). Benchmark and security review are still required.
- Wrap the random SRK with authenticated encryption. The passphrase is not used directly as an AES key and is never uploaded or stored.
- Store only a versioned key envelope in the encrypted Drive namespace: KDF identifier/version, salt, calibrated work parameters, AEAD identifier, nonce, ciphertext/tag, envelope version and non-secret account namespace ID. No plaintext passphrase, SRK, verifier hash, email, note content or access token.
- On a new device, prompt for the Nivra passphrase, derive RWK, authenticate/decrypt the envelope, and re-wrap SRK under that device's non-exportable Android Keystore key for unattended future WorkManager use.
- Local device cache encryption remains separate and installation-specific. Losing the device key may make unsynced local-only changes unavailable; it must not alter the Drive envelope.

## 2. Cryptographic processing outline

```text
passphrase bytes + unique random salt + versioned KDF parameters
    └─ Argon2id (output 32 bytes) → RWK
         └─ AES-256-GCM decrypt/encrypt with envelope AAD → SRK (32 random bytes)
              ├─ HKDF-SHA-256(context="nivra-note-v1") → note envelope key(s)
              ├─ HKDF-SHA-256(context="nivra-attachment-v1") → attachment key(s)
              └─ HKDF-SHA-256(context="nivra-operation-v1") → operation envelope key(s)

SRK wrapped again by a per-install, non-exportable Android Keystore key for local background use.
```

The exact KDF, parameters, encoding, byte-normalization/Unicode handling, AEAD nonce strategy and key-rotation behavior must be frozen in an ADR after implementation review. AAD binds envelope version, KDF ID/params, salt, account namespace, purpose and key epoch. Unknown versions fail closed; no downgrade/plaintext fallback.

## 3. Passphrase UX and operational rules

- User sets this passphrase during Drive encryption setup; it is distinct from Google sign-in, device PIN, app-lock PIN and Vault password.
- Ask for confirmation and show a brief recovery warning before upload. Offer a password manager save/copy flow without silently copying to clipboard.
- Never log, analytics-track, autofill into network forms, persist in preferences, or include the passphrase in exception strings.
- Best-effort clear mutable byte buffers after KDF/wrapping. Avoid immutable `String` conversion as long as the selected KDF API permits; document JVM/native memory limitations.
- Throttle repeated wrong attempts locally, but do not permanently lock the encrypted Drive data; a wrong password must not delete/overwrite the envelope.
- After unlock, persist only the SRK wrapped by the Android Keystore key. This permits background uploads without retaining the passphrase. Device unlock/Keystore availability rules must be tested on reboot and process restart.
- Passphrase change: old passphrase unlocks SRK; new passphrase creates a new salt/KDF envelope; verify new envelope decrypts before replacing old. Re-encrypting all note objects is not needed when only the wrapping passphrase changes.
- Recovery after lost passphrase is impossible from Drive ciphertext alone. An existing trusted device may authorize a new device or re-wrap SRK after local unlock; clearly show this before first use.

## 4. Provisional KDF implementation and review gate

The starter now pins Bouncy Castle 1.87's lightweight Argon2 implementation and uses Argon2id v1.3 at 64 MiB, 3 iterations and 1 lane to derive a 32-byte key. A local known-answer test uses the RFC 9106 Argon2id vector. This is a provisional implementation, not final approval.

Before production, evaluate:

- Current maintenance/release cadence, source provenance, security advisories, reproducible builds, license/SBOM and APK size.
- API handling for password bytes and wiping, Argon2id version, output length, salt policy and bounded parameter parsing.
- Minimum supported device CPU/RAM and whether 64 MiB/3 passes is usable without risking OOM/background-process death; benchmark real devices and revise only with an envelope-format migration plan.
- Unicode normalization compatibility across app versions/devices and a test vector for the exact UTF-8 mapping.
- A Bouncy Castle dependency upgrade must preserve envelope compatibility and pass known-answer and wrong-pass tests.

Argon2Kt 1.6.0 was considered but not selected because its latest listed release is September 2024 and it documents native-loader issues. If the pure-Java Bouncy Castle path cannot meet minimum-device performance or packaging requirements, stop and compare maintained alternatives; do not silently fall back to PBKDF2.

The current App Lock and key envelope code have not been compiled or device-tested in this workspace.

## 5. WorkManager and key availability

Automatic sync after the phone reconnects requires the app to decrypt the local sync root key without asking the user to retype the passphrase in a background worker. Proposed mechanism: store SRK locally only as AEAD-wrapped bytes under a Keystore key generated for background use after explicit user opt-in. Never put SRK itself in preferences, files or WorkManager input data. On reboot/process restart, verify the Keystore key can unwrap; if not, set `NEEDS_UNLOCK`/`NEEDS_RECOVERY`, keep queued encrypted notes, and do not destroy data.

Open policy choice for production: permit background Keystore use when device is locked (for seamless uploads) versus require first device unlock after reboot. Prefer **require device has been unlocked once after reboot**, then allow background work; verify WorkManager constraints and OEM behavior. App lock remains separate.

## 6. Failure and recovery tests

- Correct passphrase decrypts SRK; wrong passphrase/tag tamper does not return a key or mutate the envelope.
- Same passphrase with a different salt derives a different RWK; envelope AAD tampering fails.
- Missing/invalidated local Keystore key preserves wrapped SRK and pending local files; app prompts for re-unlock/recovery rather than recreating.
- Process kill during setup, passphrase change or device re-wrap leaves either the previous valid envelope or the new fully verified envelope, never a half-written state.
- Device A creates content offline; after upload, fresh device B with passphrase decrypts; B with wrong passphrase cannot read/overwrite it.
- Device B edit and Device A edit while offline converge as conflict copies under the Drive protocol.
- No passphrase, raw SRK, RWK or content appears in logs, app preferences, crash output, Drive names/metadata, clipboard history or screenshots.
- Benchmark KDF at min-spec Android device across high temperature/low memory and repeated unlock/retry conditions.

## 7. Blocking implementation gate

Do not encrypt/upload real user notes until:

1. Argon2id library is selected and reviewed, or a formally reviewed alternative is approved.
2. Recovery envelope binary/JSON format and AAD are versioned and tested.
3. Device-wrapped SRK lifecycle supports WorkManager background sync without saving the passphrase.
4. User sees and confirms the irrecoverability warning.
5. Wrong passphrase, corrupt envelope, process death, reinstall, new device, Keystore invalidation and key rotation tests pass.
6. Independent security review approves the key hierarchy and recovery UX.

## Sources reviewed

- [Android cryptography guidance](https://developer.android.com/privacy-and-security/cryptography)
- [Google Identity: authorization is distinct from authentication](https://developers.google.com/identity/sign-in/android/authorize-access)
- [Argon2Kt upstream repository (API, license, native-memory notes)](https://github.com/lambdapioneer/argon2kt)
- [Argon2Kt 1.6.0 Maven Central metadata](https://central.sonatype.com/artifact/com.lambdapioneer.argon2kt/argon2kt)

This document records the user's recovery choice, not an audited cryptographic implementation or promise that forgotten passphrases are recoverable.
