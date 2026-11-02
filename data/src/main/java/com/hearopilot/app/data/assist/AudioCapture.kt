package com.hearopilot.app.data.assist

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Holds Android's permission to capture sound playing on this phone. Android asks the user for
 * it each session. The foreground service must be running before it can be used.
 */
object SystemAudio {
    private const val TAG = "SystemAudio"
    private const val WAIT_MILLIS = 5_000L
    private const val POLL_MILLIS = 50L

    private var consentCode = 0
    private var consentData: Intent? = null

    @Volatile private var projection: MediaProjection? = null

    val hasConsent: Boolean get() = consentData != null

    fun setConsent(resultCode: Int, data: Intent) {
        consentCode = resultCode
        consentData = data
    }

    /** Call from the foreground service after startForeground. */
    fun activate(context: Context) {
        val data = consentData ?: return
        try {
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            projection = manager.getMediaProjection(consentCode, data)?.also {
                it.registerCallback(object : MediaProjection.Callback() {}, Handler(Looper.getMainLooper()))
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Could not start capturing phone audio", e)
        }
    }

    fun release() {
        projection?.stop()
        projection = null
        consentData = null
    }

    /** The recording can start before the service does, so this waits briefly for it. */
    internal fun awaitProjection(): MediaProjection? {
        if (consentData == null) return null
        val deadline = System.currentTimeMillis() + WAIT_MILLIS
        while (projection == null && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MILLIS)
        return projection
    }
}

/** Creates the recorder for both modes, so they hear the same way. */
object AudioCapture {
    private const val TAG = "AudioCapture"

    /**
     * Phone audio when the user chose it. Otherwise the mic, with these rules from Android:
     * - Marked private, it takes priority over another app using the mic.
     * - During a call, an app with an accessibility service can still hear the mic, using
     *   VOICE_RECOGNITION and not marked private. Android says this needs the app on top.
     */
    @SuppressLint("MissingPermission") // Both modes request RECORD_AUDIO before recording
    fun create(sampleRate: Int, bufferBytes: Int): AudioRecord {
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val builder = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(bufferBytes)

        val projection = SystemAudio.awaitProjection()
        if (projection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            return builder.setAudioPlaybackCaptureConfig(config).build()
        }
        if (SystemAudio.hasConsent) Log.w(TAG, "Phone audio is not available, using the mic")

        val tested = MicProbe.savedSource
        val hasAccessibility = MeetCaptions.serviceOn.value
        builder.setAudioSource(
            tested ?: if (hasAccessibility) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setPrivacySensitive(tested == null && !hasAccessibility)
        }
        return builder.build()
    }
}

/**
 * Finds out on the user's own phone whether any way of opening the mic still hears sound during
 * a call. Phone makers can change Android's rules here, so this cannot be known in advance.
 *
 * It stops at the first source that hears anything. The last two are privacy-sensitive and may
 * take the mic from a voice chat, so they run last, and this only runs when the user asks.
 */
object MicProbe {
    private const val PREFS = "mic_probe"
    private const val KEY_SOURCE = "source"
    private const val NO_SOURCE = -1
    private const val SAMPLE_RATE = 16_000
    private const val LISTEN_MILLIS = 2_500L

    data class Source(val name: String, val id: Int)
    data class Result(val source: Source, val heard: Boolean)

    private val SOURCES = listOf(
        Source("Voice recognition", MediaRecorder.AudioSource.VOICE_RECOGNITION),
        Source("Mic", MediaRecorder.AudioSource.MIC),
        Source("Unprocessed", MediaRecorder.AudioSource.UNPROCESSED),
        Source("Voice performance", MediaRecorder.AudioSource.VOICE_PERFORMANCE),
        Source("Camcorder", MediaRecorder.AudioSource.CAMCORDER),
        Source("Voice call", MediaRecorder.AudioSource.VOICE_COMMUNICATION)
    )

    /** The source that worked in the last test, or null to use the normal rules. */
    @Volatile var savedSource: Int? = null
        private set

    fun load(context: Context) {
        savedSource = prefs(context).getInt(KEY_SOURCE, NO_SOURCE).takeIf { it != NO_SOURCE }
    }

    /** Tries each source until one hears sound, and saves it. Saves nothing if none does. */
    suspend fun run(context: Context, onProgress: (String) -> Unit): List<Result> = withContext(Dispatchers.IO) {
        val results = mutableListOf<Result>()
        for (source in SOURCES) {
            onProgress(source.name)
            val heard = listen(source.id)
            results += Result(source, heard)
            if (heard) break
        }
        savedSource = results.lastOrNull { it.heard }?.source?.id
        prefs(context).edit().putInt(KEY_SOURCE, savedSource ?: NO_SOURCE).apply()
        results
    }

    @SuppressLint("MissingPermission") // The screen checks RECORD_AUDIO before starting
    private fun listen(sourceId: Int): Boolean {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val recorder = try {
            AudioRecord(sourceId, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer * 4)
        } catch (e: RuntimeException) {
            return false
        }
        try {
            if (recorder.state != AudioRecord.STATE_INITIALIZED) return false
            recorder.startRecording()
            val buffer = ShortArray(SAMPLE_RATE / 10)
            val deadline = System.currentTimeMillis() + LISTEN_MILLIS
            while (System.currentTimeMillis() < deadline) {
                val read = recorder.read(buffer, 0, buffer.size)
                for (i in 0 until read) if (buffer[i].toInt() != 0) return true
            }
            return false
        } catch (e: RuntimeException) {
            return false
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
