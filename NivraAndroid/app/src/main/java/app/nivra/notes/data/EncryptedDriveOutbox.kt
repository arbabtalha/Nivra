package app.nivra.notes.data

import android.content.Context
import app.nivra.notes.security.DrivePayloadCrypto
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Durable file-based staging for already end-to-end encrypted Drive payloads.
 * This is an outbox, not a database and not a network transport. A staged operation
 * is immutable: retries read the exact same ciphertext bytes until it is acknowledged.
 */
class EncryptedDriveOutbox(context: Context) {
    private val directory = File(context.noBackupFilesDir, "drive-outbox-v1").apply {
        if (!exists() && !mkdirs()) throw IOException("Could not create the encrypted upload queue")
        if (!isDirectory) throw IOException("Upload queue path is not a directory")
    }
    private val deviceId: String = loadOrCreateDeviceId()

    @Synchronized
    fun stage(note: OfflineNote, syncRootKey: ByteArray): StagedOperation {
        require(note.localRevision > 0 && note.localRevision > note.lastSyncedRevision) {
            "Only a pending note revision can be staged"
        }
        val operationId = DrivePayloadCrypto.operationId(note.id, note.localRevision, deviceId)
        val target = fileFor(operationId)
        if (target.isFile) {
            val existing = target.readBytes()
            try {
                val verificationBytes = existing.copyOf()
                try {
                    val decoded = DrivePayloadCrypto.decryptNote(verificationBytes, syncRootKey)
                    if (decoded.id != note.id || decoded.localRevision != note.localRevision ||
                        decoded.sourceDeviceId != deviceId ||
                        DrivePayloadCrypto.operationId(decoded.id, decoded.localRevision, deviceId) != operationId) {
                        throw IOException("Staged operation does not match this note revision; queue was preserved")
                    }
                } finally { verificationBytes.fill(0) }
                return StagedOperation(operationId, note.id, note.localRevision, existing)
            } catch (error: Exception) {
                existing.fill(0)
                if (error is IOException) throw error
                throw IOException("Could not verify the staged upload; it was preserved", error)
            }
        }
        val payload = DrivePayloadCrypto.encryptNote(note, syncRootKey, deviceId)
        try {
            writeAtomic(target, payload)
            return StagedOperation(operationId, note.id, note.localRevision, payload.copyOf())
        } finally { payload.fill(0) }
    }

    @Synchronized
    fun list(): List<StagedOperation> = directory.listFiles { file -> file.extension == "nvo" }
        ?.sortedBy { it.name }
        ?.map { file ->
            val operationId = file.nameWithoutExtension
            if (!validOperationId(operationId)) throw IOException("Upload queue contains an invalid entry; data was preserved")
            StagedOperation(operationId, noteId = null, revision = null, encryptedPayload = file.readBytes())
        } ?: throw IOException("Could not enumerate the encrypted upload queue")

    /** Remove staged bytes only after the transport has confirmed persistence. */
    @Synchronized
    fun acknowledge(operationId: String) {
        require(validOperationId(operationId)) { "Invalid operation identifier" }
        val file = fileFor(operationId)
        if (file.exists() && !file.delete()) throw IOException("Could not remove acknowledged upload staging")
    }

    private fun loadOrCreateDeviceId(): String {
        val file = File(directory, "device-id.txt")
        if (file.isFile) {
            val value = file.readText(Charsets.US_ASCII).trim()
            if (runCatching { java.util.UUID.fromString(value).toString() == value }.getOrDefault(false)) return value
            throw IOException("This device's sync identity is invalid; queued uploads were preserved")
        }
        val value = java.util.UUID.randomUUID().toString()
        writeAtomic(file, value.toByteArray(Charsets.US_ASCII))
        return value
    }

    private fun fileFor(operationId: String): File {
        require(validOperationId(operationId)) { "Invalid operation identifier" }
        return File(directory, "$operationId.nvo")
    }

    private fun writeAtomic(target: File, bytes: ByteArray) {
        val temporary = File(directory, target.name + ".tmp")
        try {
            FileOutputStream(temporary, false).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: Exception) {
            temporary.delete()
            throw IOException("Could not safely stage the encrypted Drive upload", error)
        }
    }

    private fun validOperationId(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}

data class StagedOperation(
    val operationId: String,
    val noteId: String?,
    val revision: Long?,
    val encryptedPayload: ByteArray,
)
