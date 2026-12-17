package app.nivra.notes.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.nivra.notes.security.PassphraseKeyEnvelopeStore
import java.io.IOException

/** Background uploader: local note files remain authoritative until Drive confirms each write. */
class DriveSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val keyStore = PassphraseKeyEnvelopeStore(applicationContext)
        val localStore = OfflineNoteStore.get(applicationContext)
        val outbox = EncryptedDriveOutbox(applicationContext)
        var syncRootKey: ByteArray? = null
        var token: String? = null
        return try {
            val accessToken = DriveRestClient.accessToken(applicationContext)
            token = accessToken
            val drive = DriveRestClient(applicationContext, accessToken)
            // Make the passphrase-protected recovery envelope available before note snapshots.
            val keyEnvelope = keyStore.exportEnvelope()
            try { drive.ensureSameOrUpload(DriveRestClient.KEY_ENVELOPE_NAME, keyEnvelope) }
            finally { keyEnvelope.fill(0) }

            val rootKey = keyStore.loadForBackgroundSync()
            syncRootKey = rootKey
            for (note in localStore.listPendingUploads()) {
                val staged = outbox.stage(note, rootKey)
                try {
                    val remote = drive.ensureSameOrUpload(DriveRestClient.noteObjectName(staged.operationId), staged.encryptedPayload)
                    if (!localStore.markUploaded(note.id, note.localRevision, remote.version ?: remote.id)) {
                        // A newer revision exists; keep it pending and enqueue a later pass.
                        enqueue(applicationContext)
                    }
                    outbox.acknowledge(staged.operationId)
                } finally { staged.encryptedPayload.fill(0) }
            }
            val imported = DriveRecovery.restoreNoteSnapshots(drive, keyStore, localStore)
            if (imported > 0 && localStore.listPendingUploads().isNotEmpty()) enqueue(applicationContext)
            Result.success()
        } catch (error: DriveAuthorizationException) {
            Result.failure()
        } catch (error: IOException) {
            Result.retry()
        } catch (_: Exception) {
            Result.retry()
        } finally {
            syncRootKey?.fill(0)
            token = null
        }
    }

    companion object {
        private const val UNIQUE_WORK = "nivra-drive-sync-v1"
        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<DriveSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
