package com.hearopilot.app.data.repository

import com.hearopilot.app.data.cloud.ApiEndpoints
import com.hearopilot.app.domain.assist.WebResult
import com.hearopilot.app.domain.repository.WebSearchRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject

/**
 * DeepSeek's search endpoint, POST /v1/tools/search with the same key as chat. Each result has
 * a summary written for model use and a rerank_score from 0 to 3.
 */
class WebSearchRepositoryImpl @Inject constructor() : WebSearchRepository {

    override suspend fun search(query: String, question: String, apiKey: String, count: Int): List<WebResult> =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("query", query).put("count", count)
            if (question.isNotBlank()) body.put("ori_question", question)

            val connection = (URL("${ApiEndpoints.deepSeek}/v1/tools/search").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            try {
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
                val status = connection.responseCode
                if (status !in 200..299) throw IOException("DeepSeek search failed: HTTP $status")
                val reply = connection.inputStream.bufferedReader().use { it.readText() }
                parse(reply)
            } finally {
                connection.disconnect()
            }
        }

    private fun parse(reply: String): List<WebResult> {
        val items = JSONObject(reply).optJSONArray("results") ?: return emptyList()
        return (0 until items.length()).mapNotNull { i ->
            val item = items.optJSONObject(i) ?: return@mapNotNull null
            val url = item.optString("url")
            val summary = item.optString("summary").ifEmpty { item.optString("snippet") }
            if (url.isEmpty() || summary.isEmpty()) return@mapNotNull null
            val siteName = item.optString("site_name")
            WebResult(
                title = item.optString("title").ifEmpty { siteName.ifEmpty { url } },
                url = url,
                siteName = siteName,
                date = item.optString("date").takeIf { it.isNotEmpty() && it != "null" },
                summary = summary,
                score = item.optDouble("rerank_score", 0.0)
            )
        }
    }

    private companion object {
        const val TIMEOUT_MS = 8_000
    }
}
