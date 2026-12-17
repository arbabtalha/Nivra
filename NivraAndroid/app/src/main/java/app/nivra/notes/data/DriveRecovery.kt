package app.nivra.notes.data

import app.nivra.notes.security.DrivePayloadCrypto
import app.nivra.notes.security.PassphraseKeyEnvelopeStore
import java.io.IOException

/** Recovery helpers for a freshly installed device. Existing local files are never overwritten. */
object DriveRecovery {
    fun installPassphraseEnvelope(drive: DriveRestClient, keyStore: PassphraseKeyEnvelopeStore) {
        if (keyStore.hasEnvelope()) throw IOException("A local key already exists; recovery will not overwrite it")
        val remote = drive.find(DriveRestClient.KEY_ENVELOPE_NAME)
            ?: throw IOException("No Nivra recovery key was found in this Google Drive account")
        val envelope = drive.download(remote)
        try { keyStore.installEnvelope(envelope) }
        finally { envelope.fill(0) }
    }

    fun restoreNoteSnapshots(drive: DriveRestClient, keyStore: PassphraseKeyEnvelopeStore, noteStore: OfflineNoteStore): Int {
        val rootKey = keyStore.loadForBackgroundSync()
        var imported = 0
        try {
            val newestPerDevice = linkedMapOf<Pair<String, String>, OfflineNote>()
            for (file in drive.listNoteObjects()) {
                val payload = drive.download(file)
                try {
                    val note = DrivePayloadCrypto.decryptNote(payload, rootKey)
                    val device = note.sourceDeviceId ?: throw IOException("Encrypted note is missing its source device")
                    val branch = note.id to device
                    val current = newestPerDevice[branch]
                    if (current == null || note.localRevision > current.localRevision ||
                        (note.localRevision == current.localRevision && note.updatedAt > current.updatedAt)) {
                        newestPerDevice[branch] = note
                    }
                } finally { payload.fill(0) }
            }
            for (note in newestPerDevice.values) if (noteStore.importRemoteIfAbsent(note)) imported++
        } finally { rootKey.fill(0) }
        return imported
    }
}
