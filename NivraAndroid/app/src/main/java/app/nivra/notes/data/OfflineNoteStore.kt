package app.nivra.notes.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted file-based offline working copy. This is intentionally not a database.
 * Google Drive is intended to become the durable sync destination; Drive sync itself
 * is not implemented by this class. Files are AES-GCM protected by an Android Keystore
 * key local to this installation. If the Keystore key is lost, these cache files cannot
 * be opened; they must never be deleted automatically.
 */
class OfflineNoteStore private constructor(context: Context) {
    private val directory = File(context.noBackupFilesDir, "offline-notes-v1").apply {
        if (!exists() && !mkdirs()) throw IOException("Could not create the encrypted offline cache")
        if (!isDirectory) throw IOException("Offline cache path is not a directory")
    }
    private val alias = "app.nivra.notes.offline-cache.v1"

    @Synchronized
    fun list(): List<OfflineNote> {
        val files = directory.listFiles { file -> file.extension == "nv1" }
            ?: throw IOException("Could not enumerate encrypted offline notes")
        return files.map { file -> decode(file.nameWithoutExtension, file.readBytes()) }
            .sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun save(note: OfflineNote) {
        require(validId(note.id)) { "Invalid note identifier" }
        val current = read(note.id)
        writeExact(note.copy(
            localRevision = (current?.localRevision ?: 0L) + 1L,
            lastSyncedRevision = current?.lastSyncedRevision ?: 0L,
            remoteRevision = current?.remoteRevision
        ))
    }

    @Synchronized
    fun importRemoteIfAbsent(note: OfflineNote): Boolean {
        require(validId(note.id) && note.localRevision > 0) { "Invalid remote note" }
        val target = File(directory, "${note.id}.nv1")
        if (!target.exists()) {
            writeExact(note.copy(lastSyncedRevision = note.localRevision))
            return true
        }
        val existing = read(note.id)
        if (existing == null || (existing.title == note.title && existing.body == note.body &&
                existing.createdAt == note.createdAt && existing.updatedAt == note.updatedAt &&
                existing.starred == note.starred && existing.pinned == note.pinned)) return false
        val operationId = note.remoteRevision ?: return false
        val markerHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(operationId.toByteArray(Charsets.UTF_8)).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val marker = File(directory, "import-$markerHash.done")
        if (marker.exists()) return false
        val conflictCopy = note.copy(
            id = java.util.UUID.randomUUID().toString(),
            title = "Recovered copy - ${note.title}".take(200),
            localRevision = 1L,
            lastSyncedRevision = 0L,
            remoteRevision = null
        )
        writeExact(conflictCopy)
        FileOutputStream(marker, false).use { stream -> stream.write(byteArrayOf(1)); stream.fd.sync() }
        return true
    }

    @Synchronized
    fun listPendingUploads(): List<OfflineNote> = list().filter { it.localRevision > it.lastSyncedRevision }

    /** Acknowledge only the exact revision that was uploaded; newer local edits stay pending. */
    @Synchronized
    fun markUploaded(id: String, uploadedRevision: Long, remoteRevision: String): Boolean {
        require(remoteRevision.isNotBlank() && remoteRevision.length <= 256) { "Invalid remote revision" }
        val current = read(id) ?: return false
        if (current.localRevision != uploadedRevision) return false
        writeExact(current.copy(lastSyncedRevision = uploadedRevision, remoteRevision = remoteRevision))
        return true
    }

    private fun writeExact(note: OfflineNote) {
        require(validId(note.id)) { "Invalid note identifier" }
        val key = getOrCreateKey()
        val plain = JSONObject()
            .put("id", note.id)
            .put("title", note.title)
            .put("body", note.body)
            .put("createdAt", note.createdAt)
            .put("updatedAt", note.updatedAt)
            .put("starred", note.starred)
            .put("pinned", note.pinned)
            .put("localRevision", note.localRevision)
            .put("lastSyncedRevision", note.lastSyncedRevision)
            .put("remoteRevision", note.remoteRevision)
            .put("sourceDeviceId", note.sourceDeviceId)
            .toString().toByteArray(Charsets.UTF_8)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(aad(note.id))
        val encrypted = cipher.doFinal(plain)
        val output = MAGIC + cipher.iv + encrypted
        plain.fill(0)

        val target = File(directory, "${note.id}.nv1")
        val temporary = File(directory, "${note.id}.tmp")
        try {
            FileOutputStream(temporary, false).use { stream ->
                stream.write(output)
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: Exception) {
            temporary.delete()
            throw IOException("Could not commit the encrypted offline note", error)
        } finally {
            output.fill(0)
            encrypted.fill(0)
        }
    }

    @Synchronized
    fun read(id: String): OfflineNote? {
        if (!validId(id)) return null
        val file = File(directory, "$id.nv1")
        if (!file.exists()) return null
        return decode(id, file.readBytes())
    }

    private fun decode(expectedId: String, bytes: ByteArray): OfflineNote {
        if (bytes.size < MAGIC.size + NONCE_BYTES + TAG_BYTES || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
            throw IOException("An encrypted offline note has an invalid format; data was preserved")
        }
        val nonceStart = MAGIC.size
        val nonce = bytes.copyOfRange(nonceStart, nonceStart + NONCE_BYTES)
        val ciphertext = bytes.copyOfRange(nonceStart + NONCE_BYTES, bytes.size)
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getExistingKey(), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(expectedId))
            val plain = cipher.doFinal(ciphertext)
            try {
                val json = JSONObject(String(plain, Charsets.UTF_8))
                val actualId = json.getString("id")
                if (actualId != expectedId) throw IOException("Encrypted note identifier does not match its file")
                return OfflineNote(
                    id = actualId,
                    title = json.optString("title"),
                    body = json.optString("body"),
                    createdAt = json.optLong("createdAt"),
                    updatedAt = json.optLong("updatedAt"),
                    starred = json.optBoolean("starred"),
                    pinned = json.optBoolean("pinned"),
                    localRevision = json.optLong("localRevision", 1L),
                    lastSyncedRevision = json.optLong("lastSyncedRevision", 0L),
                    remoteRevision = json.optString("remoteRevision").takeIf { it.isNotBlank() },
                    sourceDeviceId = json.optString("sourceDeviceId").takeIf { it.isNotBlank() }
                )
            } finally { plain.fill(0) }
        } catch (error: Exception) {
            if (error is IOException) throw error
            // Preserve unreadable ciphertext. Never reset the key or delete the file here.
            throw IOException("Could not authenticate or decrypt an offline note; encrypted data was preserved", error)
        } finally {
            nonce.fill(0)
            ciphertext.fill(0)
            bytes.fill(0)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val existingFiles = directory.listFiles { file -> file.extension == "nv1" }
            ?: throw IOException("Could not inspect encrypted offline notes")
        if (existingFiles.isNotEmpty()) throw IOException("Offline cache key is missing; encrypted notes were preserved")
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun getExistingKey(): SecretKey = (KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(alias, null) as? SecretKey)
        ?: throw IOException("Offline cache key is missing; encrypted notes were preserved")

    private fun aad(id: String): ByteArray = "nivra-offline-note-v1:$id".toByteArray(Charsets.UTF_8)
    private fun validId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)

    companion object {
        @Volatile private var instance: OfflineNoteStore? = null

        fun get(context: Context): OfflineNoteStore = instance ?: synchronized(this) {
            instance ?: OfflineNoteStore(context.applicationContext).also { instance = it }
        }

        private val MAGIC = byteArrayOf(0x4e, 0x56, 0x01)
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = 16
    }
}

data class OfflineNote(
    val id: String,
    val title: String,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long,
    val starred: Boolean = false,
    val pinned: Boolean = false,
    val localRevision: Long = 0L,
    val lastSyncedRevision: Long = 0L,
    val remoteRevision: String? = null,
    val sourceDeviceId: String? = null,
)
