package app.nivra.notes.security

import java.util.Base64
import app.nivra.notes.data.OfflineNote
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.params.HKDFParameters
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Versioned client-side encryption for Drive operation snapshots. No Drive API calls here. */
object DrivePayloadCrypto {
    private val random = SecureRandom()

    /** Stable, opaque Drive object name for an exact local note revision. */
    fun operationId(noteId: String, revision: Long, deviceId: String = "00000000-0000-0000-0000-000000000000"): String {
        require(revision > 0 && deviceId.matches(Regex("[a-f0-9-]{36}")))
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("nivra-drive-operation-v1:$deviceId:$noteId:$revision".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }

    fun encryptNote(note: OfflineNote, syncRootKey: ByteArray, deviceId: String = "00000000-0000-0000-0000-000000000000"): ByteArray {
        require(syncRootKey.size == ROOT_KEY_BYTES && note.localRevision > 0)
        val opId = operationId(note.id, note.localRevision, deviceId)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val encryptionKey = deriveOperationKey(syncRootKey, opId)
        val plain = JSONObject()
            .put("noteId", note.id)
            .put("title", note.title)
            .put("body", note.body)
            .put("createdAt", note.createdAt)
            .put("updatedAt", note.updatedAt)
            .put("starred", note.starred)
            .put("pinned", note.pinned)
            .put("revision", note.localRevision)
            .toString().toByteArray(Charsets.UTF_8)
        var ciphertext = byteArrayOf()
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encryptionKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(opId, note.localRevision))
            ciphertext = cipher.doFinal(plain)
            return JSONObject()
                .put("format", FORMAT_VERSION)
                .put("operationId", opId)
                .put("deviceId", deviceId)
                .put("revision", note.localRevision)
                .put("nonce", Base64.getEncoder().encodeToString(nonce))
                .put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
                .toString().toByteArray(Charsets.UTF_8)
        } finally {
            plain.fill(0)
            nonce.fill(0)
            encryptionKey.fill(0)
            ciphertext.fill(0)
        }
    }

    fun decryptNote(envelopeBytes: ByteArray, syncRootKey: ByteArray): OfflineNote {
        require(syncRootKey.size == ROOT_KEY_BYTES)
        if (envelopeBytes.size > MAX_ENVELOPE_BYTES) throw IOException("Encrypted Drive object is too large")
        try {
            val envelope = JSONObject(String(envelopeBytes, Charsets.UTF_8))
            if (envelope.getInt("format") != FORMAT_VERSION) throw IOException("Unsupported encrypted Drive object version")
            val opId = envelope.getString("operationId")
            val deviceId = envelope.getString("deviceId")
            if (!deviceId.matches(Regex("[a-f0-9-]{36}"))) throw IOException("Invalid device identifier")
            if (opId.length != OP_ID_HEX_LENGTH || !opId.all { it in '0'..'9' || it in 'a'..'f' }) throw IOException("Invalid operation identifier")
            val revision = envelope.getLong("revision")
            if (revision <= 0) throw IOException("Invalid note revision")
            val nonce = decode(envelope.getString("nonce"), NONCE_BYTES)
            val ciphertext = decode(envelope.getString("ciphertext"), MIN_CIPHERTEXT_BYTES)
            val encryptionKey = deriveOperationKey(syncRootKey, opId)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encryptionKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                cipher.updateAAD(aad(opId, revision))
                val plain = try { cipher.doFinal(ciphertext) } catch (error: Exception) {
                    throw IOException("Encrypted Drive object authentication failed", error)
                }
                try {
                    val payload = JSONObject(String(plain, Charsets.UTF_8))
                    val noteId = payload.getString("noteId")
                    if (operationId(noteId, revision, deviceId) != opId || payload.getLong("revision") != revision) {
                        throw IOException("Encrypted Drive object does not match its operation ID")
                    }
                    return OfflineNote(
                        id = noteId,
                        title = payload.optString("title"),
                        body = payload.optString("body"),
                        createdAt = payload.getLong("createdAt"),
                        updatedAt = payload.getLong("updatedAt"),
                        starred = payload.optBoolean("starred"),
                        pinned = payload.optBoolean("pinned"),
                        localRevision = revision,
                        lastSyncedRevision = revision,
                        remoteRevision = opId,
                        sourceDeviceId = deviceId
                    )
                } finally { plain.fill(0) }
            } finally {
                nonce.fill(0)
                ciphertext.fill(0)
                encryptionKey.fill(0)
            }
        } catch (error: IOException) { throw error }
        catch (error: Exception) { throw IOException("Could not parse encrypted Drive object; data was preserved", error) }
    }

    private fun deriveOperationKey(syncRootKey: ByteArray, operationId: String): ByteArray {
        val output = ByteArray(ROOT_KEY_BYTES)
        val salt = MessageDigest.getInstance("SHA-256").digest(operationId.toByteArray(Charsets.UTF_8))
        val info = "Nivra Drive note envelope v1".toByteArray(Charsets.UTF_8)
        try {
            HKDFBytesGenerator(SHA256Digest()).apply {
                init(HKDFParameters(syncRootKey, salt, info))
            }.generateBytes(output, 0, output.size)
            return output
        } catch (error: Exception) {
            output.fill(0)
            throw IOException("Could not derive a Drive object key", error)
        } finally { salt.fill(0); info.fill(0) }
    }

    private fun aad(operationId: String, revision: Long): ByteArray =
        ByteBuffer.allocate(AAD_PREFIX.size + OP_ID_HEX_LENGTH + 8)
            .put(AAD_PREFIX)
            .put(operationId.toByteArray(Charsets.US_ASCII))
            .putLong(revision)
            .array()

    private fun decode(value: String, minimumBytes: Int): ByteArray {
        val decoded = try { Base64.getDecoder().decode(value) }
        catch (error: Exception) { throw IOException("Invalid encrypted object encoding", error) }
        if (decoded.size < minimumBytes) {
            decoded.fill(0)
            throw IOException("Encrypted object field is too short")
        }
        return decoded
    }

    private const val FORMAT_VERSION = 1
    private const val ROOT_KEY_BYTES = 32
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val MIN_CIPHERTEXT_BYTES = 16
    private const val MAX_ENVELOPE_BYTES = 8 * 1024 * 1024
    private const val OP_ID_HEX_LENGTH = 64
    private val AAD_PREFIX = byteArrayOf(0x4e, 0x56, 0x45, 0x01)
}
