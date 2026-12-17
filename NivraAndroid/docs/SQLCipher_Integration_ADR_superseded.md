# ADR N-SEC-001 — Encrypted Room Database Integration

> **Superseded:** The user decided against an app-owned database. This ADR is retained as historical research only; do not implement its Room/SQLCipher path. Current architecture: `Nivra_Drive_Canonical_File_Storage_Architecture.md`.

- **Status:** Proposed; dependency and runtime spike still required
- **Date:** 2026-12-16
- **Scope:** Android local database encryption only. This ADR does not define Drive encryption, Vault encryption, export format, or claim that the current starter is secure.

## Context

The starter currently uses Room 2.8.5 with the platform SQLite driver and stores note records in plaintext SQLite. A security design has been written, but no cipher is integrated and no Android build tools/emulator are available in this workspace.

Two relevant upstream changes were verified:

- Room 3.0.3 is now a stable, separately packaged API (`androidx.room3`) and uses SQLiteDriver APIs rather than Room 2's SupportSQLite integration. Room 2.8.5 remains the current app dependency; major-version migration adds API/test churn.
- Current SQLCipher for Android documentation describes both Room 2 integration via `SupportOpenHelperFactory` and Room 3 integration via `SQLCipherDriver`. The replacement SQLCipher library is intended as the long-term alternative to the deprecated `android-database-sqlcipher` artifact. SQLCipher release notes say Room 3 support was added in 4.18.0; later releases include Android 16/16 KB linker changes.
- A reported issue against SQLCipher 4.19.1 + Room 2.8.5/Room 3.0.3 describes a Room `@Upsert` fallback failure with SQLCipherDriver because of exception-type differences. It is a reported integration issue, not proof all versions or integrations fail. It argues against adopting the driver path without a reproducer test.

## Options

### A. Keep Room 2.8.5 and use SQLCipher's Room 2 SupportOpenHelperFactory

**Pros:** smallest change from the current DAO/database code; avoids the known driver/`@Upsert` report; remains aligned with WorkManager and other Room 2 Android libraries.  
**Risks:** legacy SupportSQLite path; must verify current SQLCipher support and maintenance horizon; must manage cipher passphrase lifecycle; native binary/ABI and 16 KB page requirements need testing.

### B. Move to Room 3 and SQLCipherDriver

**Pros:** current Room major line and explicit SQLiteDriver architecture; upstream SQLCipher says it supports Room 3.  
**Risks:** new package and Gradle plugin/artifact family, migration/test churn, ecosystem libraries may still depend on Room 2, and reported `@Upsert` exception issue requires a tested workaround or upstream fix.

### C. Keep plaintext Room and encrypt fields/files at application level

**Pros:** avoids encrypted SQLite integration.  
**Risks:** leaks schema, indexes, sizes, timing and any forgotten unencrypted column; complex search and transaction behavior. Not selected for Nivra's private-note goal unless a security review explicitly recommends it.

## Direction

For the first encrypted-database spike, **stay on Room 2.8.5 and evaluate SQLCipher's maintained Room 2 `SupportOpenHelperFactory` integration**. Do not add the deprecated `net.zetetic:android-database-sqlcipher` predecessor. Do not switch the production project to SQLCipherDriver/Room 3 until dependency resolution, DAO operations, migrations and wrong-key behavior pass tests on the exact pinned release. Revisit Room 3 after the spike; no claim is made that Room 2 is the long-term winner.

This is a time-bounded risk-reduction choice, not a final product dependency approval. Pin exact Room, SQLCipher, androidx.sqlite, Kotlin/KSP and AGP versions only after a clean build with the real SDK/NDK and review of the exact release's licensing/edition terms.

## Spike acceptance criteria

1. Build a disposable sample using the exact Maven Central/community artifacts and pinned versions; record licenses, native ABIs, binary size and 16 KB page support.
2. Initialize native SQLCipher before any database access; pass only a random generated DB key from a separately designed Keystore-wrapping layer. No literal/demo password.
3. Create, write, close, reopen and migrate Room schema; exercise `@Upsert`, inserts, updates, transactions and Flow invalidation. If any driver path is evaluated, add a regression for the reported `@Upsert` case.
4. Confirm correct key opens data; wrong key and missing/invalidated wrapper fail closed; database and sidecar files are not deleted/recreated; no plaintext SQLite header or note content appears in the DB/WAL/SHM.
5. Kill the process during save and during key-file creation; verify atomicity and recoverability.
6. Test at least one arm64 device/emulator and every shipped ABI, Android minimum/current target, low storage, backup/data-extraction policy, and Play 16 KB native-library scanner.
7. Add Room schema export, migration tests, synthetic Unicode/RTL/checklist fixtures, and DB recovery documentation.
8. Security review approves in-memory key lifetime, passphrase byte-array wiping limitations, log routing, Keystore wrapping, and catastrophic-failure UX.

## Consequences

- The current code remains explicitly **unencrypted and test-only** until the spike passes and the encrypted DB is integrated.
- The starter must not receive real user notes, be distributed as a privacy product, or be represented as end-to-end encrypted.
- No destructive migration from this plaintext starter DB is allowed. For disposable prototype data, reset after warning; for any future user data, design and test a staged encrypt-and-verify migration with rollback.
- Drive sync remains out of scope until local encryption and recovery are validated.

## Sources

- [Room 2 release notes](https://developer.android.com/jetpack/androidx/releases/room)
- [Room 3 release notes](https://developer.android.com/jetpack/androidx/releases/room3)
- [SQLCipher Android upstream repository and Room integration notes](https://github.com/sqlcipher/sqlcipher-android)
- [SQLCipher Android 4.18.0 release (Room 3 support)](https://www.zetetic.net/blog/2026/08/18/sqlcipher-4.18.0-release/)
- [SQLCipher 4.19.1 update (Android 16 / linker details)](https://discuss.zetetic.net/t/sqlcipher-for-android-4-19-1/7268)
- [Reported SQLCipherDriver + Room `@Upsert` issue](https://github.com/sqlcipher/sqlcipher-android/issues/95)
- [Android cryptography guidance](https://developer.android.com/privacy-and-security/cryptography)
