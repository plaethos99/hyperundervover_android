package com.hearopilot.app.assist

import android.content.Context
import com.hearopilot.app.data.assist.AssistDao
import com.hearopilot.app.data.assist.AssistStore
import com.hearopilot.app.data.assist.HearingSource
import com.hearopilot.app.data.assist.InterviewEntryEntity
import com.hearopilot.app.data.assist.InterviewSessionEntity
import com.hearopilot.app.data.assist.MeetCaptions
import com.hearopilot.app.domain.assist.AssistResponder
import com.hearopilot.app.domain.assist.InterviewEngine
import com.hearopilot.app.domain.assist.InterviewState
import com.hearopilot.app.domain.assist.TranscriptEntry
import com.hearopilot.app.domain.assist.VoiceMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the running interview session, so it survives the screen closing or the phone locking.
 * The screen, the notification and the headset button all call the same methods.
 */
@Singleton
class InterviewController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val responder: AssistResponder,
    private val speech: SpeechToText,
    private val dao: AssistDao,
    private val store: AssistStore
) {
    private var scope: CoroutineScope? = null
    private var engine: InterviewEngine? = null
    private var capture: VoiceCapture? = null

    private val _state = MutableStateFlow(InterviewState())
    val state: StateFlow<InterviewState> = _state.asStateFlow()

    private val _sessionId = MutableStateFlow<String?>(null)

    /** The running session, or null when none is running. */
    val sessionId: StateFlow<String?> = _sessionId.asStateFlow()

    private val _source = MutableStateFlow(HearingSource.MIC)
    val source: StateFlow<HearingSource> = _source.asStateFlow()

    val isRunning: Boolean get() = _sessionId.value != null

    private val _heardCount = MutableStateFlow(0)

    /** Speech phrases detected this session, before transcription. */
    val heardCount: StateFlow<Int> = _heardCount.asStateFlow()

    suspend fun start() {
        if (isRunning) return
        _heardCount.value = 0
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val title = "Interview " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM, HH:mm"))
        dao.insertSession(InterviewSessionEntity(id = id, title = title, startedAt = now))

        val hearing = store.hearingSource.first()
        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val voice = if (hearing != HearingSource.MEET_CAPTIONS) {
            VoiceCapture(context) {
                _heardCount.value++
                engine?.onUtterance(it)
            }
        } else {
            null
        }
        val created = InterviewEngine(
            scope = sessionScope,
            transcribe = { samples, urgent -> speech.transcribe(samples, urgent) },
            answers = responder,
            flushAudio = { voice?.flush().orEmpty() },
            record = { save(id, it) }
        )
        created.setVoiceMode(store.voiceMode.first())

        scope = sessionScope
        engine = created
        capture = voice
        _source.value = hearing
        _sessionId.value = id

        sessionScope.launch { created.state.collect { _state.value = it } }
        if (voice != null) {
            voice.start(sessionScope)
        } else {
            sessionScope.launch { MeetCaptions.finishedLines().collect { created.onHeardText(it) } }
        }
    }

    fun tapAnswer() {
        engine?.tapAnswer()
    }

    fun tapDone() {
        engine?.tapDone()
    }

    fun setVoiceMode(mode: VoiceMode) {
        engine?.setVoiceMode(mode)
        scope?.launch { store.saveVoiceMode(mode) }
    }

    fun setMuted(muted: Boolean) {
        engine?.setMuted(muted)
    }

    fun askTyped(text: String) {
        engine?.askTyped(text)
    }

    fun askImage(image: StoredImage, instruction: String, fromCamera: Boolean) {
        val running = engine ?: return
        scope?.launch { running.askImage(image.readBase64(), image.mime, instruction, fromCamera) }
    }

    /** Ends the session and returns its id. */
    suspend fun end(): String? {
        val id = _sessionId.value ?: return null
        engine?.end()
        capture?.stop()
        dao.endSession(id, System.currentTimeMillis())
        scope?.cancel()
        scope = null
        engine = null
        capture = null
        _sessionId.value = null
        _state.value = InterviewState()
        return id
    }

    private suspend fun save(sessionId: String, entry: TranscriptEntry) {
        dao.insertEntry(
            InterviewEntryEntity(
                sessionId = sessionId,
                kind = entry.kind.name,
                text = entry.text,
                atMillis = entry.atMillis,
                fromImage = entry.fromImage
            )
        )
    }
}
