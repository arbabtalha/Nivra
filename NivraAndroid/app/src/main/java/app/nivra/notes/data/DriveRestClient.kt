package app.nivra.notes.data

import android.content.Context
import android.net.Uri
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Narrow Drive appDataFolder REST client. It never sends note plaintext. */
class DriveRestClient(private val context: Context, private val accessToken: String) {
    fun find(name: String): DriveFile? {
        val query = "name='${name.replace("'", "\\'")}' and trashed=false"
        val url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=10&fields=files(id,name,version)&q=" + encode(query)
        val json = JSONObject(String(request("GET", url), Charsets.UTF_8))
        val files = json.optJSONArray("files") ?: return null
        if (files.length() == 0) return null
        val item = files.getJSONObject(0)
        return DriveFile(item.getString("id"), item.optString("name"), item.optString("version"))
    }

    fun uploadIfAbsent(name: String, payload: ByteArray): DriveFile {
        find(name)?.let { return it }
        return uploadNew(name, payload)
    }

    fun ensureSameOrUpload(name: String, payload: ByteArray): DriveFile {
        val existing = find(name) ?: return uploadNew(name, payload)
        val remoteBytes = download(existing)
        try {
            if (!remoteBytes.contentEquals(payload)) throw IOException("Google Drive میں Nivra کی دوسری کلید موجود ہے؛ خودکار منتقلی روک دی گئی ہے تاکہ نوٹس آپس میں نہ ملیں۔")
        } finally { remoteBytes.fill(0) }
        return existing
    }

    private fun uploadNew(name: String, payload: ByteArray): DriveFile {
        val boundary = "nivra-${UUID.randomUUID()}"
        val metadata = JSONObject().put("name", name).put("mimeType", "application/octet-stream")
            .put("parents", org.json.JSONArray().put("appDataFolder"))
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${metadata}\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(Charsets.UTF_8)
        val suffix = "\r\n--$boundary--".toByteArray(Charsets.UTF_8)
        val body = ByteArray(prefix.size + payload.size + suffix.size)
        System.arraycopy(prefix, 0, body, 0, prefix.size)
        System.arraycopy(payload, 0, body, prefix.size, payload.size)
        System.arraycopy(suffix, 0, body, prefix.size + payload.size, suffix.size)
        try {
            val response = request("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id,name,version", body,
                "multipart/related; boundary=$boundary")
            val created = JSONObject(String(response, Charsets.UTF_8))
            return DriveFile(created.getString("id"), created.optString("name"), created.optString("version"))
        } finally { body.fill(0); prefix.fill(0); suffix.fill(0) }
    }

    fun download(file: DriveFile): ByteArray = request("GET", "https://www.googleapis.com/drive/v3/files/${encodePath(file.id)}?alt=media")

    fun listNoteObjects(): List<DriveFile> {
        val found = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val query = "name contains 'nivra-note-' and trashed=false"
            val url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&pageSize=1000&fields=nextPageToken,files(id,name,version)&q=${encode(query)}" +
                (pageToken?.let { "&pageToken=${encode(it)}" } ?: "")
            val response = JSONObject(String(request("GET", url), Charsets.UTF_8))
            val files = response.optJSONArray("files")
            if (files != null) for (index in 0 until files.length()) {
                val item = files.getJSONObject(index)
                val name = item.optString("name")
                if (name.startsWith("nivra-note-") && name.endsWith("-v1")) {
                    found += DriveFile(item.getString("id"), name, item.optString("version"))
                }
            }
            pageToken = response.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return found
    }

    private fun request(method: String, url: String, body: ByteArray? = null, contentType: String? = null): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType ?: "application/octet-stream")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_RESPONSE_BYTES) throw IOException("Drive response exceeds the allowed size")
                    out.write(buffer, 0, count)
                }
                buffer.fill(0)
                out.toByteArray()
            } ?: byteArrayOf()
            if (status !in 200..299) {
                response.fill(0)
                if (status == 401 || status == 403) throw DriveAuthorizationException("Drive authorization expired or was denied")
                if (status == 429 || status >= 500) throw IOException("Drive is temporarily unavailable (HTTP $status)")
                throw IOException("Drive request failed (HTTP $status)")
            }
            return response
        } finally { connection.disconnect() }
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
    private fun encodePath(value: String): String = Uri.encode(value)

    companion object {
        private const val MAX_RESPONSE_BYTES = 12 * 1024 * 1024
        const val APP_DATA_SPACE = "appDataFolder"
        const val KEY_ENVELOPE_NAME = "nivra-key-envelope-v1"
        fun noteObjectName(operationId: String): String = "nivra-note-$operationId-v1"

        /** Silent if the user's prior consent is still valid; never launches UI from a worker. */
        fun accessToken(context: Context): String {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope("https://www.googleapis.com/auth/drive.appdata")))
                .build()
            val result = Tasks.await(Identity.getAuthorizationClient(context).authorize(request), 45, TimeUnit.SECONDS)
            if (result.hasResolution()) throw DriveAuthorizationException("Open Nivra and reconnect Google Drive to continue syncing")
            return result.accessToken?.takeIf { it.isNotBlank() }
                ?: throw DriveAuthorizationException("Google Drive authorization is required")
        }
    }
}

data class DriveFile(val id: String, val name: String, val version: String?)
class DriveAuthorizationException(message: String) : IOException(message)
