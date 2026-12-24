package com.hearopilot.app.domain.assist

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistPromptsTest {
    private val prompts = DesktopPrompts(
        system = "BUILT IN",
        vision = "SOLVE IT",
        searchDecision = "DECIDE",
        webNotes = "NOTES",
        sessionAnalysis = "COACH",
        resumeBlock = "RESUME BLOCK\n<resume>\n{{RESUME}}\n</resume>"
    )

    @Test
    fun `built-in prompt is used when no custom prompt is saved`() {
        assertEquals("BUILT IN", AssistPrompts.interviewSystem(prompts, AssistContext()))
    }

    @Test
    fun `custom prompt replaces the built-in one`() {
        assertEquals("MINE", AssistPrompts.interviewSystem(prompts, AssistContext(customPrompt = "  MINE ")))
    }

    @Test
    fun `resume goes after the prompt unchanged`() {
        val system = AssistPrompts.interviewSystem(prompts, AssistContext(resume = " Worked at Acme "))
        assertEquals("BUILT IN\n\nRESUME BLOCK\n<resume>\nWorked at Acme\n</resume>", system)
    }

    @Test
    fun `plain system is null without a resume and only the block with one`() {
        assertNull(AssistPrompts.plainSystem(prompts, AssistContext()))
        assertTrue(AssistPrompts.plainSystem(prompts, AssistContext(resume = "x"))!!.startsWith("RESUME BLOCK"))
    }

    @Test
    fun `no job description leaves the question alone`() {
        assertEquals("q", AssistPrompts.withJobDescription("q", AssistContext()))
    }

    @Test
    fun `the 30 years line is dropped when a resume is loaded`() {
        val withoutResume = AssistPrompts.withJobDescription("q", AssistContext(jobDescription = "JD"))
        val withResume = AssistPrompts.withJobDescription("q", AssistContext(jobDescription = "JD", resume = "r"))
        assertTrue(withoutResume.contains("30 years"))
        assertFalse(withResume.contains("30 years"))
        assertTrue(withResume.endsWith("Current question: q"))
    }

    @Test
    fun `vision instruction follows the desktop layout`() {
        assertEquals("SOLVE IT", AssistPrompts.visionInstruction(prompts, AssistContext(), "", false))
        assertEquals(
            "User Context: in Java\n\nTask: SOLVE IT",
            AssistPrompts.visionInstruction(prompts, AssistContext(), " in Java ", false)
        )
        assertTrue(AssistPrompts.visionInstruction(prompts, AssistContext(), "", true).contains("phone camera"))
    }

    @Test
    fun `junk filter matches the desktop list`() {
        listOf(null, "", "ok", "Thank you.", "...", "you", " ?! ").forEach { assertTrue(JunkFilter.isJunk(it)) }
        assertFalse(JunkFilter.isJunk("what is a pod"))
    }

    @Test
    fun `answers split into the three labelled blocks`() {
        val sections = AnswerSections.split(
            "SHORT ANSWER\n- one\n\n🔍 DETAILED ANALYSIS\n**How**\n- two\n\n✅ CLOSING REMARKS\n- three"
        )
        assertEquals(listOf("SHORT ANSWER", "🔍 DETAILED ANALYSIS", "✅ CLOSING REMARKS"), sections.map { it.title })
        assertEquals("- one", sections[0].body)
    }

    @Test
    fun `the web section becomes its own block`() {
        val sections = AnswerSections.split("SHORT ANSWER\n- one${WebNotes.HEADER}- fact [1]")
        assertEquals(2, sections.size)
        assertNull(sections[1].title)
        assertTrue(sections[1].body.contains("From the web"))
    }
}

class WebNotesTest {
    private fun result(title: String, url: String = "https://example.com/a") =
        WebResult(title, url, "site", null, "summary", 2.0)

    @Test
    fun `decision reply is parsed`() {
        assertEquals("sap s4 hana release", WebNotes.parseDecision("SEARCH: sap s4 hana release\nextra"))
        assertNull(WebNotes.parseDecision("NO"))
    }

    @Test
    fun `weak results are dropped and the best come first`() {
        val strong = result("strong").copy(score = 2.5)
        val middle = result("middle").copy(score = 1.2)
        val weak = result("weak").copy(score = 0.5)
        assertEquals(listOf(strong, middle), WebNotes.usableResults(listOf(middle, weak, strong)))
    }

    @Test
    fun `line without a real citation is dropped`() {
        val results = listOf(result("Kafka docs"))
        assertFalse(WebNotes.keep("Kafka 4.0 removed ZooKeeper", "kafka zookeeper", emptySet(), results))
        assertFalse(WebNotes.keep("Kafka 4.0 removed ZooKeeper [9]", "kafka zookeeper", emptySet(), results))
        assertTrue(WebNotes.keep("Kafka 4.0 removed ZooKeeper [1]", "kafka zookeeper", emptySet(), results))
    }

    @Test
    fun `line repeating the answer is dropped`() {
        val words = WebNotes.contentWords("kafka removed zookeeper version 4.0")
        assertTrue(WebNotes.repeatsAnswer("Kafka 4.0 removed ZooKeeper [1]", words))
    }

    @Test
    fun `a vendor the question never named is dropped`() {
        assertTrue(WebNotes.namesOtherPlatform("AKS limits pods to 250 [1]", "how many pods per node in kubernetes"))
        assertFalse(WebNotes.namesOtherPlatform("AKS limits pods to 250 [1]", "pods per node on azure aks"))
    }

    @Test
    fun `off topic line is dropped unless the cited page is on topic`() {
        val results = listOf(result("Terraform 1.10 release notes"))
        assertFalse(WebNotes.offTopic("Variables can now be ephemeral [1]", "terraform state", results))
        assertTrue(WebNotes.offTopic("Variables can now be ephemeral [1]", "kafka producer", results))
    }

    @Test
    fun `sources list only what was cited`() {
        val results = listOf(result("One | Site", "https://www.one.com/x"), result("Two", "https://two.com"))
        val sources = WebNotes.formatSources("fact [2]", results)
        assertTrue(sources.contains("[2] Two — two.com"))
        assertFalse(sources.contains("One"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FailoverTranscriberTest {
    private var now = 0L
    private val wav = ByteArray(1)

    private fun transcriber(primary: SttBackend?, backup: SttBackend?) =
        FailoverTranscriber({ primary }, { backup }, clock = { now })

    @Test
    fun `primary is used when it works`() = runTest {
        var backupCalls = 0
        val t = transcriber({ "groq" }, { backupCalls++; "router" })
        assertEquals("groq", t.transcribe(wav))
        assertEquals(0, backupCalls)
    }

    @Test
    fun `a rate limit moves to the backup until retry-after ends`() = runTest {
        var primaryCalls = 0
        val t = transcriber(
            { primaryCalls++; throw SttException("429", retryable = true, retryAfterSeconds = 30.0) },
            { "router" }
        )
        assertEquals("router", t.transcribe(wav))
        assertEquals(1, primaryCalls)
        now = 10_000
        assertEquals("router", t.transcribe(wav))
        assertEquals(1, primaryCalls)
        now = 31_000
        assertEquals("router", t.transcribe(wav))
        assertEquals(2, primaryCalls)
    }

    @Test
    fun `three failures stop trying the primary for a minute`() = runTest {
        var primaryCalls = 0
        val t = transcriber({ primaryCalls++; throw java.io.IOException("down") }, { "router" })
        repeat(4) { assertEquals("router", t.transcribe(wav)) }
        assertEquals(3, primaryCalls)
        now = 61_000
        t.transcribe(wav)
        assertEquals(4, primaryCalls)
    }

    @Test
    fun `a bad key is reported and not hidden by the backup`() = runTest {
        val t = transcriber({ throw SttException("401", retryable = false) }, { "router" })
        assertThrows(SttException::class.java) { kotlinx.coroutines.runBlocking { t.transcribe(wav) } }
    }

    @Test
    fun `backups are tried in turn and the first error is reported`() = runTest {
        val down = SttBackend { throw SttException("cartesia down", retryable = true) }
        val slow = SttBackend { kotlinx.coroutines.delay(60_000); "slow" }
        assertEquals("router", firstWorking(listOf(down, slow, SttBackend { "router" }))!!.transcribe(wav))
        val none = firstWorking(listOf(down, SttBackend { throw java.io.IOException("other") }))!!
        assertEquals("cartesia down", runCatching { none.transcribe(wav) }.exceptionOrNull()?.message)
        assertEquals(null, firstWorking(emptyList()))
    }

    @Test
    fun `a missing key uses the other service`() = runTest {
        assertEquals("router", transcriber(null) { "router" }.transcribe(wav))
        assertEquals("groq", transcriber({ "groq" }, null).transcribe(wav))
    }

    @Test
    fun `urgent audio takes the backup when the primary is slow`() = runTest {
        val t = transcriber(
            { kotlinx.coroutines.delay(10_000); "groq" },
            { "router" }
        )
        assertEquals("router", t.transcribe(wav, urgent = true))
    }
}

class EnergySegmenterTest {
    private fun frame(value: Short, ms: Int = 16) = ShortArray(16_000 * ms / 1000) { value }

    private fun feed(segmenter: EnergySegmenter, value: Short, totalMs: Int): FloatArray? {
        var out: FloatArray? = null
        repeat(totalMs / 16) { segmenter.accept(frame(value))?.let { out = it } }
        return out
    }

    @Test
    fun `speech then 800 ms of silence closes an utterance`() {
        val s = EnergySegmenter()
        assertNull(feed(s, 2000, 1000))
        assertTrue(feed(s, 0, 820) != null)
    }

    @Test
    fun `a short pause does not close it`() {
        val s = EnergySegmenter()
        feed(s, 2000, 1000)
        assertNull(feed(s, 0, 400))
    }

    @Test
    fun `speech under the minimum is dropped`() {
        val s = EnergySegmenter()
        feed(s, 2000, 100)
        assertNull(feed(s, 0, 300))
        assertNull(s.flush())
    }

    @Test
    fun `flush returns the speech in progress`() {
        val s = EnergySegmenter()
        feed(s, 2000, 1000)
        assertTrue(s.flush() != null)
        assertNull(s.flush())
    }
}
