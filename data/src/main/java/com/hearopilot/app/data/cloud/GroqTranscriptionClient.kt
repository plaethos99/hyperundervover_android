package com.hearopilot.app.data.cloud

import android.util.Log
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
 * Cloud transcription through Groq's hosted Whisper (OpenAI-compatible
 * `/audio/transcriptions` endpoint), ported from Meetly's groq_provider.rs.
 * Audio leaves the phone on this path.
 */
class GroqTranscriptionClient @Inject constructor() {

    companion object {
        private const val TAG = "GroqTranscription"
        private const val MAX_ATTEMPTS = 3
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_RETRY_AFTER_SECONDS = 10.0
    }

    /** [retryable] is false for errors that will not go away on their own (bad key, bad request). */
    class GroqException(message: String, val retryable: Boolean, val retryAfterSeconds: Double?) :
        IOException(message)

    /**
     * Transcribes one WAV clip.
     *
     * @param language ISO-639-1 code, or null to auto-detect
     * @param prompt Tail of the previous transcript; keeps names and wording consistent
     * @param translate Use the translations endpoint (output in English)
     */
    suspend fun transcribe(
        wav: ByteArray,
        apiKey: String,
        model: String,
        language: String?,
        prompt: String?,
        translate: Boolean = false,
        maxAttempts: Int = MAX_ATTEMPTS
    ): String = withContext(Dispatchers.IO) {
        var lastError: IOException? = null
        for (attempt in 1..maxAttempts) {
            try {
                return@withContext sendOnce(wav, apiKey, model, language, prompt, translate).trim()
            } catch (e: GroqException) {
                lastError = e
                Log.w(TAG, "Attempt $attempt/$maxAttempts failed: ${e.message}")
                if (!e.retryable || attempt == maxAttempts) break
                val waitMs = e.retryAfterSeconds?.let { (it.coerceAtMost(MAX_RETRY_AFTER_SECONDS) * 1000).toLong() }
                    ?: (500L shl (attempt - 1))
                delay(waitMs)
            } catch (e: IOException) {
                // Network errors (timeouts, dropped connections) are worth retrying.
                lastError = e
                Log.w(TAG, "Attempt $attempt/$maxAttempts failed: ${e.message}")
                if (attempt == maxAttempts) break
                delay(500L shl (attempt - 1))
            }
        }
        throw lastError ?: IOException("Groq transcription failed")
    }

    private fun sendOnce(
        wav: ByteArray,
        apiKey: String,
        model: String,
        language: String?,
        prompt: String?,
        translate: Boolean
    ): String {
        val boundary = "----HyperUndercover${UUID.randomUUID()}"
        val endpoint = if (translate) "translations" else "transcriptions"
        val connection = (URL("${ApiEndpoints.groq}/audio/$endpoint").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            connection.outputStream.buffered().use { out ->
                fun field(name: String, value: String) {
                    out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
                }
                out.write(
                    ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                        "Content-Type: audio/wav\r\n\r\n").toByteArray()
                )
                out.write(wav)
                out.write("\r\n".toByteArray())
                field("model", model)
                field("response_format", "json")
                field("temperature", "0")
                if (!language.isNullOrBlank() && !translate) field("language", language)
                if (!prompt.isNullOrBlank()) field("prompt", prompt)
                out.write("--$boundary--\r\n".toByteArray())
            }

            val status = connection.responseCode
            if (status !in 200..299) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val detail = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(200)
                val hint = when (status) {
                    401, 403 -> " (check the Groq API key)"
                    429 -> " (rate limited)"
                    else -> ""
                }
                throw GroqException(
                    message = "Groq returned HTTP $status$hint: $detail",
                    retryable = status == 429 || status >= 500,
                    retryAfterSeconds = connection.getHeaderField("retry-after")?.toDoubleOrNull()
                )
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return JSONObject(body).optString("text")
        } finally {
            connection.disconnect()
        }
    }
}
