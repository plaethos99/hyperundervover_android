package com.hearopilot.app.domain.usecase.cloud

import com.hearopilot.app.domain.assist.AssistMessage
import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.repository.CloudChatRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/** Progress of one chain run. */
sealed interface ChainEvent {
    /** A model started answering; earlier text (if any) should be discarded. */
    data class Source(val label: String) : ChainEvent

    /** More text. */
    data class Delta(val text: String) : ChainEvent
}

/**
 * Every cloud step failed before producing text, or one failed after text was shown.
 *
 * @property emittedAny True when text already reached the caller (no fallback should follow)
 */
class CloudChainException(message: String, val emittedAny: Boolean = false) : Exception(message)

/**
 * Runs the user's ordered cloud model chain (ported from Meetly's Live Assist).
 *
 * A step that fails or stays silent past [firstTokenTimeoutMillis] hands over to the next;
 * a step that fails after text was emitted ends the run, so callers never see two
 * different answers spliced together.
 */
class CloudChain(
    private val cloudChatRepository: CloudChatRepository,
    private val firstTokenTimeoutMillis: Long = DEFAULT_FIRST_TOKEN_TIMEOUT_MS
) {
    /**
     * Streams from the first step that answers. Fails with [CloudChainException] listing
     * each step's failure when none does (including when no step is runnable).
     */
    fun stream(
        settings: LiveAssistSettings,
        systemPrompt: String,
        stablePrefix: String,
        userPrompt: String,
        maxTokens: Int
    ): Flow<ChainEvent> = flow {
        val failures = mutableListOf<String>()
        for (step in settings.runnableCloudSteps()) {
            val failure = tryStep(step) {
                cloudChatRepository.streamChat(
                    provider = step.provider,
                    model = step.model,
                    apiKey = settings.apiKeyFor(step.provider),
                    systemPrompt = systemPrompt,
                    stablePrefix = stablePrefix,
                    userPrompt = userPrompt,
                    maxTokens = maxTokens
                )
            } ?: return@flow
            failures += "${step.label}: $failure"
        }
        throw CloudChainException(
            if (failures.isEmpty()) "No cloud model is configured" else failures.joinToString("\n")
        )
    }

    /** Same fallback rules, for a full conversation (history, images, chosen temperature). */
    fun streamMessages(
        settings: LiveAssistSettings,
        messages: List<AssistMessage>,
        temperature: Double,
        maxTokens: Int
    ): Flow<ChainEvent> = flow {
        val failures = mutableListOf<String>()
        for (step in settings.runnableCloudSteps()) {
            val failure = tryStep(step) {
                cloudChatRepository.streamMessages(
                    provider = step.provider,
                    model = step.model,
                    apiKey = settings.apiKeyFor(step.provider),
                    messages = messages,
                    temperature = temperature,
                    maxTokens = maxTokens
                )
            } ?: return@flow
            failures += "${step.label}: $failure"
        }
        throw CloudChainException(
            if (failures.isEmpty()) "No cloud model is configured" else failures.joinToString("\n")
        )
    }

    /** Streams one step. Returns null on success, or why it failed before any text. */
    private suspend fun FlowCollector<ChainEvent>.tryStep(
        step: CloudModelStep,
        request: () -> Flow<String>
    ): String? = coroutineScope {
        // Errors travel as values: a failing producer would otherwise cancel this scope
        // and skip the remaining fallbacks.
        val items = request()
            .map<String, Item> { Item.Token(it) }
            .catch { e -> emit(Item.Failure(e)) }
            .produceIn(this)

        try {
            emit(ChainEvent.Source(step.label))
            val first = withTimeoutOrNull(firstTokenTimeoutMillis) { items.receiveCatching() }
                ?: return@coroutineScope "no response within ${firstTokenTimeoutMillis / 1000}s"
            when (val item = first.getOrNull()) {
                null -> return@coroutineScope "empty response"
                is Item.Failure -> return@coroutineScope item.error.describe()
                is Item.Token -> emit(ChainEvent.Delta(item.text))
            }
            for (item in items) {
                when (item) {
                    is Item.Token -> emit(ChainEvent.Delta(item.text))
                    // Text is already out: falling back would splice in a different answer.
                    is Item.Failure -> throw CloudChainException(
                        "${step.label} stopped mid-reply: ${item.error.describe()}",
                        emittedAny = true
                    )
                }
            }
            null
        } finally {
            items.cancel()
        }
    }

    private sealed interface Item {
        data class Token(val text: String) : Item
        data class Failure(val error: Throwable) : Item
    }

    private fun Throwable.describe(): String {
        if (this is CancellationException) throw this
        return message ?: javaClass.simpleName
    }

    companion object {
        /** With reasoning off, a healthy cloud model starts answering within a couple of seconds. */
        const val DEFAULT_FIRST_TOKEN_TIMEOUT_MS = 8_000L
    }
}
