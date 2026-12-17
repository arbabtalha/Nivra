package app.nivra.notes.security

import app.nivra.notes.data.OfflineNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DrivePayloadCryptoTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test fun roundTripPreservesNoteFieldsWithoutRemoteSecrets() {
        val note = OfflineNote(
            id = "note-id-1", title = "Trip", body = "Offline body", createdAt = 10L,
            updatedAt = 20L, starred = true, pinned = false, localRevision = 7L,
            lastSyncedRevision = 4L, remoteRevision = "opaque-drive-rev"
        )
        val encrypted = DrivePayloadCrypto.encryptNote(note, key)
        val decrypted = DrivePayloadCrypto.decryptNote(encrypted, key)
        assertEquals(note.id, decrypted.id)
        assertEquals(note.title, decrypted.title)
        assertEquals(note.body, decrypted.body)
        assertEquals(note.createdAt, decrypted.createdAt)
        assertEquals(note.updatedAt, decrypted.updatedAt)
        assertEquals(note.starred, decrypted.starred)
        assertEquals(note.pinned, decrypted.pinned)
        assertEquals(note.localRevision, decrypted.localRevision)
        assertEquals(note.localRevision, decrypted.lastSyncedRevision)
        assertEquals("00000000-0000-0000-0000-000000000000", decrypted.sourceDeviceId)
    }

    @Test fun ciphertextIsOpaqueAndAuthenticated() {
        val note = OfflineNote("note-id-2", "Secret title", "Secret body", 1L, 2L, localRevision = 1L)
        val envelope = DrivePayloadCrypto.encryptNote(note, key)
        val serialized = String(envelope, Charsets.UTF_8)
        assertNotEquals(true, serialized.contains(note.title))
        assertNotEquals(true, serialized.contains(note.body))
        val changed = envelope.copyOf().also { it[it.lastIndex - 5] = (it[it.lastIndex - 5].toInt() xor 1).toByte() }
        try {
            DrivePayloadCrypto.decryptNote(changed, key)
            throw AssertionError("Tampered encrypted object must fail authentication")
        } catch (_: java.io.IOException) {
            // Expected. The original serialized object remains intact.
        }
    }

    @Test fun stableOperationIdSeparatesDevicesAndRevisions() {
        val deviceA = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
        val deviceB = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
        assertEquals(DrivePayloadCrypto.operationId("n", 1L, deviceA), DrivePayloadCrypto.operationId("n", 1L, deviceA))
        assertNotEquals(DrivePayloadCrypto.operationId("n", 1L, deviceA), DrivePayloadCrypto.operationId("n", 2L, deviceA))
        assertNotEquals(DrivePayloadCrypto.operationId("n", 1L, deviceA), DrivePayloadCrypto.operationId("n", 1L, deviceB))
    }
}
