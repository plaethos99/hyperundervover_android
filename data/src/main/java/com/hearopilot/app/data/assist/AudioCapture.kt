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

        val hasAccessibility = MeetCaptions.serviceOn.value
        builder.setAudioSource(
            if (hasAccessibility) MediaRecorder.AudioSource.VOICE_RECOGNITION else MediaRecorder.AudioSource.MIC
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) builder.setPrivacySensitive(!hasAccessibility)
        return builder.build()
    }
}
