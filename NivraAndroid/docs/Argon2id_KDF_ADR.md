# ADR N-SEC-002 — Passphrase KDF for Nivra Key Envelope

- **Status:** Provisional implementation; requires device benchmark, dependency review and security review
- **Date:** 2026-12-16
- **User decision:** One Nivra passphrase is entered twice at setup, requested on each app re-entry, and intended for cross-device key recovery. It is not the Google account password.

## Decision

Use Bouncy Castle's lightweight Argon2id implementation from `org.bouncycastle:bcprov-jdk18on:1.87` to derive a 256-bit AES wrapping key from the normalized Nivra passphrase and random 128-bit salt. Pin the KDF envelope to Argon2id v1.3 with provisional parameters **memory 64 MiB, iterations 3, parallelism 1** and a 32-byte output. Protect the random 256-bit account sync root key using AES-256-GCM with a fresh 96-bit nonce, 128-bit tag and versioned AAD.

The parameter values are provisional until measured on the minimum supported Android devices. The same passphrase-backed envelope is used to verify app unlock now and is intended to recover the sync root key after Drive authorization later. The current envelope exists only in app-private no-backup storage; it has not been uploaded to Drive.

## Rationale

- Avoids an unreviewed home-grown KDF and avoids a native JNI dependency in the selected candidate implementation.
- Argon2id is memory-hard and designed for password-derived keys; Bouncy Castle is actively maintained and documents the Argon2 API, but the exact Android artifact and runtime still require validation.
- The RFC 9106 Argon2id vector passed in an independent Java run against the pinned Bouncy Castle 1.87 JAR. The Gradle unit test and Android integration were not run; this verifies the JVM library/API only, not Android behavior.
- The app's `PassphraseKeyEnvelopeStore` strictly accepts the versioned fixed parameters, normalizes passphrase text to Unicode NFC, stores only salt/nonce/wrapped key metadata, clears mutable byte buffers best-effort, and returns `false` on an AEAD tag mismatch without altering the envelope.

## Implementation details

- Bouncy Castle 1.87 is pinned in the Gradle version catalog; no provider registration is performed. The lightweight `Argon2BytesGenerator` API is used directly.
- Envelope fields: format version, KDF ID, memory/iteration/parallelism, random salt, AEAD nonce and wrapped 32-byte key. AAD binds format/KDF/salt. Unsupported versions/parameters fail closed.
- First setup requires at least 12 Unicode code points, two identical entries, and creates a random account key. The user must be told Nivra cannot reset a forgotten passphrase.
- Each foreground re-entry is passphrase-gated; notes remain hidden until AEAD verification succeeds. On app stop, a passphrase computation is invalidated by an epoch check so a stale completion cannot silently unlock the UI after the app backgrounded.
- Argon2's working memory, JVM/Compose strings, and runtime key material cannot be guaranteed to be fully zeroized. The implementation only best-effort clears explicit mutable arrays; do not claim perfect memory erasure.

## Important constraints / not yet done

- 64 MiB × 3 pass settings have not been benchmarked on any Android device in this workspace. Do not ship or process real private data until KDF time/memory is tested on minimum-spec devices and low-memory behavior.
- No Drive key-envelope upload/download, recovery workflow, device-wrapped background key, or WorkManager sync exists. The local app lock is implemented, but it is not yet cross-device recovery in practice.
- No unlock throttling/rate-limit UX is implemented.
- A mistaken new-device setup must not overwrite an existing Drive envelope; restore-first logic is required before Drive release.
- Bouncy Castle dependency provenance/license/SBOM and Android package size must be reviewed; dependency upgrade requires algorithm test-vector and envelope-compatibility tests.
- Gradle/Android build, unit tests and device runtime tests were not run because this workspace lacks Gradle and Android SDK/emulator.

## Required tests before production

1. RFC 9106 Argon2id known-answer test passes on JVM.
2. Android instrumentation round-trip: create envelope, correct passphrase unlocks; wrong passphrase returns false; modified salt/nonce/ciphertext fails and never overwrites.
3. Verify passphrase Unicode NFC equivalence and non-ASCII/Urdu passphrases across devices/versions.
4. Benchmark 64 MiB/3/1 at minimum Android API/device set, low-memory/background condition, thermal throttling, and rapid retries. Choose a safe parameter set and freeze it in format v1.
5. Lock lifecycle: foreground unlock, screen off/home/task switch locks, rotate/activity recreation behavior, OAuth consent round-trip, process kill and stale KDF completion.
6. Inspect app files, Android backups, logcat, crash paths and screenshots; no plaintext passphrase or root key.
7. Independent security review of the KDF selection, KDF parameters, AES-GCM AAD/nonce, password UX, recovery envelope and key memory lifecycle.

## Sources

- [Bouncy Castle 1.87 official downloads/release notes](https://www.bouncycastle.org/latest_releases.html)
- [Bouncy Castle Argon2Parameters 1.87 API](https://downloads.bouncycastle.org/java/docs/bcprov-jdk15to18-javadoc/org/bouncycastle/crypto/params/Argon2Parameters.html)
- [Bouncy Castle Java repository](https://github.com/bcgit/bc-java)
- [RFC 9106 — Argon2 memory-hard function](https://www.rfc-editor.org/rfc/rfc9106)
- [Android cryptography guidance](https://developer.android.com/privacy-and-security/cryptography)

This ADR records a provisional build decision, not a security certification.
