package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.LlmSamplerConfig
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.model.ReportAgendaItem
import com.hearopilot.app.domain.model.ThermalThrottle
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LlmRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class GenerateMeetingReportUseCaseTest {

    private val haiku = CloudModelStep(CloudProvider.OPENROUTER, "anthropic/claude-haiku-5.5")
    private val deepseek = CloudModelStep(CloudProvider.DEEPSEEK, "deepseek-flash")
    private val cloudSettings = LiveAssistSettings(
        cloudEnabled = true,
        chain = listOf(haiku, deepseek),
        openRouterApiKey = "or-key",
        deepSeekApiKey = "ds-key"
    )
    private val brief = MeetingBrief(name = "Chai", agenda = "1. Rollout\n2. Hiring")
    private val info = MeetingInfo("Standup", "2026-10-07 14:30", "2026-10-07", 600_000)

    private fun segments(count: Int, chars: Int = 40) = (0 until count).map { i ->
        TranscriptionSegment("$i", "s", "x".repeat(chars), 1_000L + i * 10_000L, isComplete = true)
    }

    private fun input(segments: List<TranscriptionSegment>) =
        MeetingReportInput(info = info, brief = brief, replies = emptyList(), segments = segments)

    private class FakeCloud(val responses: Map<String, Flow<String>>) : CloudChatRepository {
        val calls = mutableListOf<String>()
        override fun streamMessages(
            provider: CloudProvider, model: String, apiKey: String,
            messages: List<com.hearopilot.app.domain.assist.AssistMessage>, temperature: Double, maxTokens: Int
        ): Flow<String> = throw UnsupportedOperationException()
        override fun streamChat(
            provider: CloudProvider, model: String, apiKey: String, systemPrompt: String,
            stablePrefix: String, userPrompt: String, maxTokens: Int
        ): Flow<String> {
            calls += model
            return responses.getValue(model)
        }
    }

    private class FakeLlm(val replies: List<String>) : LlmRepository {
        val prompts = mutableListOf<String>()
        override var isModelLoaded = true
        override var isGenerating = false
        override suspend fun initialize(modelPath: String, systemPrompt: String?, loadImmediately: Boolean) = Result.success(Unit)
        override suspend fun reloadModel(): Result<Unit> = Result.success(Unit)
        override fun isMemoryConstrained() = false
        override fun generateInsight(text: String, systemPrompt: String?, maxTokens: Int): Flow<String> = flowOf()
        override fun generateReply(prompt: String, systemPrompt: String, maxTokens: Int): Flow<String> {
            prompts += prompt
            return flowOf(replies[(prompts.size - 1).coerceAtMost(replies.size - 1)])
        }
        override suspend fun updateSystemPrompt(systemPrompt: String) = Result.success(Unit)
        override fun useConservativeThreads() {}
        override suspend fun checkAndCacheMemoryConstraint() {}
        override suspend fun recordConstrainedInference(inputChars: Int) {}
        override fun isLargeContext(inputChars: Int) = false
        override suspend fun updateSamplerConfig(config: LlmSamplerConfig) = Result.success(Unit)
        override fun beginInference() { isGenerating = true }
        override fun endInference() { isGenerating = false }
        override suspend fun cleanup() {}
        override val thermalThrottleFlow: Flow<ThermalThrottle> = flowOf(ThermalThrottle.Normal)
    }

    private val cloudJson = """{"title":"Cloud title","agenda":[{"item":"Rollout","status":"covered"}]}"""

    @Test
    fun `cloud off uses the on-device model and never calls the cloud`() = runTest {
        val cloud = FakeCloud(emptyMap())
        val llm = FakeLlm(listOf("""{"title":"Local","overview":"Short.","agenda":[{"item":"Rollout","status":"partial"}]}"""))
        val result = GenerateMeetingReportUseCase(cloud, llm, { Result.success(Unit) })(
            input(segments(3)), cloudSettings.copy(cloudEnabled = false)
        )
        assertTrue(cloud.calls.isEmpty())
        assertTrue(result.usedLocalModel)
        assertEquals("Local", result.report.title)
        // Agenda follows the brief even when the model skipped an item.
        assertEquals(listOf("Rollout", "Hiring"), result.report.agenda.map { it.item })
        assertEquals(ReportAgendaItem.STATUS_NOT_COVERED, result.report.agenda[1].status)
        assertEquals(result.report, MeetingReportParser.parse(result.reportJson))
    }

    @Test
    fun `a failing or unreadable cloud step hands over to the next`() = runTest {
        val cloud = FakeCloud(
            mapOf(
                haiku.model to flow { throw IOException("HTTP 401") },
                deepseek.model to flowOf("Sure! ```json\n", cloudJson, "\n```")
            )
        )
        val result = GenerateMeetingReportUseCase(cloud, FakeLlm(emptyList()), { Result.success(Unit) })(
            input(segments(3)), cloudSettings
        )
        assertEquals(listOf(haiku.model, deepseek.model), cloud.calls)
        assertEquals("Cloud title", result.report.title)
        assertEquals(deepseek.label, result.model)
        assertFalse(result.usedLocalModel)
        assertEquals(cloudJson, result.reportJson)
    }

    @Test
    fun `a silent cloud step times out and the local model takes over`() = runTest {
        val cloud = FakeCloud(mapOf(haiku.model to flow { awaitCancellation() }, deepseek.model to flowOf("not json")))
        val llm = FakeLlm(listOf("""{"title":"Local"}"""))
        val result = GenerateMeetingReportUseCase(cloud, llm, { Result.success(Unit) }, firstTokenTimeoutMillis = 1_000)(
            input(segments(3)), cloudSettings
        )
        assertEquals("Local", result.report.title)
        assertEquals(GenerateMeetingReportUseCase.LOCAL_LABEL, result.model)
    }

    @Test
    fun `long meetings are read in parts and merged`() = runTest {
        // 300 segments of ~50 rendered chars = several 4.5k-char parts.
        val llm = FakeLlm(
            listOf(
                """{"overview":"Part one.","agenda":[{"item":"Rollout","status":"partial"}],"decisions":["A"]}""",
                """{"overview":"Part two.","agenda":[{"item":"Rollout","status":"covered"}],"decisions":["B"]}""",
                """{"overview":"Part three.","decisions":["a"]}""",
                """{"overview":"Part four."}""",
                """{"title":"Merged","overview":"All parts."}"""
            )
        )
        val segs = segments(300)
        val parts = GenerateMeetingReportUseCase(FakeCloud(emptyMap()), llm, { Result.success(Unit) })
            .splitIntoChunks(segs, segs.first().timestamp)
        assertEquals(4, parts.size)

        val progress = mutableListOf<MeetingReportProgress>()
        val result = GenerateMeetingReportUseCase(FakeCloud(emptyMap()), llm, { Result.success(Unit) })(
            input(segs), LiveAssistSettings(), progress::add
        )
        assertEquals(5, llm.prompts.size)
        assertTrue(llm.prompts[0].contains("Transcript part 1 of 4:"))
        assertEquals(MeetingReportProgress.LocalOverview, progress.last())
        assertEquals("Merged", result.report.title)
        assertEquals("All parts.", result.report.overview)
        assertEquals(ReportAgendaItem.STATUS_COVERED, result.report.agenda[0].status)
        assertEquals(listOf("A", "B"), result.report.decisions)
    }

    @Test
    fun `reports why every model failed`() = runTest {
        val cloud = FakeCloud(mapOf(haiku.model to flow { throw IOException("HTTP 500") }, deepseek.model to flowOf("nope")))
        try {
            GenerateMeetingReportUseCase(cloud, FakeLlm(emptyList()), { Result.failure(IllegalStateException("not downloaded")) })(
                input(segments(3)), cloudSettings
            )
            fail("expected MeetingReportException")
        } catch (e: MeetingReportException) {
            assertTrue(e.message!!.contains("HTTP 500"))
            assertTrue(e.message!!.contains("did not return JSON"))
            assertTrue(e.message!!.contains("On-device model: not downloaded"))
        }
    }

    @Test(expected = MeetingReportException::class)
    fun `an empty transcript is rejected`() = runTest {
        GenerateMeetingReportUseCase(FakeCloud(emptyMap()), FakeLlm(emptyList()), { Result.success(Unit) })(
            input(emptyList()), LiveAssistSettings()
        )
    }
}
