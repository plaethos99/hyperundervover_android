package com.hearopilot.app.domain.repository

import com.hearopilot.app.domain.assist.WebResult

/** DeepSeek's web search endpoint. Billed per call that returns results. */
interface WebSearchRepository {
    suspend fun search(query: String, question: String, apiKey: String, count: Int = 5): List<WebResult>
}
