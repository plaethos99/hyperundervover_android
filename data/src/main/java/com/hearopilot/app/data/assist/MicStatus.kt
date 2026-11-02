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

/**
 * Tells the screens when Android has silenced this app's mic. That happens while a call runs
 * on the same phone: the recording keeps going but contains only silence.
 */
object MicStatus {
    private val _silenced = MutableStateFlow(false)
    val silenced: StateFlow<Boolean> = _silenced.asStateFlow()

    /** Starts watching [recorder]. Call the returned function when recording stops. */
    fun watch(recorder: AudioRecord): () -> Unit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return {}
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                _silenced.value = recorder.activeRecordingConfiguration?.isClientSilenced == true
            }
        }
        val handler = Handler(Looper.getMainLooper())
        recorder.registerAudioRecordingCallback({ handler.post(it) }, callback)
        return {
            recorder.unregisterAudioRecordingCallback(callback)
            _silenced.value = false
        }
    }
}
