package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.usecase.liveassist.NameMentionDetector.Companion.findMention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMentionDetectorTest {

    private val names = listOf("Chaithanya", "Chai", "CC")

    @Test
    fun `exact and misheard names match`() {
        assertEquals("Chaithanya", findMention("Thanks. Chaithanya, can you give an update?", names))
        assertEquals("Chaithanya", findMention("chaitanya what do you think", names))
        assertEquals("Chai", findMention("Over to you, Chai.", names))
        assertEquals("CC", findMention("cc, any blockers?", names))
    }

    @Test
    fun `names split or merged by recognition still match`() {
        assertEquals("Chaithanya", findMention("so chai thanya are we on track", names))
        assertEquals("Mary Ann", findMention("ask maryann about it", listOf("Mary Ann")))
    }

    @Test
    fun `short names need an exact word match`() {
        assertNull(findMention("let's chat about the roadmap", names))
        assertNull(findMention("the chair approved it", names))
        assertEquals("CC", findMention("we need to CC the vendor", names)) // ambiguous by design
        assertNull(findMention("nothing relevant here", names))
        assertNull(findMention("anything", emptyList()))
    }

    @Test
    fun `non latin names match`() {
        assertEquals("Jürgen", findMention("Jürgen, was meinst du?", listOf("Jürgen")))
    }

    @Test
    fun `levenshtein distances`() {
        assertEquals(1, NameMentionDetector.levenshtein("chaitanya", "chaithanya"))
        assertEquals(3, NameMentionDetector.levenshtein("", "abc"))
        assertEquals(0, NameMentionDetector.levenshtein("same", "same"))
    }

    @Test
    fun `cooldown suppresses a burst of mentions`() {
        var now = 0L
        val detector = NameMentionDetector(cooldownMillis = 8_000, clock = { now })
        fun seg(text: String) = TranscriptionSegment("id", "s", text, now, isComplete = true)

        assertNotNull(detector.check(seg("Chai, can you start?"), names))
        now = 3_000
        assertNull(detector.check(seg("right, Chai?"), names))
        now = 9_000
        assertNotNull(detector.check(seg("Chai, one more thing"), names))
        assertNull(detector.check(seg("no name here at all"), names))
    }

    @Test
    fun `brief normalizes whitespace and duplicate nicknames`() {
        val brief = MeetingBrief(
            name = "  Chaithanya ",
            nicknames = listOf("Chai", " chai ", "", "chaithanya", "CC"),
            agenda = "\n 1. Q3 rollout\n- Vendor contract\n\n* Hiring \n"
        ).normalized()
        assertEquals("Chaithanya", brief.name)
        assertEquals(listOf("Chai", "CC"), brief.nicknames)
        assertEquals(listOf("Chaithanya", "Chai", "CC"), brief.names())
        assertEquals(listOf("Q3 rollout", "Vendor contract", "Hiring"), brief.agendaItems())
        assertEquals("2025 budget review", MeetingBrief.stripListMarker("2025 budget review"))
        assertEquals(" Hiring", MeetingBrief.stripListMarker("12) Hiring"))
        assertFalse(brief.isEmpty())
        assertTrue(MeetingBrief().isEmpty())
    }
}
