package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.TranscriptionSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveAssistPromptBuilderTest {

    private fun seg(offsetMs: Long, text: String) =
        TranscriptionSegment(id = "$offsetMs", sessionId = "s", text = text, timestamp = 1_000_000 + offsetMs, isComplete = true)

    private val brief = MeetingBrief(name = "Chaithanya", nicknames = listOf("Chai"), workStatus = "API 80% done")

    @Test
    fun `format time`() {
        assertEquals("00:05", LiveAssistPromptBuilder.formatTime(5_400))
        assertEquals("01:05", LiveAssistPromptBuilder.formatTime(65_000))
        assertEquals("1:00:00", LiveAssistPromptBuilder.formatTime(3_600_000))
        assertEquals("00:00", LiveAssistPromptBuilder.formatTime(-50))
    }

    @Test
    fun `transcript keeps the most recent lines when over budget`() {
        val segments = (0 until 10).map { seg(it * 1_000L, "line number $it") }
        val (text, truncated) = LiveAssistPromptBuilder.renderTranscript(segments, 1_000_000, maxChars = 60)
        assertTrue(truncated)
        assertTrue(text.endsWith("[00:09] line number 9"))
        assertFalse(text.contains("line number 0"))
        assertTrue(text.length <= 60)
    }

    @Test
    fun `cloud prompt has brief in system and stable transcript prefix`() {
        val previous = listOf(LiveAssistReply(id = "r", atMillis = 2_000, text = "Earlier answer", isStreaming = false))
        val prompt = LiveAssistPromptBuilder.buildCloud(
            brief = brief,
            meetingName = "Standup",
            segments = listOf(seg(0, "hello"), seg(4_000, "Chai, how is the API going?")),
            startMillis = 1_000_000,
            previous = previous
        )
        assertTrue(prompt.system.contains("Name: Chaithanya / Chai"))
        assertTrue(prompt.system.contains("API 80% done"))
        assertTrue(prompt.user.startsWith(prompt.stablePrefix))
        assertTrue(prompt.stablePrefix.contains("Meeting: Standup"))
        assertTrue(prompt.stablePrefix.contains("[00:04] Chai, how is the API going?"))
        // Per-press content stays out of the cacheable prefix.
        assertFalse(prompt.stablePrefix.contains("Earlier answer"))
        assertTrue(prompt.user.contains("[00:02] (Answer button) Earlier answer"))
    }

    @Test
    fun `local prompt fits the on-device context`() {
        val long = (0 until 2_000).map { seg(it * 1_000L, "this is a fairly long transcript line $it") }
        val prompt = LiveAssistPromptBuilder.buildLocal(brief.copy(notes = "x".repeat(10_000)), long, 1_000_000)
        assertTrue(prompt.user.length < LiveAssistPromptBuilder.LOCAL_TRANSCRIPT_CHARS + 100)
        assertTrue(prompt.system.length < 3_000)
        assertTrue(prompt.user.contains("line 1999"))
    }
}
