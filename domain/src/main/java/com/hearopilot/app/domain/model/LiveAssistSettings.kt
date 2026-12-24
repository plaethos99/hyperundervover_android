package com.hearopilot.app.domain.model

/** OpenAI-compatible cloud backends used for answers and insights. */
enum class CloudProvider(val label: String) {
    OPENROUTER("OpenRouter"),
    DEEPSEEK("DeepSeek")
}

/** Where speech is transcribed. */
enum class TranscriptionProvider {
    /** Groq-hosted Whisper; audio leaves the phone. */
    GROQ,

    /** Cartesia ink-whisper; audio leaves the phone. English only here. */
    CARTESIA,

    /** Parakeet via Sherpa-ONNX; needs the ~670 MB model download. */
    ON_DEVICE
}

/**
 * One cloud model in the answer chain. Steps are tried in order; the next one runs
 * only if the previous fails, times out or has no API key.
 */
data class CloudModelStep(
    val provider: CloudProvider,
    val model: String,
    val enabled: Boolean = true
) {
    /** Display name for status messages, e.g. "claude-haiku-5.5 (OpenRouter)". */
    val label: String
        get() = "${model.substringAfterLast('/')} (${provider.label})"
}

/**
 * Cloud configuration shared by transcription, AI insights and Live Assist.
 *
 * Cloud is the default (Groq Whisper for speech, DeepSeek Flash for AI),
 * using the user's own API keys. On-device models are optional: they are used when the
 * user picks them, when no key is set, or as the fallback when every cloud step fails.
 *
 * @property cloudEnabled Whether AI features may send the transcript to cloud models
 * @property chain Cloud models tried in order before the on-device model
 * @property openRouterApiKey User's OpenRouter key; empty skips OpenRouter steps
 * @property deepSeekApiKey User's DeepSeek key; empty skips DeepSeek steps
 * @property localFallback Whether the on-device model answers when no cloud model does
 * @property nameAlertSound Whether a name mention plays a sound and vibrates
 * @property transcriptionProvider Preferred speech-to-text engine
 * @property groqApiKey User's Groq key for cloud transcription
 * @property cartesiaApiKey User's Cartesia key for cloud transcription
 * @property groqModel Groq Whisper model id
 */
data class LiveAssistSettings(
    val cloudEnabled: Boolean = true,
    val chain: List<CloudModelStep> = DEFAULT_CHAIN,
    val openRouterApiKey: String = "",
    val deepSeekApiKey: String = "",
    val localFallback: Boolean = true,
    val nameAlertSound: Boolean = true,
    val transcriptionProvider: TranscriptionProvider = TranscriptionProvider.GROQ,
    val groqApiKey: String = "",
    val cartesiaApiKey: String = "",
    val groqModel: String = DEFAULT_GROQ_MODEL
) {
    fun apiKeyFor(provider: CloudProvider): String = when (provider) {
        CloudProvider.OPENROUTER -> openRouterApiKey
        CloudProvider.DEEPSEEK -> deepSeekApiKey
    }.trim()

    /** Cloud steps that can actually run: cloud mode on, step enabled, key present. */
    fun runnableCloudSteps(): List<CloudModelStep> =
        if (!cloudEnabled) emptyList()
        else chain.filter { it.enabled && it.model.isNotBlank() && apiKeyFor(it.provider).isNotEmpty() }

    /** True when AI features can run in the cloud without any downloaded model. */
    val isCloudAiReady: Boolean
        get() = runnableCloudSteps().isNotEmpty()

    /** The cloud speech services that have a key, the user's choice first. */
    val cloudSpeechOrder: List<TranscriptionProvider>
        get() {
            val order = if (transcriptionProvider == TranscriptionProvider.CARTESIA) {
                listOf(TranscriptionProvider.CARTESIA, TranscriptionProvider.GROQ)
            } else {
                listOf(TranscriptionProvider.GROQ, TranscriptionProvider.CARTESIA)
            }
            return order.filter {
                (if (it == TranscriptionProvider.GROQ) groqApiKey else cartesiaApiKey).isNotBlank()
            }
        }

    /** True when speech should go to the cloud: selected and a key is set. */
    val useCloudTranscription: Boolean
        get() = transcriptionProvider != TranscriptionProvider.ON_DEVICE && cloudSpeechOrder.isNotEmpty()

    companion object {
        const val DEFAULT_HAIKU_MODEL = "anthropic/claude-haiku-5.5"
        const val DEFAULT_LUNA_MODEL = "openai/gpt-6-luna"
        const val DEFAULT_DEEPSEEK_MODEL = "deepseek-flash"

        val GROQ_MODELS = listOf("whisper-large-v3-turbo", "whisper-large-v3")
        const val DEFAULT_GROQ_MODEL = "whisper-large-v3-turbo"

        val DEFAULT_CHAIN = listOf(
            CloudModelStep(CloudProvider.DEEPSEEK, DEFAULT_DEEPSEEK_MODEL),
            CloudModelStep(CloudProvider.OPENROUTER, DEFAULT_HAIKU_MODEL),
            CloudModelStep(CloudProvider.OPENROUTER, DEFAULT_LUNA_MODEL)
        )
    }
}
