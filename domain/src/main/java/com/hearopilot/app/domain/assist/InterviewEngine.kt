package com.hearopilot.app.domain.assist

import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Auto answers when you stop talking. Manual waits for the Answer button. */
enum class VoiceMode { AUTO, MANUAL }

/** Question: what is heard is a question. Answer: it is your own spoken reply. */
enum class InteractionMode { QUESTION, ANSWER }

data class InterviewTurn(
    val id: Long,
    val question: String,
    val answer: String = "",
    val isStreaming: Boolean = true,
    val modelLabel: String? = null,
    val error: String? = null,
    val myAnswer: String? = null,
    val fromImage: Boolean = false
)

data class InterviewState(
    val voiceMode: VoiceMode = VoiceMode.AUTO,
    val interaction: InteractionMode = InteractionMode.QUESTION,
    val muted: Boolean = false,
    val turns: List<InterviewTurn> = emptyList(),
    val pendingUtterances: Int = 0,
    val notice: String? = null
)

/**
 * The live interview flow, ported from the desktop's AutoVoiceHelper and main.js. Pure Kotlin:
 * the audio, transcription, models and storage are passed in.
 *
 * - Auto: each finished utterance is transcribed and answered.
 * - Manual: each finished utterance is transcribed and kept. Answer joins them and answers.
 * - Pressing Answer also switches to Answer mode, where what is heard is stored as your
 *   own reply and never gets a model response. Done goes back to Question mode.
 *
 * Speech arriving while an answer streams is not lost: it waits and is answered next.
 *
 * Words can come from the mic ([onUtterance]) or as ready text from Meet's captions ([onHeardText]).
 *
 * @param flushAudio Closes the utterance in progress and returns it, so a button press
 *   mid-sentence keeps the words already spoken
 */
class InterviewEngine(
    private val scope: CoroutineScope,
    private val transcribe: suspend (samples: FloatArray, urgent: Boolean) -> String,
    private val answers: InterviewAnswers,
    private val flushAudio: suspend () -> List<FloatArray>,
    private val record: suspend (TranscriptEntry) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sampleRate: Int = 16_000
) {
    private val _state = MutableStateFlow(InterviewState())
    val state: StateFlow<InterviewState> = _state.asStateFlow()

    private val listLock = Any()
    private val pendingQuestions = ArrayDeque<Deferred<String?>>()
    private val pendingReply = ArrayDeque<Deferred<String?>>()
    private val answerMutex = Mutex()
    private var nextTurnId = 1L
    private var ended = false

    val isEnded: Boolean get() = ended

    /** A finished utterance from the voice detector. */
    fun onUtterance(samples: FloatArray) {
        val current = _state.value
        if (ended || current.muted) return
        if (current.interaction == InteractionMode.ANSWER) {
            addReply(scope.async { transcribeSafely(samples, urgent = false) })
            return
        }
        if (samples.size < sampleRate * MIN_SPEECH_MILLIS / 1000) return
        addQuestion(scope.async { transcribeSafely(samples, urgent = false) })
        if (current.voiceMode == VoiceMode.AUTO) answerWhenFree()
    }

    /** A finished line that is already text, from Meet's captions. */
    fun onHeardText(text: String) {
        val current = _state.value
        if (ended || current.muted || text.isBlank()) return
        if (current.interaction == InteractionMode.ANSWER) {
            addReply(CompletableDeferred(text))
            return
        }
        addQuestion(CompletableDeferred(text))
        if (current.voiceMode == VoiceMode.AUTO) answerWhenFree()
    }

    /** The Answer button: answer what was heard, then record the user's own reply. */
    fun tapAnswer() {
        if (ended) return
        if (_state.value.interaction == InteractionMode.ANSWER) return
        _state.update { it.copy(interaction = InteractionMode.ANSWER, notice = null) }
        scope.launch {
            flushAudio().forEach { samples ->
                addQuestion(scope.async { transcribeSafely(samples, urgent = true) })
            }
            answerMutex.withLock { answerPending(explicit = true) }
        }
    }

    /** The Done button: store what the user said and listen for the next question. */
    fun tapDone(): Job {
        _state.update { it.copy(interaction = InteractionMode.QUESTION, notice = null) }
        return scope.launch { collectReply() }
    }

    fun setVoiceMode(mode: VoiceMode) = _state.update { it.copy(voiceMode = mode) }

    fun setMuted(muted: Boolean) = _state.update { it.copy(muted = muted) }

    fun showNotice(text: String?) = _state.update { it.copy(notice = text) }

    fun askTyped(text: String) {
        val question = text.trim()
        if (question.isEmpty() || ended) return
        scope.launch { answerMutex.withLock { runAnswer(question, fromImage = false, answers.typed(question)) } }
    }

    fun askImage(imageBase64: String, mime: String, userPrompt: String, fromCamera: Boolean) {
        if (ended) return
        val label = userPrompt.trim().ifEmpty { "📷 Screenshot" }
        scope.launch {
            answerMutex.withLock {
                runAnswer(label, fromImage = true, answers.image(imageBase64, mime, userPrompt, fromCamera, history()))
            }
        }
    }

    /** Stops listening and finishes what is in flight. Waits at most [END_WAIT_MILLIS]. */
    suspend fun end() {
        if (ended) return
        ended = true
        withTimeoutOrNull(END_WAIT_MILLIS) {
            if (_state.value.interaction == InteractionMode.ANSWER) collectReply()
            answerMutex.withLock { }
        }
    }

    private fun answerWhenFree() {
        scope.launch { answerMutex.withLock { answerPending(explicit = false) } }
    }

    private fun addQuestion(text: Deferred<String?>) {
        val count = synchronized(listLock) {
            pendingQuestions.addLast(text)
            if (pendingQuestions.size > MAX_PENDING_UTTERANCES) pendingQuestions.removeFirst()
            pendingQuestions.size
        }
        _state.update { it.copy(pendingUtterances = count) }
    }

    private fun addReply(text: Deferred<String?>) {
        synchronized(listLock) { pendingReply.addLast(text) }
    }

    /** Joins everything heard since the last answer, in order, and answers it. */
    private suspend fun answerPending(explicit: Boolean) {
        val parts = synchronized(listLock) {
            pendingQuestions.toList().also { pendingQuestions.clear() }
        }
        _state.update { it.copy(pendingUtterances = 0) }
        val question = parts.awaitAll()
            .filter { !JunkFilter.isJunk(it) }
            .joinToString(" ") { it!!.trim() }
        if (question.isEmpty()) {
            // Say so: leaving the previous answer up reads as the old answer coming back.
            if (explicit && _state.value.voiceMode == VoiceMode.MANUAL) {
                _state.update { it.copy(notice = NOTHING_CAPTURED) }
            }
            return
        }
        runAnswer(question, fromImage = false, answers.voice(question, history()))
    }

    private suspend fun runAnswer(question: String, fromImage: Boolean, stream: Flow<ChainEvent>) {
        val id = nextTurnId++
        _state.update {
            it.copy(turns = it.turns + InterviewTurn(id, question, fromImage = fromImage), notice = null)
        }
        record(TranscriptEntry(TranscriptKind.QUESTION, question, clock(), fromImage))
        var failure: String? = null
        try {
            stream.collect { event ->
                when (event) {
                    is ChainEvent.Source -> updateTurn(id) { it.copy(modelLabel = event.label) }
                    is ChainEvent.Delta -> updateTurn(id) { it.copy(answer = it.answer + event.text) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Hidden errors look like a flicker, so the reason stays on screen.
            failure = e.message ?: e.javaClass.simpleName
        }
        updateTurn(id) { it.copy(isStreaming = false, error = failure) }
        val text = _state.value.turns.firstOrNull { it.id == id }?.answer.orEmpty()
        if (text.isNotBlank()) record(TranscriptEntry(TranscriptKind.ANSWER, text, clock()))
    }

    /** Takes the reply segments, including what is still in the voice detector, and stores them. */
    private suspend fun collectReply() {
        flushAudio().forEach { samples ->
            addReply(scope.async { transcribeSafely(samples, urgent = false) })
        }
        val parts = synchronized(listLock) { pendingReply.toList().also { pendingReply.clear() } }
        val text = parts.awaitAll()
            .filter { !JunkFilter.isJunk(it) }
            .joinToString(" ") { it!!.trim() }
        if (text.isEmpty()) return
        record(TranscriptEntry(TranscriptKind.MY_ANSWER, text, clock()))
        _state.value.turns.lastOrNull()?.let { last ->
            updateTurn(last.id) { it.copy(myAnswer = listOfNotNull(it.myAnswer, text).joinToString(" ")) }
        }
    }

    private suspend fun transcribeSafely(samples: FloatArray, urgent: Boolean): String? = try {
        transcribe(samples, urgent)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        _state.update { it.copy(notice = "Transcription failed: ${e.message ?: e.javaClass.simpleName}") }
        null
    }

    private fun updateTurn(id: Long, change: (InterviewTurn) -> InterviewTurn) {
        _state.update { state ->
            state.copy(turns = state.turns.map { if (it.id == id) change(it) else it })
        }
    }

    /** The last few messages, so follow-up questions have context. */
    private fun history(): List<AssistMessage> =
        _state.value.turns
            .filter { !it.isStreaming && it.answer.isNotBlank() }
            .flatMap {
                listOf(
                    AssistMessage(AssistMessage.Role.USER, it.question),
                    AssistMessage(AssistMessage.Role.ASSISTANT, it.answer)
                )
            }
            .takeLast(HISTORY_MESSAGES)

    companion object {
        const val NOTHING_CAPTURED = "No question captured - still listening."
        private const val MIN_SPEECH_MILLIS = 560
        private const val MAX_PENDING_UTTERANCES = 12
        private const val HISTORY_MESSAGES = 15
        private const val END_WAIT_MILLIS = 10_000L
    }
}

/**
 * Turns Meet's on-screen captions into finished lines. Captions are rewritten as words arrive,
 * so a line counts as finished when the text has stopped changing for [settleMillis]. Only the
 * words not sent before are returned.
 *
 * Not thread-safe; call from one thread.
 */
class CaptionLines(
    private val settleMillis: Long = 1_200,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var latest = ""
    private var changedAt = 0L
    private var sent = ""

    /** The full caption text now on screen. */
    fun onCaption(text: String) {
        val clean = text.trim()
        if (clean != latest) {
            latest = clean
            changedAt = clock()
        }
    }

    /** Returns a finished line once the captions have settled, or null. Call on a timer. */
    fun poll(): String? {
        if (latest.isEmpty() || latest == sent || clock() - changedAt < settleMillis) return null
        val fresh = newPart(sent, latest)
        sent = latest
        return fresh.takeIf { it.isNotBlank() }
    }

    /** What [now] adds after [before]. Captions scroll, so the overlap may be only part of it. */
    private fun newPart(before: String, now: String): String {
        if (before.isEmpty()) return now
        if (now.startsWith(before)) return now.substring(before.length).trim()
        // Longest end of the old text that the new text starts with
        for (length in minOf(before.length, now.length) downTo MIN_OVERLAP) {
            if (now.startsWith(before.substring(before.length - length))) {
                return now.substring(length).trim()
            }
        }
        // Meet corrected or replaced the text
        return now
    }

    private companion object {
        const val MIN_OVERLAP = 8
    }
}
