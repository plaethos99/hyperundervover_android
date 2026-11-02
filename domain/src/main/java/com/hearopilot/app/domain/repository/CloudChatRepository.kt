package com.hearopilot.app.domain.repository

import com.hearopilot.app.domain.assist.AssistMessage
import com.hearopilot.app.domain.model.CloudProvider
import kotlinx.coroutines.flow.Flow

/**
 * Streaming chat completions against OpenAI-compatible cloud backends.
 *
 * Only used when the user has turned on cloud mode in Live Assist settings.
 */
interface CloudChatRepository {
    /**
     * Streams the visible answer text of one chat completion.
     *
     * The flow fails with an exception on HTTP or network errors. It does not enforce a
     * first-token timeout; callers decide how long to wait before moving on.
     *
     * @param systemPrompt Instructions plus the meeting brief
     * @param stablePrefix Leading part of [userPrompt] that stays the same between presses
     *   (the transcript), marked as cacheable for backends that need explicit breakpoints
     * @param userPrompt Full user message
     */
    fun streamChat(
        provider: CloudProvider,
        model: String,
        apiKey: String,
        systemPrompt: String,
        stablePrefix: String,
        userPrompt: String,
        maxTokens: Int
    ): Flow<String>

    /**
     * Same, for a full conversation: history, images and a chosen temperature. Used by
     * interview answers, chat and screenshots.
     */
    fun streamMessages(
        provider: CloudProvider,
        model: String,
        apiKey: String,
        messages: List<AssistMessage>,
        temperature: Double,
        maxTokens: Int
    ): Flow<String>
}
