package com.hearopilot.app.data.cloud

import android.util.Base64
import com.hearopilot.app.domain.assist.SttException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject

/**
 * The backup speech service: the same Whisper model through OpenRouter, so a transcript looks
 * the same after a failover. Audio leaves the phone on this path.
 */
class OpenRouterTranscriptionClient @Inject constructor() {

    suspend fun transcribe(wav: ByteArray, apiKey: String, language: String?): String = withContext(Dispatchers.IO) {
        val body = JSONObject()
            .put("model", MODEL)
            .put(
                "input_audio",
                JSONObject().put("data", Base64.encodeToString(wav, Base64.NO_WRAP)).put("format", "wav")
            )
            .put("temperature", 0)
        if (!language.isNullOrBlank()) body.put("language", language)

        val connection = (URL("${ApiEndpoints.openRouter}/audio/transcriptions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(200)
                throw SttException(
                    "OpenRouter speech returned HTTP $status: $detail",
                    retryable = status == 429 || status >= 500
                )
            }
            val reply = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(reply).optString("text").trim()
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val MODEL = "openai/whisper-large-v3-turbo"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
