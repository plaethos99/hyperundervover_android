package com.hearopilot.app.data.repository

import android.util.Log
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import com.hearopilot.app.domain.usecase.cloud.CloudChain
import com.hearopilot.app.domain.usecase.cloud.CloudChainException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion

/**
 * Routes AI insight generation to the user's cloud chain (Claude Haiku via OpenRouter by
 * default) and falls back to the on-device model.
 *
 * All existing insight use cases (periodic, final, batch, history, translation) call
 * [generateInsight] unchanged. While cloud AI is ready, the ~1 GB local model is never
 * loaded for insights: [reloadModel] and [initialize] only register the model path, so
 * the local model loads only when a fallback actually needs it.
 *
 * Everything else (memory checks, sampler config, cleanup, Live Assist's local
 * [generateReply]) is delegated to [local].
 */
class CloudFirstLlmRepository(
    private val local: LlmRepository,
    private val cloudChain: CloudChain,
    private val liveAssistRepository: LiveAssistRepository
) : LlmRepository by local {

    companion object {
        private const val TAG = "CloudFirstLlmRepository"
    }

    @Volatile private var cloudGenerating = false
    @Volatile private var lastSystemPrompt: String? = null

    override val isGenerating: Boolean
        get() = cloudGenerating || local.isGenerating

    override fun beginInference() {
        cloudGenerating = true
    }

    override fun endInference() {
        cloudGenerating = false
        local.endInference()
    }

    private suspend fun cloudReady(): Boolean = liveAssistRepository.getSettings().first().isCloudAiReady

    override suspend fun initialize(modelPath: String, systemPrompt: String?, loadImmediately: Boolean): Result<Unit> {
        lastSystemPrompt = systemPrompt
        // With cloud AI ready, only register the path so a fallback can load it later.
        return local.initialize(modelPath, systemPrompt, loadImmediately && !cloudReady())
    }

    override suspend fun reloadModel(): Result<Unit> =
        if (cloudReady()) Result.success(Unit) else local.reloadModel()

    override suspend fun updateSystemPrompt(systemPrompt: String): Result<Unit> {
        lastSystemPrompt = systemPrompt
        return local.updateSystemPrompt(systemPrompt)
    }

    override fun generateInsight(text: String, systemPrompt: String?, maxTokens: Int): Flow<String> = flow {
        if (systemPrompt != null) lastSystemPrompt = systemPrompt
        val settings = liveAssistRepository.getSettings().first()

        if (settings.isCloudAiReady) {
            try {
                cloudChain.stream(
                    settings = settings,
                    systemPrompt = lastSystemPrompt.orEmpty(),
                    stablePrefix = "",
                    // Same framing the on-device prompts expect.
                    userPrompt = "Transcription: \"$text\"",
                    maxTokens = maxTokens
                ).collect { event -> if (event is ChainEvent.Delta) emit(event.text) }
                return@flow
            } catch (e: CloudChainException) {
                if (e.emittedAny || !settings.localFallback) throw e
                Log.w(TAG, "Cloud insight failed, falling back to on-device model: ${e.message}")
            }
        }

        if (!local.isModelLoaded) {
            if (local.isMemoryConstrained()) {
                throw IllegalStateException("On-device model not loaded and memory is too low to load it")
            }
            local.reloadModel().getOrThrow()
        }
        emitAll(local.generateInsight(text, systemPrompt, maxTokens))
    }.onCompletion { cloudGenerating = false }
}
