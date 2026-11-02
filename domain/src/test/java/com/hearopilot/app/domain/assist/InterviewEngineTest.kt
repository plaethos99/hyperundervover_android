package com.hearopilot.app.domain.assist

import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InterviewEngineTest {

    private val utterance = FloatArray(16_000)

    private class FakeAnswers(private val fail: Boolean = false) : InterviewAnswers {
        val asked = mutableListOf<String>()
        var lastHistory: List<AssistMessage> = emptyList()

        override fun voice(question: String, history: List<AssistMessage>): Flow<ChainEvent> {
            asked += question
            lastHistory = history
            return if (fail) flow { throw IllegalStateException("no key") }
            else flowOf(ChainEvent.Source("deepseek"), ChainEvent.Delta("answer to "), ChainEvent.Delta(question))
        }

        override fun typed(question: String): Flow<ChainEvent> {
            asked += "typed:$question"
            return flowOf(ChainEvent.Delta("typed answer"))
        }

        override fun image(imageBase64: String, mime: String, userPrompt: String, fromCamera: Boolean, history: List<AssistMessage>) =
            flowOf<ChainEvent>(ChainEvent.Delta("image answer"))
    }

    private class Harness(
        scope: TestScope,
        val answers: FakeAnswers = FakeAnswers(),
        transcripts: List<String>
    ) {
        val heard = ArrayDeque(transcripts)
        val entries = mutableListOf<TranscriptEntry>()
        var tail: List<FloatArray> = emptyList()
        val engine = InterviewEngine(
            scope = TestScope(UnconfinedTestDispatcher(scope.testScheduler)),
            transcribe = { _, _ -> heard.removeFirst() },
            answers = answers,
            flushAudio = { tail.also { tail = emptyList() } },
            record = { entries += it },
            clock = { 1_000L }
        )
    }

    @Test
    fun `auto mode answers each finished utterance`() = runTest {
        val h = Harness(this, transcripts = listOf("what is a pod"))
        h.engine.onUtterance(utterance)

        assertEquals(listOf("what is a pod"), h.answers.asked)
        val turn = h.engine.state.value.turns.single()
        assertEquals("answer to what is a pod", turn.answer)
        assertEquals("deepseek", turn.modelLabel)
        assertEquals(false, turn.isStreaming)
        assertEquals(listOf(TranscriptKind.QUESTION, TranscriptKind.ANSWER), h.entries.map { it.kind })
    }

    @Test
    fun `manual mode keeps utterances until Answer and joins them in order`() = runTest {
        val h = Harness(this, transcripts = listOf("how does prune work", "what are the risks"))
        h.engine.setVoiceMode(VoiceMode.MANUAL)
        h.engine.onUtterance(utterance)
        h.engine.onUtterance(utterance)
        assertTrue(h.answers.asked.isEmpty())

        h.engine.tapAnswer()

        assertEquals(listOf("how does prune work what are the risks"), h.answers.asked)
        assertEquals(InteractionMode.ANSWER, h.engine.state.value.interaction)
    }

    @Test
    fun `Answer pressed mid sentence includes the speech still in progress`() = runTest {
        val h = Harness(this, transcripts = listOf("first part", "second part"))
        h.engine.setVoiceMode(VoiceMode.MANUAL)
        h.engine.onUtterance(utterance)
        h.tail = listOf(utterance)

        h.engine.tapAnswer()

        assertEquals(listOf("first part second part"), h.answers.asked)
    }

    @Test
    fun `manual Answer with nothing heard says so`() = runTest {
        val h = Harness(this, transcripts = emptyList())
        h.engine.setVoiceMode(VoiceMode.MANUAL)
        h.engine.tapAnswer()

        assertEquals(InterviewEngine.NOTHING_CAPTURED, h.engine.state.value.notice)
        assertTrue(h.engine.state.value.turns.isEmpty())
    }

    @Test
    fun `speech in Answer mode is stored as my answer and gets no model reply`() = runTest {
        val h = Harness(this, transcripts = listOf("the question", "my own reply", "more of it"))
        h.engine.onUtterance(utterance)
        h.engine.tapAnswer()
        h.engine.onUtterance(utterance)
        h.engine.onUtterance(utterance)
        assertEquals(1, h.answers.asked.size)

        h.engine.tapDone().join()

        assertEquals(1, h.answers.asked.size)
        assertEquals(InteractionMode.QUESTION, h.engine.state.value.interaction)
        assertEquals("my own reply more of it", h.engine.state.value.turns.single().myAnswer)
        assertEquals(TranscriptKind.MY_ANSWER, h.entries.last().kind)
        assertEquals("my own reply more of it", h.entries.last().text)
    }

    @Test
    fun `captions text is answered without transcription`() = runTest {
        val h = Harness(this, transcripts = emptyList())
        h.engine.onHeardText("what is a kubernetes operator")
        assertEquals(listOf("what is a kubernetes operator"), h.answers.asked)
    }

    @Test
    fun `junk transcripts are dropped`() = runTest {
        val h = Harness(this, transcripts = listOf("Thank you."))
        h.engine.onUtterance(utterance)
        assertTrue(h.answers.asked.isEmpty())
        assertTrue(h.engine.state.value.turns.isEmpty())
    }

    @Test
    fun `speech shorter than the minimum is ignored`() = runTest {
        val h = Harness(this, transcripts = listOf("noise"))
        h.engine.onUtterance(FloatArray(4_000))
        assertTrue(h.answers.asked.isEmpty())
        assertEquals(1, h.heard.size)
    }

    @Test
    fun `muted mic drops speech`() = runTest {
        val h = Harness(this, transcripts = listOf("hello there"))
        h.engine.setMuted(true)
        h.engine.onUtterance(utterance)
        assertTrue(h.answers.asked.isEmpty())
    }

    @Test
    fun `model failure stays visible on the turn`() = runTest {
        val h = Harness(this, FakeAnswers(fail = true), listOf("a question"))
        h.engine.onUtterance(utterance)
        assertEquals("no key", h.engine.state.value.turns.single().error)
        assertEquals(false, h.engine.state.value.turns.single().isStreaming)
    }

    @Test
    fun `follow up questions get earlier turns as history`() = runTest {
        val h = Harness(this, transcripts = listOf("what is etcd", "why"))
        h.engine.onUtterance(utterance)
        assertTrue(h.answers.lastHistory.isEmpty())
        h.engine.onUtterance(utterance)
        assertEquals(
            listOf("what is etcd", "answer to what is etcd"),
            h.answers.lastHistory.map { it.text }
        )
    }

    @Test
    fun `typed question is answered without a voice turn`() = runTest {
        val h = Harness(this, transcripts = emptyList())
        h.engine.askTyped("  explain kafka  ")
        assertEquals(listOf("typed:explain kafka"), h.answers.asked)
        assertNull(h.engine.state.value.turns.single().myAnswer)
    }
}

class CaptionLinesTest {
    private var now = 0L
    private val lines = CaptionLines(settleMillis = 1_000, clock = { now })

    @Test
    fun `a line is returned only after the captions settle`() {
        lines.onCaption("what is")
        now = 500
        lines.onCaption("what is a pod")
        now = 1_000
        assertNull(lines.poll())
        now = 1_600
        assertEquals("what is a pod", lines.poll())
        assertNull(lines.poll())
    }

    @Test
    fun `only new words are returned when captions grow`() {
        lines.onCaption("what is a pod")
        now = 2_000
        lines.poll()
        lines.onCaption("what is a pod and how does it start")
        now = 4_000
        assertEquals("and how does it start", lines.poll())
    }

    @Test
    fun `scrolled captions return only the words after the overlap`() {
        lines.onCaption("tell me about your last project")
        now = 2_000
        lines.poll()
        lines.onCaption("your last project and the hardest problem")
        now = 4_000
        assertEquals("and the hardest problem", lines.poll())
    }
}
