package it.farnararo.confluo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

data class SttSettings(
    val autoTranscribe: Boolean = false,
    /** Optional override for the STT base URL; blank = `<homeserver>/_confluo/stt`. */
    val baseUrl: String = "",
)

object SttClient {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 120_000
    private val jsonCodec = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class SttResponse(
        val text: String = "",
    )

    fun resolveBaseUrl(homeserverUrl: String, overrideUrl: String = ""): String {
        val custom = overrideUrl.trim().trimEnd('/')
        if (custom.isNotEmpty()) return custom
        val hs = homeserverUrl.trim().trimEnd('/')
        return "$hs/_confluo/stt"
    }

    suspend fun getCached(
        baseUrl: String,
        accessToken: String,
        eventId: String,
    ): String? = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank() || accessToken.isBlank() || eventId.isBlank()) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            val encoded = URLEncoder.encode(eventId, "UTF-8")
            val url = URL("${baseUrl.trimEnd('/')}/transcriptions/$encoded")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = 15_000
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode != 200) return@withContext null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            jsonCodec.decodeFromString(SttResponse.serializer(), body).text.trim().ifEmpty { null }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun transcribe(
        baseUrl: String,
        accessToken: String,
        audioBytes: ByteArray,
        filename: String = "voice.m4a",
        mimeType: String? = null,
        eventId: String? = null,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) {
            return@withContext Result.failure(IllegalStateException("URL STT non configurato"))
        }
        if (audioBytes.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Audio vuoto"))
        }
        var conn: HttpURLConnection? = null
        try {
            val boundary = "----ConfluoStt${UUID.randomUUID().toString().replace("-", "")}"
            val payload = buildMultipartBody(
                boundary = boundary,
                audioBytes = audioBytes,
                filename = filename.ifBlank { "voice.m4a" },
                mimeType = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream",
                eventId = eventId,
            )
            val url = URL("${baseUrl.trimEnd('/')}/transcribe")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
                setFixedLengthStreamingMode(payload.size)
            }
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val msg = when (code) {
                    401, 403 -> "Autenticazione STT non autorizzata ($code)"
                    404 -> "Servizio STT non attivo sul server"
                    413 -> "Audio troppo grande per la trascrizione"
                    else -> "Errore STT ($code): ${body.take(140)}"
                }
                return@withContext Result.failure(IllegalStateException(msg))
            }
            val text = jsonCodec.decodeFromString(SttResponse.serializer(), body).text.trim()
            Result.success(text.ifEmpty { "(nessun parlato rilevato)" })
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }

    internal fun buildMultipartBody(
        boundary: String,
        audioBytes: ByteArray,
        filename: String,
        mimeType: String,
        eventId: String?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeStr(s: String) = out.write(s.toByteArray(Charsets.UTF_8))

        if (!eventId.isNullOrBlank()) {
            val safeEventId = sanitizeHeaderValue(eventId)
            writeStr("--$boundary\r\n")
            writeStr("Content-Disposition: form-data; name=\"event_id\"\r\n\r\n")
            writeStr("$safeEventId\r\n")
        }
        val safeFilename = sanitizeHeaderValue(filename).replace("\"", "_")
        val safeMime = sanitizeMimeType(mimeType)
        writeStr("--$boundary\r\n")
        writeStr("Content-Disposition: form-data; name=\"file\"; filename=\"$safeFilename\"\r\n")
        writeStr("Content-Type: $safeMime\r\n\r\n")
        out.write(audioBytes)
        writeStr("\r\n--$boundary--\r\n")
        return out.toByteArray()
    }

    private fun sanitizeHeaderValue(value: String): String =
        value.replace("\r", "").replace("\n", "")

    private fun sanitizeMimeType(value: String): String {
        val cleaned = sanitizeHeaderValue(value).trim()
        return if (cleaned.isNotEmpty() && cleaned.contains("/") && !cleaned.contains(";")) {
            cleaned
        } else {
            "application/octet-stream"
        }
    }
}
