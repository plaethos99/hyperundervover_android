package com.hearopilot.app.data.repository

import android.util.Log
import com.hearopilot.app.data.cloud.ApiEndpoints
import com.hearopilot.app.domain.assist.AssistMessage
import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.repository.CloudChatRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject

/**
 * Streaming chat completions over HTTPS against OpenRouter and DeepSeek, parsed from
 * server-sent events. Only reached when the user enabled cloud mode in Live Assist.
 */
class CloudChatRepositoryImpl @Inject constructor() : CloudChatRepository {

    companion object {
        private const val TAG = "CloudChatRepository"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 60_000
    }

    override fun streamChat(
        provider: CloudProvider,
        model: String,
        apiKey: String,
        systemPrompt: String,
        stablePrefix: String,
        userPrompt: String,
        maxTokens: Int
    ): Flow<String> = callbackFlow {
        val body = buildBody(provider, model.trim(), systemPrompt, stablePrefix, userPrompt, maxTokens)
        streamBody(provider, model, apiKey, body) { send(it) }
    }

    override fun streamMessages(
        provider: CloudProvider,
        model: String,
        apiKey: String,
        messages: List<AssistMessage>,
        temperature: Double,
        maxTokens: Int
    ): Flow<String> = callbackFlow {
        val body = JSONObject()
            .put("model", model.trim())
            .put("stream", true)
            .put("max_tokens", maxTokens)
            .put("temperature", temperature)
            .put("messages", JSONArray().also { array -> messages.forEach { array.put(encodeMessage(it)) } })
        when (provider) {
            CloudProvider.OPENROUTER -> {
                body.put("reasoning", JSONObject().put("effort", "none").put("exclude", true))
                body.put("provider", JSONObject().put("sort", "latency").put("allow_fallbacks", true))
            }
            // flash thinks by default, about 11 s before the first word. This is DeepSeek's own switch.
            CloudProvider.DEEPSEEK -> body.put("thinking", JSONObject().put("type", "disabled"))
        }
        streamBody(provider, model, apiKey, body) { send(it) }
    }

    private fun encodeMessage(message: AssistMessage): JSONObject {
        val role = when (message.role) {
            AssistMessage.Role.SYSTEM -> "system"
            AssistMessage.Role.USER -> "user"
            AssistMessage.Role.ASSISTANT -> "assistant"
        }
        val out = JSONObject().put("role", role)
        if (message.imageBase64 == null) return out.put("content", message.text)
        val parts = JSONArray()
            .put(JSONObject().put("type", "text").put("text", message.text))
            .put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:${message.imageMime};base64,${message.imageBase64}")
                )
            )
        return out.put("content", parts)
    }

    private suspend fun kotlinx.coroutines.channels.ProducerScope<String>.streamBody(
        provider: CloudProvider,
        model: String,
        apiKey: String,
        body: JSONObject,
        emit: suspend (String) -> Unit
    ) {
        val url = when (provider) {
            CloudProvider.OPENROUTER -> ApiEndpoints.openRouter + "/chat/completions"
            CloudProvider.DEEPSEEK -> ApiEndpoints.deepSeek + "/chat/completions"
        }
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "text/event-stream")
            if (provider == CloudProvider.OPENROUTER) setRequestProperty("X-Title", "HyperUndercover")
        }

        launch(Dispatchers.IO) {
            try {
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
                val status = connection.responseCode
                if (status !in 200..299) {
                    val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    throw IOException(describeHttpError(provider, status, error))
                }
                connection.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val chunk = SseParser.parseLine(line) ?: continue
                        chunk.error?.let { throw IOException(it) }
                        chunk.content?.let { emit(it) }
                        if (chunk.done) break
                    }
                }
                close()
            } catch (e: Exception) {
                Log.w(TAG, "$model via ${provider.label} failed: ${e.message}")
                close(e)
            }
        }

        // Disconnecting unblocks a pending readLine() when the collector cancels.
        awaitClose { connection.disconnect() }
    }

    private fun buildBody(
        provider: CloudProvider,
        model: String,
        systemPrompt: String,
        stablePrefix: String,
        userPrompt: String,
        maxTokens: Int
    ): JSONObject {
        val system = JSONObject().put("role", "system").put("content", systemPrompt)
        val body = JSONObject()
            .put("model", model)
            .put("stream", true)
            .put("max_tokens", maxTokens)

        when (provider) {
            CloudProvider.OPENROUTER -> {
                // Anthropic models only cache with explicit breakpoints: mark the end of the
                // transcript so repeated presses in a meeting reuse it.
                val user = if (model.startsWith("anthropic/") && stablePrefix.isNotEmpty() &&
                    userPrompt.startsWith(stablePrefix)
                ) {
                    val parts = JSONArray().put(
                        JSONObject().put("type", "text").put("text", stablePrefix)
                            .put("cache_control", JSONObject().put("type", "ephemeral"))
                    )
                    val rest = userPrompt.substring(stablePrefix.length)
                    if (rest.isNotEmpty()) parts.put(JSONObject().put("type", "text").put("text", rest))
                    JSONObject().put("role", "user").put("content", parts)
                } else {
                    JSONObject().put("role", "user").put("content", userPrompt)
                }
                body.put("messages", JSONArray().put(system).put(user))
                // Answers are read mid-meeting: speed over deliberation.
                body.put("reasoning", JSONObject().put("effort", "none").put("exclude", true))
                body.put("provider", JSONObject().put("sort", "latency").put("allow_fallbacks", true))
            }
            CloudProvider.DEEPSEEK -> {
                val user = JSONObject().put("role", "user").put("content", userPrompt)
                body.put("messages", JSONArray().put(system).put(user))
                body.put("thinking", JSONObject().put("type", "disabled"))
                body.put("temperature", 0.3)
            }
        }
        return body
    }

    private fun describeHttpError(provider: CloudProvider, status: Int, body: String): String {
        val detail = try {
            JSONObject(body).optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            null
        }
        val hint = when (status) {
            401, 403 -> " (check the ${provider.label} API key)"
            402 -> " (out of ${provider.label} credit)"
            429 -> " (rate limited)"
            else -> ""
        }
        return "HTTP $status$hint${detail?.let { ": $it" }.orEmpty()}"
    }
}

/** One parsed server-sent event line from an OpenAI-compatible stream. */
internal data class SseChunk(
    val content: String? = null,
    val error: String? = null,
    val done: Boolean = false
)

internal object SseParser {
    /** Returns null for blank lines, keep-alive comments and unparseable data. */
    fun parseLine(rawLine: String): SseChunk? {
        val line = rawLine.trimEnd('\r')
        if (!line.startsWith("data:")) return null
        val data = line.removePrefix("data:").trim()
        if (data == "[DONE]") return SseChunk(done = true)
        val json = try {
            JSONObject(data)
        } catch (e: Exception) {
            return null
        }
        json.optJSONObject("error")?.let { error ->
            return SseChunk(error = error.optString("message").ifBlank { error.toString() })
        }
        // Only visible content; reasoning / reasoning_content deltas are skipped.
        val content = json.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("delta")
            ?.let { delta -> if (delta.isNull("content")) null else delta.optString("content") }
            ?.takeIf { it.isNotEmpty() }
        return SseChunk(content = content)
    }
}
