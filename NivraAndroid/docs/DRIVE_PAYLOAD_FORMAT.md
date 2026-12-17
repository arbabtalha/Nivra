# Nivra encrypted Drive payload format (prototype)

Status: local encryption, durable retry staging, Drive upload worker, and initial restoration flow are implemented in source. No live API transfer, Android build, automated test run, or two-device test has been verified. Do not treat the format as production-ready.

## Note snapshot envelope, version 1

Each snapshot is an independent JSON envelope containing `format`, `operationId`, `deviceId`, `revision`, `nonce`, and `ciphertext`. The operation ID is lowercase hexadecimal SHA-256 of the UTF-8 string `nivra-drive-operation-v1:<device-id>:<note-id>:<revision>`. A random device UUID is created per installation and stored in app-private no-backup storage. This avoids collisions when two devices independently reach the same local revision. The ID is deterministic for a given device/note/revision and is not a content hash; it still leaks equality of retries and approximate revision activity.

The serialized note snapshot is encrypted with AES-256-GCM using a fresh 96-bit nonce and 128-bit authentication tag. The operation ID and revision are included in AAD with a version prefix. The 32-byte per-operation key is derived from the random sync-root key using HKDF-SHA-256; SHA-256(operation ID) is the HKDF salt and `Nivra Drive note envelope v1` is the info string. The payload contains note ID, title, body, timestamps, star/pin state and local revision. The Drive object name is `nivra-note-<operationId>-v1`; note ID and text are not exposed in that name.

`EncryptedDriveOutbox` stages the first encrypted payload atomically and reuses the exact bytes for retries. The uploader checks that an existing Drive object under that name contains the same bytes before acknowledging the local revision. A mismatch stops the transfer instead of overwriting the remote object. The separately stored key envelope is also compared byte-for-byte; key mismatch halts upload.

On recovery, encrypted objects are authenticated and the newest snapshot per note/device branch is selected. If two device branches differ for a note, the local original is not overwritten; the other branch is retained as a separate recovered-copy note. There is no automatic text merge or authenticated parent graph. These envelopes are not signed and cannot detect remote deletion, replay or rollback by themselves.

## Remaining release gates

- Build with Android Studio/Gradle and run unit, integration and device tests.
- Validate OAuth setup, token renewal, appDataFolder parent behavior, pagination, upload/download and retries in a dedicated test account.
- Test two-device concurrent edits, interruption at each upload/restore boundary, account switching and key mismatch.
- Implement a formal manifest/change cursor, tombstones, deletions, and robust stale/replay detection.
- Add attachment handling, configurable Wi-Fi-only uploads and visible sync-state reporting.
- Complete independent cryptographic/security review before real private notes are used.
