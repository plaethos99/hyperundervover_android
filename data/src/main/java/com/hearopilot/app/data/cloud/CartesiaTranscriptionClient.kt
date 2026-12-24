package com.hearopilot.app.data.cloud

import com.hearopilot.app.domain.assist.SttException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.inject.Inject

/**
 * Cartesia's batch speech-to-text (`POST /stt`, model ink-whisper). It cannot detect the
 * language: without one it assumes English. Audio leaves the phone on this path.
 */
class CartesiaTranscriptionClient @Inject constructor() {

    suspend fun transcribe(wav: ByteArray, apiKey: String, language: String, maxAttempts: Int = 1): String =
        withContext(Dispatchers.IO) {
            var attempt = 1
            while (true) {
                try {
                    return@withContext sendOnce(wav, apiKey, language)
                } catch (e: SttException) {
                    if (!e.retryable || attempt >= maxAttempts) throw e
                    delay(e.retryAfterSeconds?.let { (it.coerceAtMost(MAX_RETRY_AFTER_SECONDS) * 1000).toLong() } ?: (500L * attempt))
                } catch (e: IOException) {
                    if (attempt >= maxAttempts) throw e
                    delay(500L * attempt)
                }
                attempt++
            }
            @Suppress("UNREACHABLE_CODE") ""
        }

    private fun sendOnce(wav: ByteArray, apiKey: String, language: String): String {
        val boundary = "----HyperUndercover${UUID.randomUUID()}"
        val connection = (URL("${ApiEndpoints.cartesia}/stt").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Cartesia-Version", API_VERSION)
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            connection.outputStream.buffered().use { out ->
                out.write(
                    ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                        "Content-Type: audio/wav\r\n\r\n").toByteArray()
                )
                out.write(wav)
                out.write("\r\n".toByteArray())
                for ((name, value) in listOf("model" to MODEL, "language" to language)) {
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
                }
                out.write("--$boundary--\r\n".toByteArray())
            }
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
                val hint = when (status) {
                    401, 403 -> " (check the Cartesia API key)"
                    402 -> " (out of Cartesia credit)"
                    429 -> " (rate limited)"
                    else -> ""
                }
                throw SttException(
                    "Cartesia returned HTTP $status$hint: $detail",
                    retryable = status == 429 || status >= 500,
                    retryAfterSeconds = connection.getHeaderField("retry-after")?.toDoubleOrNull()
                )
            }
            val reply = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(reply).optString("text").trim()
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val MODEL = "ink-whisper"
        const val API_VERSION = "2026-08-14"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
        const val MAX_RETRY_AFTER_SECONDS = 10.0
    }
}
