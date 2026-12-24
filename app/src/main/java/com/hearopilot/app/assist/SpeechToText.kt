package com.hearopilot.app.assist

import com.hearopilot.app.data.cloud.CartesiaTranscriptionClient
import com.hearopilot.app.data.cloud.GroqTranscriptionClient
import com.hearopilot.app.data.cloud.OpenRouterTranscriptionClient
import com.hearopilot.app.domain.assist.FailoverTranscriber
import com.hearopilot.app.domain.assist.SttBackend
import com.hearopilot.app.domain.assist.SttException
import com.hearopilot.app.domain.assist.firstWorking
import com.hearopilot.app.domain.audio.WavEncoder
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Interview mode's transcription. Uses the desktop's settings (whisper-large-v3-turbo,
 * temperature 0, English) on Groq, or Cartesia when the user picked it. The other one is the
 * first backup and OpenRouter the last. The on-device model runs only when picked.
 */
@Singleton
class SpeechToText @Inject constructor(
    private val groq: GroqTranscriptionClient,
    private val cartesia: CartesiaTranscriptionClient,
    private val openRouter: OpenRouterTranscriptionClient,
    private val liveAssistRepository: LiveAssistRepository,
    private val recognizerProvider: Provider<OfflineRecognizer>
) {
    private val _usingBackup = MutableStateFlow(false)
    val usingBackup: StateFlow<Boolean> = _usingBackup.asStateFlow()

    private val failover = FailoverTranscriber(
        primary = {
            val settings = liveAssistRepository.getSettings().first()
            settings.cloudSpeechOrder.firstOrNull()?.let { backend(it, settings) }
        },
        backup = {
            val settings = liveAssistRepository.getSettings().first()
            firstWorking(
                settings.cloudSpeechOrder.drop(1).map { backend(it, settings) } +
                    listOfNotNull(openRouterBackend(settings))
            )
        },
        onBackupUsed = { _usingBackup.value = it }
    )

    private val recognizerLock = Mutex()
    private var recognizer: OfflineRecognizer? = null

    suspend fun transcribe(samples: FloatArray, urgent: Boolean): String {
        val settings = liveAssistRepository.getSettings().first()
        if (settings.transcriptionProvider == TranscriptionProvider.ON_DEVICE) return onDevice(samples)
        return failover.transcribe(WavEncoder.encodePcm16(samples, VoiceCapture.SAMPLE_RATE), urgent)
    }

    private fun backend(provider: TranscriptionProvider, settings: LiveAssistSettings): SttBackend {
        // With a backup, fail fast and let it answer. Without one, retry here.
        val alone = settings.cloudSpeechOrder.size == 1 && settings.openRouterApiKey.isBlank()
        val attempts = if (alone) SOLO_ATTEMPTS else 1
        if (provider == TranscriptionProvider.CARTESIA) {
            return SttBackend { wav -> cartesia.transcribe(wav, settings.cartesiaApiKey, LANGUAGE, attempts) }
        }
        val key = settings.groqApiKey.trim()
        return SttBackend { wav ->
            try {
                groq.transcribe(
                    wav = wav,
                    apiKey = key,
                    model = settings.groqModel,
                    language = LANGUAGE,
                    prompt = null,
                    maxAttempts = attempts
                )
            } catch (e: GroqTranscriptionClient.GroqException) {
                throw SttException(e.message ?: "Groq failed", e.retryable, e.retryAfterSeconds)
            }
        }
    }

    private fun openRouterBackend(settings: LiveAssistSettings): SttBackend? {
        val key = settings.openRouterApiKey.trim()
        if (key.isEmpty()) return null
        return SttBackend { wav -> openRouter.transcribe(wav, key, LANGUAGE) }
    }

    private suspend fun onDevice(samples: FloatArray): String = withContext(Dispatchers.Default) {
        recognizerLock.withLock {
            val engine = recognizer ?: recognizerProvider.get().also { recognizer = it }
            val stream = engine.createStream()
            try {
                stream.acceptWaveform(samples, VoiceCapture.SAMPLE_RATE)
                engine.decode(stream)
                engine.getResult(stream).text.trim()
            } finally {
                stream.release()
            }
        }
    }

    private companion object {
        const val LANGUAGE = "en"
        const val SOLO_ATTEMPTS = 3
    }
}
