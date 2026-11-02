package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import com.hearopilot.app.domain.usecase.cloud.CloudChain
import com.hearopilot.app.domain.usecase.cloud.CloudChainException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow

/** Progress of one Answer press. */
sealed interface LiveReplyEvent {
    /** A model started answering; earlier text (if any) should be discarded. */
    data class Source(val label: String) : LiveReplyEvent

    /** More reply text. */
    data class Delta(val text: String) : LiveReplyEvent
}

/** No model could produce a reply; [message] says why, per model tried. */
class LiveReplyException(message: String) : Exception(message)

/**
 * The Answer button: drafts what the user can say right now, from the transcript and
 * their meeting brief.
 *
 * Tries the user's cloud chain (see [CloudChain]); the on-device model is the last fallback.
 */
class GenerateLiveReplyUseCase(
    cloudChatRepository: CloudChatRepository,
    private val llmRepository: LlmRepository,
    firstTokenTimeoutMillis: Long = DEFAULT_FIRST_TOKEN_TIMEOUT_MS
) {
    private val cloudChain = CloudChain(cloudChatRepository, firstTokenTimeoutMillis)

    operator fun invoke(
        brief: MeetingBrief,
        settings: LiveAssistSettings,
        meetingName: String?,
        segments: List<TranscriptionSegment>,
        startMillis: Long,
        previous: List<LiveAssistReply>
    ): Flow<LiveReplyEvent> = flow {
        val failures = mutableListOf<String>()

        if (settings.runnableCloudSteps().isNotEmpty()) {
            val prompt = LiveAssistPromptBuilder.buildCloud(brief, meetingName, segments, startMillis, previous)
            try {
                cloudChain.stream(settings, prompt.system, prompt.stablePrefix, prompt.user, CLOUD_MAX_TOKENS)
                    .collect { event ->
                        emit(
                            when (event) {
                                is ChainEvent.Source -> LiveReplyEvent.Source(event.label)
                                is ChainEvent.Delta -> LiveReplyEvent.Delta(event.text)
                            }
                        )
                    }
                return@flow
            } catch (e: CloudChainException) {
                if (e.emittedAny) throw LiveReplyException(e.message ?: "Reply failed")
                failures += e.message.orEmpty()
            }
        }

        if (settings.localFallback) {
            val failure = tryLocal(brief, segments, startMillis) ?: return@flow
            failures += "On-device model: $failure"
        }

        throw LiveReplyException(
            if (failures.isEmpty()) "No model is available. Add an OpenRouter key or download the on-device model."
            else failures.joinToString("\n")
        )
    }

    /** Runs the on-device model. Returns null on success, or why it could not run. */
    private suspend fun FlowCollector<LiveReplyEvent>.tryLocal(
        brief: MeetingBrief,
        segments: List<TranscriptionSegment>,
        startMillis: Long
    ): String? {
        if (!llmRepository.isModelLoaded) {
            // Loading ~1 GB of weights next to the running speech model can OOM a
            // RAM-constrained phone mid-meeting; only load when there is headroom.
            if (llmRepository.isMemoryConstrained()) return "not loaded, and memory is too low to load it now"
            llmRepository.reloadModel().exceptionOrNull()?.let { e ->
                return "not available (${e.message ?: "load failed"}). Download it in Settings or check that AI insights are on."
            }
        }

        val prompt = LiveAssistPromptBuilder.buildLocal(brief, segments, startMillis)
        emit(LiveReplyEvent.Source(LOCAL_LABEL))
        llmRepository.beginInference()
        try {
            llmRepository.generateReply(prompt.user, prompt.system, LOCAL_MAX_TOKENS)
                .collect { emit(LiveReplyEvent.Delta(it)) }
        } finally {
            llmRepository.endInference()
        }
        return null
    }

    companion object {
        const val DEFAULT_FIRST_TOKEN_TIMEOUT_MS = CloudChain.DEFAULT_FIRST_TOKEN_TIMEOUT_MS
        const val CLOUD_MAX_TOKENS = 600
        const val LOCAL_MAX_TOKENS = 300
        const val LOCAL_LABEL = "On-device model"
    }
}
