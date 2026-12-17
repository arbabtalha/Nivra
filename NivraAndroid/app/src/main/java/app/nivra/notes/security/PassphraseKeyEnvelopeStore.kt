package app.nivra.notes.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.text.Normalizer
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import android.util.Base64

/**
 * Local encrypted key envelope. It stores no passphrase. The random account key is
 * wrapped using Argon2id-derived key material. Drive upload/recovery is not wired yet.
 * Parameters are versioned and must be benchmarked/reviewed on supported devices.
 */
class PassphraseKeyEnvelopeStore(context: Context) {
    private val directory = File(context.noBackupFilesDir, "nivra-account-key-v1")
    private val file = File(directory, "envelope.json")
    private val deviceWrappedFile = File(directory, "device-wrapped-key.bin")
    private val deviceKeyAlias = "app.nivra.notes.sync-root-wrap.v1"
    private val random = SecureRandom()

    fun hasEnvelope(): Boolean = file.isFile

    /** Opaque encrypted envelope for the future Drive transport; contains no plaintext key. */
    @Synchronized
    fun exportEnvelope(): ByteArray {
        if (!file.isFile) throw IOException("Nivra key envelope is not available")
        val bytes = file.readBytes()
        if (bytes.size > MAX_ENVELOPE_BYTES) { bytes.fill(0); throw IOException("Nivra key envelope is too large") }
        validateEnvelope(bytes)
        return bytes
    }

    /** Remove an imported, unopened envelope after a failed recovery-secret check. */
    @Synchronized
    fun discardUnopenedImportedEnvelope() {
        if (deviceWrappedFile.exists()) throw IOException("Cannot discard an envelope after the account key was opened")
        if (file.exists() && !file.delete()) throw IOException("Could not remove the unverified imported envelope")
    }

    /** Install a downloaded envelope only when none exists; caller must unlock it before use. */
    @Synchronized
    fun installEnvelope(envelope: ByteArray) {
        if (file.exists()) throw IOException("A local Nivra key envelope already exists")
        if (envelope.size > MAX_ENVELOPE_BYTES) throw IOException("Nivra key envelope is too large")
        validateEnvelope(envelope)
        if (!directory.exists() && !directory.mkdirs()) throw IOException("Could not create key storage")
        atomicWriteFile(file, envelope)
    }

    /** Return the SRK for a background sync worker; caller must zero the returned bytes. */
    @Synchronized
    fun loadForBackgroundSync(): ByteArray {
        if (!deviceWrappedFile.isFile) throw IOException("Device sync key is not available; unlock Nivra first")
        val bytes = deviceWrappedFile.readBytes()
        try {
            if (bytes.size != DEVICE_MAGIC.size + NONCE_BYTES + ROOT_KEY_BYTES + TAG_BYTES || !bytes.copyOfRange(0, DEVICE_MAGIC.size).contentEquals(DEVICE_MAGIC)) {
                throw IOException("Device sync-key wrapper is invalid; encrypted data was preserved")
            }
            val nonce = bytes.copyOfRange(DEVICE_MAGIC.size, DEVICE_MAGIC.size + NONCE_BYTES)
            val ciphertext = bytes.copyOfRange(DEVICE_MAGIC.size + NONCE_BYTES, bytes.size)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, getExistingDeviceKey(), GCMParameterSpec(TAG_BITS, nonce))
                cipher.updateAAD(DEVICE_AAD)
                return cipher.doFinal(ciphertext)
            } catch (error: Exception) {
                throw IOException("Could not open the device sync key; encrypted data was preserved", error)
            } finally { nonce.fill(0); ciphertext.fill(0) }
        } finally { bytes.fill(0) }
    }

    @Synchronized
    fun create(passphrase: CharArray) {
        validatePassphrase(passphrase)
        if (file.exists()) throw IOException("A Nivra key envelope already exists")
        val parent = file.parentFile ?: throw IOException("Could not prepare key storage")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Could not create key storage")

        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val rootKey = ByteArray(ROOT_KEY_BYTES).also(random::nextBytes)
        var wrappingKey = byteArrayOf()
        var ciphertext = byteArrayOf()
        var envelope = byteArrayOf()
        try {
            wrappingKey = derive(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(wrappingKey, "AES"))
            cipher.updateAAD(aad(salt))
            ciphertext = cipher.doFinal(rootKey)
            envelope = JSONObject()
                .put("format", FORMAT_VERSION)
                .put("kdf", KDF_ID)
                .put("memoryKiB", MEMORY_KIB)
                .put("iterations", ITERATIONS)
                .put("parallelism", PARALLELISM)
                .put("salt", encode(salt))
                .put("nonce", encode(cipher.iv))
                .put("wrappedKey", encode(ciphertext))
                .toString().toByteArray(Charsets.UTF_8)
            atomicWrite(envelope)
            writeDeviceWrappedKey(rootKey)
        } finally {
            salt.fill(0)
            rootKey.fill(0)
            wrappingKey.fill(0)
            ciphertext.fill(0)
            envelope.fill(0)
        }
    }

    /** Returns false for a wrong passphrase. Corrupt/unsupported files throw and remain untouched. */
    @Synchronized
    fun unlock(passphrase: CharArray): Boolean {
        validatePassphrase(passphrase)
        if (!file.isFile) throw IOException("Nivra recovery key is not available on this device")
        val bytes = file.readBytes()
        if (bytes.size > MAX_ENVELOPE_BYTES) throw IOException("Nivra key envelope is too large")
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            if (json.getInt("format") != FORMAT_VERSION || json.getString("kdf") != KDF_ID) {
                throw IOException("Unsupported Nivra key envelope version")
            }
            if (json.getInt("memoryKiB") != MEMORY_KIB || json.getInt("iterations") != ITERATIONS || json.getInt("parallelism") != PARALLELISM) {
                throw IOException("Unsupported key derivation settings")
            }
            val salt = decode(json.getString("salt"), SALT_BYTES)
            val nonce = decode(json.getString("nonce"), NONCE_BYTES)
            val ciphertext = decode(json.getString("wrappedKey"), ROOT_KEY_BYTES + TAG_BYTES)
            val wrappingKey = derive(passphrase, salt)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(wrappingKey, "AES"), GCMParameterSpec(TAG_BITS, nonce))
                cipher.updateAAD(aad(salt))
                val rootKey = try { cipher.doFinal(ciphertext) } catch (_: AEADBadTagException) { return false }
                try {
                    if (rootKey.size != ROOT_KEY_BYTES) return false
                    writeDeviceWrappedKey(rootKey)
                    return true
                } finally { rootKey.fill(0) }
            } finally {
                salt.fill(0)
                nonce.fill(0)
                ciphertext.fill(0)
                wrappingKey.fill(0)
            }
        } catch (error: IOException) {
            throw error
        } catch (error: Exception) {
            throw IOException("Could not read the Nivra key envelope; it was preserved", error)
        } finally {
            bytes.fill(0)
        }
    }

    private fun writeDeviceWrappedKey(rootKey: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateDeviceKeyAfterPassphraseUnlock())
        cipher.updateAAD(DEVICE_AAD)
        val ciphertext = cipher.doFinal(rootKey)
        val wrapped = DEVICE_MAGIC + cipher.iv + ciphertext
        try { atomicWriteFile(deviceWrappedFile, wrapped) }
        finally { ciphertext.fill(0); wrapped.fill(0) }
    }

    private fun getOrCreateDeviceKeyAfterPassphraseUnlock(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = try { ks.getKey(deviceKeyAlias, null) as? SecretKey }
        catch (_: UnrecoverableKeyException) {
            // Safe to rotate only here: caller has just authenticated with the Nivra passphrase.
            ks.deleteEntry(deviceKeyAlias)
            null
        }
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(deviceKeyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun getExistingDeviceKey(): SecretKey =
        (KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(deviceKeyAlias, null) as? SecretKey)
            ?: throw IOException("Device-wrapped sync key is unavailable; unlock Nivra with the passphrase")

    private fun validateEnvelope(bytes: ByteArray) {
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            if (json.getInt("format") != FORMAT_VERSION || json.getString("kdf") != KDF_ID ||
                json.getInt("memoryKiB") != MEMORY_KIB || json.getInt("iterations") != ITERATIONS ||
                json.getInt("parallelism") != PARALLELISM) throw IOException("Unsupported Nivra key envelope")
            val salt = decode(json.getString("salt"), SALT_BYTES)
            val nonce = decode(json.getString("nonce"), NONCE_BYTES)
            val wrapped = decode(json.getString("wrappedKey"), ROOT_KEY_BYTES + TAG_BYTES)
            salt.fill(0); nonce.fill(0); wrapped.fill(0)
        } catch (error: IOException) { throw error }
        catch (error: Exception) { throw IOException("Invalid Nivra key envelope", error) }
    }

    private fun derive(passphrase: CharArray, salt: ByteArray): ByteArray {
        val normalized = Normalizer.normalize(String(passphrase), Normalizer.Form.NFC)
        val passwordBytes = normalized.toByteArray(Charsets.UTF_8)
        val output = ByteArray(ROOT_KEY_BYTES)
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withIterations(ITERATIONS)
            .withMemoryAsKB(MEMORY_KIB)
            .withParallelism(PARALLELISM)
            .build()
        try {
            Argon2BytesGenerator().apply { init(parameters) }.generateBytes(passwordBytes, output)
            return output
        } catch (error: Exception) {
            output.fill(0)
            throw IOException("Could not derive the Nivra key on this device", error)
        } finally {
            passwordBytes.fill(0)
            parameters.clear()
        }
    }

    private fun atomicWrite(bytes: ByteArray) = atomicWriteFile(file, bytes)

    private fun atomicWriteFile(target: File, bytes: ByteArray) {
        val temporary = File(target.parentFile, target.name + ".tmp")
        try {
            FileOutputStream(temporary, false).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: Exception) {
            temporary.delete()
            throw IOException("Could not safely save the Nivra key envelope", error)
        }
    }

    private fun validatePassphrase(passphrase: CharArray) {
        val normalized = Normalizer.normalize(String(passphrase), Normalizer.Form.NFC)
        val codePoints = normalized.codePointCount(0, normalized.length)
        require(codePoints >= MIN_PASSPHRASE_CODEPOINTS) { "Use at least $MIN_PASSPHRASE_CODEPOINTS characters" }
        require(passphrase.size <= MAX_PASSPHRASE_CHARS) { "Passphrase is too long" }
    }

    private fun aad(salt: ByteArray): ByteArray {
        val parameters = ByteBuffer.allocate(12)
            .putInt(MEMORY_KIB)
            .putInt(ITERATIONS)
            .putInt(PARALLELISM)
            .array()
        return byteArrayOf(FORMAT_VERSION.toByte()) + KDF_ID.toByteArray(Charsets.UTF_8) + parameters + salt
    }
    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(value: String, expectedBytes: Int): ByteArray {
        val decoded = try { Base64.decode(value, Base64.NO_WRAP) } catch (error: Exception) { throw IOException("Invalid key envelope encoding", error) }
        if (decoded.size != expectedBytes) {
            decoded.fill(0)
            throw IOException("Invalid key envelope field length")
        }
        return decoded
    }

    companion object {
        private const val FORMAT_VERSION = 1
        private const val KDF_ID = "argon2id-bc-1.87-v1"
        private const val MEMORY_KIB = 64 * 1024
        private const val ITERATIONS = 3
        private const val PARALLELISM = 1
        private const val SALT_BYTES = 16
        private const val NONCE_BYTES = 12
        private const val ROOT_KEY_BYTES = 32
        private const val TAG_BITS = 128
        private const val TAG_BYTES = 16
        private const val MIN_PASSPHRASE_CODEPOINTS = 12
        private const val MAX_PASSPHRASE_CHARS = 1024
        private const val MAX_ENVELOPE_BYTES = 16 * 1024
        private val DEVICE_MAGIC = byteArrayOf(0x4e, 0x56, 0x44, 0x01)
        private val DEVICE_AAD = "nivra-device-sync-root-wrap-v1".toByteArray(Charsets.UTF_8)
    }
}
