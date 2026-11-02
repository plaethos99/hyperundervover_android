package com.hearopilot.app.assist

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.util.Log
import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.data.assist.MicStatus
import com.hearopilot.app.domain.assist.EnergySegmenter
import com.hearopilot.app.ui.BuildConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Reads the mic and cuts it into utterances for Interview mode. Silero finds speech, with the
 * desktop's 800 ms pause rule; if it cannot load, the desktop's loudness check takes over.
 *
 * Debug builds read a file called mic_input.wav (16 kHz mono PCM) from the app's external files
 * folder instead of the mic when it exists, so a test can play a known question.
 */
class VoiceCapture(
    private val context: Context,
    private val onUtterance: (FloatArray) -> Unit
) {
    private interface Segmenter {
        fun accept(frame: ShortArray): List<FloatArray>
        fun flush(): List<FloatArray>
        fun release() {}
    }

    private class SileroSegmenter(context: Context) : Segmenter {
        private val vad = Vad(
            context.assets,
            VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = "silero_vad.onnx",
                    threshold = 0.5f,
                    minSilenceDuration = EnergySegmenter.END_SILENCE_MILLIS / 1000f,
                    minSpeechDuration = 0.25f,
                    windowSize = WINDOW,
                    maxSpeechDuration = EnergySegmenter.MAX_MILLIS / 1000f
                ),
                sampleRate = SAMPLE_RATE,
                numThreads = 1
            )
        )
        private val window = FloatArray(WINDOW)
        private var filled = 0

        override fun accept(frame: ShortArray): List<FloatArray> {
            for (sample in frame) {
                window[filled++] = sample / 32768f
                if (filled == WINDOW) {
                    vad.acceptWaveform(window.copyOf())
                    filled = 0
                }
            }
            return drain()
        }

        override fun flush(): List<FloatArray> {
            vad.flush()
            val out = drain().filter { it.size >= SAMPLE_RATE * EnergySegmenter.MIN_FLUSH_MILLIS / 1000 }
            vad.reset()
            filled = 0
            return out
        }

        override fun release() = vad.release()

        private fun drain(): List<FloatArray> {
            if (vad.empty()) return emptyList()
            val out = mutableListOf<FloatArray>()
            while (!vad.empty()) {
                out += vad.front().samples
                vad.pop()
            }
            return out
        }

        private companion object {
            const val WINDOW = 512
        }
    }

    private class EnergyAdapter : Segmenter {
        private val segmenter = EnergySegmenter(SAMPLE_RATE)
        override fun accept(frame: ShortArray) = listOfNotNull(segmenter.accept(frame))
        override fun flush() = listOfNotNull(segmenter.flush())
    }

    private val lock = ReentrantLock()
    private var segmenter: Segmenter? = null
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        job = scope.launch(Dispatchers.IO) {
            val active = createSegmenter()
            lock.withLock { segmenter = active }
            val testFile = testInputFile()
            try {
                if (testFile != null) readFile(testFile) else readMic()
            } finally {
                lock.withLock {
                    segmenter?.release()
                    segmenter = null
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    /** Closes the utterance in progress and returns it. */
    suspend fun flush(): List<FloatArray> = withContext(Dispatchers.IO) {
        lock.withLock { segmenter?.flush().orEmpty() }
    }

    private fun createSegmenter(): Segmenter = try {
        SileroSegmenter(context)
    } catch (e: Throwable) {
        // UnsatisfiedLinkError is not an Exception
        Log.w(TAG, "Silero is not available, using the loudness check: ${e.message}")
        EnergyAdapter()
    }

    @SuppressLint("MissingPermission") // InterviewActivity requests RECORD_AUDIO before starting
    private suspend fun readMic() = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        // MIC gives raw PCM. VOICE_RECOGNITION adds noise reduction that hurts on some phones,
        // but it is the source Android may still allow an accessibility service during a call.
        val source = if (MeetCaptions.serviceOn.value) MediaRecorder.AudioSource.VOICE_RECOGNITION
        else MediaRecorder.AudioSource.MIC
        val recorder = AudioRecord(
            source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 4
        )
        val stopWatching = MicStatus.watch(recorder)
        val frame = ShortArray(FRAME_SAMPLES)
        try {
            recorder.startRecording()
            while (isActive) {
                val read = recorder.read(frame, 0, frame.size)
                if (read > 0) deliver(if (read == frame.size) frame else frame.copyOf(read))
            }
        } finally {
            stopWatching()
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    /** Plays the debug test file in real time, then silence so the last utterance can end. */
    private suspend fun readFile(file: File) {
        val frameMillis = FRAME_SAMPLES * 1000L / SAMPLE_RATE
        RandomAccessFile(file, "r").use { input ->
            input.seek(WAV_HEADER_BYTES)
            val bytes = ByteArray(FRAME_SAMPLES * 2)
            val frame = ShortArray(FRAME_SAMPLES)
            while (coroutineIsActive()) {
                val read = input.read(bytes)
                frame.fill(0)
                if (read > 0) {
                    for (i in 0 until read / 2) {
                        frame[i] = ((bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xFF)).toShort()
                    }
                }
                deliver(frame)
                delay(frameMillis)
            }
        }
    }

    private suspend fun coroutineIsActive(): Boolean =
        kotlin.coroutines.coroutineContext[Job]?.isActive == true

    private fun deliver(frame: ShortArray) {
        val finished = lock.withLock { segmenter?.accept(frame).orEmpty() }
        finished.forEach(onUtterance)
    }

    private fun testInputFile(): File? {
        if (!BuildConfig.DEBUG) return null
        return File(context.getExternalFilesDir(null), "mic_input.wav").takeIf { it.exists() }
    }

    companion object {
        private const val TAG = "VoiceCapture"
        const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 1_600 // 100 ms
        private const val WAV_HEADER_BYTES = 44L
    }
}
