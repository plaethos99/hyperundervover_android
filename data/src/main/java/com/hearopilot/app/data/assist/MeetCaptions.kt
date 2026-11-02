package com.hearopilot.app.data.assist

import com.hearopilot.app.domain.assist.CaptionLines
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow

/**
 * Hands Meet's captions from the accessibility service to whichever mode is listening.
 * An object because Android creates the service, not the app's dependency graph.
 */
object MeetCaptions {
    private const val POLL_MILLIS = 300L

    private val lines = CaptionLines()
    private val _serviceOn = MutableStateFlow(false)
    private val _seenAt = MutableStateFlow(0L)

    /** True while the user has the accessibility service switched on. */
    val serviceOn: StateFlow<Boolean> = _serviceOn.asStateFlow()

    /** When captions were last read, so the screen can say if none are arriving. */
    val seenAt: StateFlow<Long> = _seenAt.asStateFlow()

    fun setServiceOn(on: Boolean) {
        _serviceOn.value = on
    }

    fun onCaption(text: String) {
        synchronized(lines) { lines.onCaption(text) }
        _seenAt.value = System.currentTimeMillis()
    }

    /** Finished lines, for as long as this is collected. */
    fun finishedLines(): Flow<String> = flow {
        while (true) {
            delay(POLL_MILLIS)
            synchronized(lines) { lines.poll() }?.let { emit(it) }
        }
    }
}
