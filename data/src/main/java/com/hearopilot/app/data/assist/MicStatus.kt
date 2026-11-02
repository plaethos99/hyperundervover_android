package com.hearopilot.app.data.assist

import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

/**
 * Tells the screens what the app is really hearing. While a call runs on the same phone, Android
 * keeps the recording going but fills it with silence, and it may not report that if it was
 * already silenced when recording started. So this also watches for samples that are exactly
 * zero, which a working mic does not produce.
 */
object MicStatus {
    private const val ZERO_SAMPLES_LIMIT = 32_000 // 2 s at 16 kHz

    private val _silenced = MutableStateFlow(false)
    val silenced: StateFlow<Boolean> = _silenced.asStateFlow()

    private val _level = MutableStateFlow(0)

    /** The loudest sample in the latest audio, 0 to 32767. */
    val level: StateFlow<Int> = _level.asStateFlow()

    private var zeroSamples = 0

    /** Starts watching [recorder]. Call the returned function when recording stops. */
    fun watch(recorder: AudioRecord): () -> Unit {
        zeroSamples = 0
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return { reset() }
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                if (recorder.activeRecordingConfiguration?.isClientSilenced == true) _silenced.value = true
            }
        }
        val handler = Handler(Looper.getMainLooper())
        recorder.registerAudioRecordingCallback({ handler.post(it) }, callback)
        return {
            recorder.unregisterAudioRecordingCallback(callback)
            reset()
        }
    }

    /** Call with each block of audio read. */
    fun onSamples(samples: ShortArray, count: Int) {
        var peak = 0
        for (i in 0 until count) {
            val value = abs(samples[i].toInt())
            if (value > peak) peak = value
        }
        _level.value = peak
        if (peak == 0) {
            zeroSamples += count
            if (zeroSamples >= ZERO_SAMPLES_LIMIT) _silenced.value = true
        } else {
            zeroSamples = 0
            _silenced.value = false
        }
    }

    private fun reset() {
        zeroSamples = 0
        _level.value = 0
        _silenced.value = false
    }
}
