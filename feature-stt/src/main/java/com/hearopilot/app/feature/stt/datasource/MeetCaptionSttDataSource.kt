package com.hearopilot.app.feature.stt.datasource

import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.data.datasource.RecognitionResult
import com.hearopilot.app.data.datasource.SttDataSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transform

/**
 * Meet mode's words when the call is on this phone: Meet's own captions instead of the mic,
 * which Android silences during a call. No audio is recorded or uploaded on this path.
 */
class MeetCaptionSttDataSource : SttDataSource {

    private val running = MutableStateFlow(false)

    override suspend fun initialize(modelPath: String): Result<Unit> =
        if (MeetCaptions.serviceOn.value) Result.success(Unit)
        else Result.failure(IllegalStateException("Turn on Meet captions in Android settings first."))

    override fun startRecording(): Flow<RecognitionResult> {
        running.value = true
        val stop = running.transform<Boolean, String?> { if (!it) emit(null) }
        return merge(MeetCaptions.finishedLines().map<String, String?> { it }, stop)
            .takeWhile { it != null }
            .map { RecognitionResult(text = it!!, isComplete = true) }
    }

    override suspend fun stopRecording() {
        running.value = false
        running.first { !it }
    }

    override suspend fun releaseModel() = Unit
}
