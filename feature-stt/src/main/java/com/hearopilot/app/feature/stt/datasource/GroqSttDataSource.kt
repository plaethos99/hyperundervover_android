package com.hearopilot.app.feature.stt.datasource

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Process
import android.util.Log
import com.hearopilot.app.data.assist.AudioCapture
import com.hearopilot.app.data.assist.MicStatus
import com.hearopilot.app.data.cloud.CartesiaTranscriptionClient
import com.hearopilot.app.data.cloud.GroqTranscriptionClient
import com.hearopilot.app.data.datasource.RecognitionResult
import com.hearopilot.app.data.datasource.SttDataSource
import com.hearopilot.app.domain.assist.JunkFilter
import com.hearopilot.app.domain.assist.SttException
import com.hearopilot.app.domain.audio.SpeechBatcher
import com.hearopilot.app.domain.audio.WavEncoder
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.k2fsa.sherpa.onnx.Vad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Provider

/**
 * Cloud speech-to-text through Groq Whisper (ported from Meetly), or Cartesia when the user
 * picked it. Groq detects the language; Cartesia cannot, so it always hears English.
 *
 * The bundled Silero VAD cuts speech from the microphone; [SpeechBatcher] merges segments
 * into ~10 s uploads (Groq bills a 10 s minimum per request) and flushes after 3 s of
 * quiet. Uploads run one at a time so transcript order is preserved, each with the tail
 * of the previous text as Whisper's prompt so names stay consistent.
 *
 * No on-device speech model is needed on this path.
 */
class GroqSttDataSource(
    private val vadProvider: Provider<Vad>,
    private val client: GroqTranscriptionClient,
    private val cartesia: CartesiaTranscriptionClient,
    private val liveAssistRepository: LiveAssistRepository,
    /** Debug builds only: plays this 16 kHz mono WAV instead of the mic, so a test has known speech. */
    private val testInput: () -> java.io.File? = { null }
) : SttDataSource {

    companion object {
        private const val TAG = "GroqSttDataSource"
        private const val SAMPLE_RATE_HZ = 16_000
        private const val VAD_WINDOW_SIZE = 512
        private const val READ_CHUNK_SAMPLES = SAMPLE_RATE_HZ / 10 // 100 ms
        private const val BUFFER_SIZE_MULTIPLIER = 4
        /** Groq rejects clips under 0.01 s; anything under ~0.3 s is noise. */
        private const val MIN_UPLOAD_SAMPLES = (SAMPLE_RATE_HZ * 0.3).toInt()
        /** Whisper's prompt is capped at 224 tokens; a few sentences is enough. */
        private const val PROMPT_TAIL_CHARS = 400
        private const val CARTESIA_LANGUAGE = "en"
        private const val CARTESIA_ATTEMPTS = 3
        private const val WAV_HEADER_BYTES = 44L
        private const val TEST_CHUNK_MILLIS = 100L
    }

    @Volatile private var isRecording = false

    override suspend fun initialize(modelPath: String): Result<Unit> = runCatching {
        val settings = liveAssistRepository.getSettings().first()
        require(settings.cloudSpeechOrder.isNotEmpty()) { "No speech key is set. Add a Groq or Cartesia key in Settings → Cloud." }
        withContext(Dispatchers.IO) { vadProvider.get() }
        Unit
    }

    @SuppressLint("MissingPermission") // RECORD_AUDIO is requested by MainScreen before recording
    override fun startRecording(): Flow<RecognitionResult> = channelFlow {
        val settings = liveAssistRepository.getSettings().first()
        val vad = withContext(Dispatchers.IO) {
            vadProvider.get().also { v ->
                // Drain leftovers from a previous session before resetting the RNN state.
                while (!v.empty()) v.pop()
                v.reset()
            }
        }
        val service = settings.cloudSpeechOrder.first()
        isRecording = true
        val batcher = SpeechBatcher(sampleRate = SAMPLE_RATE_HZ)
        val uploads = Channel<FloatArray>(Channel.UNLIMITED)
        var previousText = ""

        val uploader = launch(Dispatchers.IO) {
            for (batch in uploads) {
                if (batch.size < MIN_UPLOAD_SAMPLES) continue
                val started = System.currentTimeMillis()
                try {
                    val wav = WavEncoder.encodePcm16(batch, SAMPLE_RATE_HZ)
                    val text = if (service == TranscriptionProvider.CARTESIA) {
                        cartesia.transcribe(wav, settings.cartesiaApiKey, CARTESIA_LANGUAGE, CARTESIA_ATTEMPTS)
                    } else client.transcribe(
                        wav = wav,
                        apiKey = settings.groqApiKey,
                        model = settings.groqModel,
                        language = null, // auto-detect, like the on-device multilingual model
                        prompt = previousText.takeLast(PROMPT_TAIL_CHARS).ifBlank { null }
                    )
                    Log.d(TAG, "Transcribed %.1fs of speech in %d ms".format(
                        batch.size / SAMPLE_RATE_HZ.toFloat(), System.currentTimeMillis() - started))
                    if (!JunkFilter.isJunk(text)) {
                        previousText = (previousText + " " + text).takeLast(PROMPT_TAIL_CHARS * 2)
                        send(RecognitionResult(text = text, isComplete = true))
                    }
                } catch (e: GroqTranscriptionClient.GroqException) {
                    // A bad key or request won't fix itself: stop with a visible error.
                    if (!e.retryable) throw e
                    Log.e(TAG, "Dropping ${batch.size / SAMPLE_RATE_HZ}s of speech after retries: ${e.message}")
                } catch (e: SttException) {
                    if (!e.retryable) throw e
                    Log.e(TAG, "Dropping ${batch.size / SAMPLE_RATE_HZ}s of speech after retries: ${e.message}")
                } catch (e: java.io.IOException) {
                    Log.e(TAG, "Dropping ${batch.size / SAMPLE_RATE_HZ}s of speech after retries: ${e.message}")
                }
            }
        }

        withContext(Dispatchers.IO) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE_HZ, channelConfig, audioFormat)
            val recorder = AudioCapture.create(SAMPLE_RATE_HZ, minBuffer * BUFFER_SIZE_MULTIPLIER)
            val stopWatching = MicStatus.watch(recorder)
            val testStream = testInput()?.inputStream()?.buffered()?.also { it.skip(WAV_HEADER_BYTES) }
            val testBytes = ByteArray(READ_CHUNK_SAMPLES * 2)
            val readBuffer = ShortArray(READ_CHUNK_SAMPLES)
            val window = FloatArray(VAD_WINDOW_SIZE)
            var windowFill = 0

            fun drainVad() {
                while (!vad.empty()) {
                    val segment = vad.front().samples
                    vad.pop()
                    batcher.add(segment, System.currentTimeMillis()).forEach { uploads.trySend(it) }
                }
            }

            try {
                recorder.startRecording()
                Log.i(TAG, "Recording started ($service)")
                while (isRecording && isActive) {
                    val read = if (testStream != null) {
                        readBuffer.fill(0)
                        val bytes = testStream.read(testBytes)
                        for (i in 0 until bytes / 2) {
                            readBuffer[i] = ((testBytes[2 * i + 1].toInt() shl 8) or (testBytes[2 * i].toInt() and 0xFF)).toShort()
                        }
                        Thread.sleep(TEST_CHUNK_MILLIS)
                        readBuffer.size
                    } else {
                        recorder.read(readBuffer, 0, readBuffer.size)
                    }
                    if (read <= 0) continue
                    MicStatus.onSamples(readBuffer, read)
                    for (i in 0 until read) {
                        window[windowFill++] = readBuffer[i] / 32768f
                        if (windowFill == VAD_WINDOW_SIZE) {
                            vad.acceptWaveform(window.copyOf())
                            windowFill = 0
                        }
                    }
                    drainVad()
                    // Don't cut someone off mid-sentence just because the batch went idle.
                    if (!vad.isSpeechDetected()) {
                        batcher.flushIfIdle(System.currentTimeMillis())?.let { uploads.trySend(it) }
                    }
                }
            } finally {
                isRecording = false
                testStream?.close()
                stopWatching()
                runCatching { recorder.stop() }
                recorder.release()
                // Speech still in progress when Stop was pressed.
                vad.flush()
                drainVad()
                batcher.flush()?.let { uploads.trySend(it) }
                uploads.close()
                Log.i(TAG, "Recording stopped")
            }
        }
        uploader.join()
    }

    override suspend fun stopRecording() {
        isRecording = false
    }

    override suspend fun releaseModel() {
        // Nothing to release: the VAD is a shared singleton and there is no speech model.
    }
}

/**
 * Picks the speech engine for each recording screen: Meet's captions when chosen, the cloud
 * (Groq or Cartesia) when selected and a key is set, otherwise the on-device Parakeet model when downloaded, otherwise whichever of
 * the two is usable.
 */
class RoutingSttDataSource(
    private val onDevice: SttDataSource,
    private val cloud: SttDataSource,
    private val captions: SttDataSource,
    private val liveAssistRepository: LiveAssistRepository,
    private val isOnDeviceModelDownloaded: () -> Boolean,
    private val useCaptions: suspend () -> Boolean
) : SttDataSource {

    @Volatile private var active: SttDataSource? = null

    override suspend fun initialize(modelPath: String): Result<Unit> {
        if (useCaptions()) {
            active = captions
            return captions.initialize(modelPath)
        }
        val settings = liveAssistRepository.getSettings().first()
        val hasLocal = isOnDeviceModelDownloaded()
        val chosen = when {
            settings.useCloudTranscription -> cloud
            hasLocal -> onDevice
            settings.cloudSpeechOrder.isNotEmpty() -> cloud
            else -> return Result.failure(
                IllegalStateException("No speech engine: add a Groq or Cartesia API key, or download the on-device speech model in Settings.")
            )
        }
        active = chosen
        Log.i("RoutingSttDataSource", "Speech engine: ${if (chosen === cloud) "cloud" else "on-device"}")
        return chosen.initialize(modelPath)
    }

    override fun startRecording(): Flow<RecognitionResult> =
        active?.startRecording() ?: flow { throw IllegalStateException("Speech engine is not initialized") }

    override suspend fun stopRecording() {
        active?.stopRecording()
    }

    override suspend fun releaseModel() {
        onDevice.releaseModel()
    }
}
