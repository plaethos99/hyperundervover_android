package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.LlmSamplerConfig
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.ThermalThrottle
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LlmRepository
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class GenerateLiveReplyUseCaseTest {

    private val segments = listOf(
        TranscriptionSegment("1", "s", "Chai, where are we on the API?", 1_000, isComplete = true)
    )

    private val haiku = CloudModelStep(CloudProvider.OPENROUTER, "anthropic/claude-haiku-5.5")
    private val deepseek = CloudModelStep(CloudProvider.DEEPSEEK, "deepseek-flash")
    private val cloudSettings = LiveAssistSettings(
        cloudEnabled = true,
        chain = listOf(haiku, deepseek),
        openRouterApiKey = "or-key",
        deepSeekApiKey = "ds-key"
    )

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

    private class FakeLlm(
        override var isModelLoaded: Boolean = true,
        val reply: Flow<String> = flowOf("local ", "answer"),
        val constrained: Boolean = false,
        val reloadResult: Result<Unit> = Result.success(Unit)
    ) : LlmRepository {
        var replyCalls = 0
        override var isGenerating = false
        override suspend fun initialize(modelPath: String, systemPrompt: String?, loadImmediately: Boolean) = Result.success(Unit)
        override suspend fun reloadModel(): Result<Unit> = reloadResult.also { if (it.isSuccess) isModelLoaded = true }
        override fun isMemoryConstrained() = constrained
        override fun generateInsight(text: String, systemPrompt: String?, maxTokens: Int): Flow<String> = flowOf()
        override fun generateReply(prompt: String, systemPrompt: String, maxTokens: Int): Flow<String> {
            replyCalls++
            return reply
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

    private suspend fun run(useCase: GenerateLiveReplyUseCase, settings: LiveAssistSettings) =
        useCase(MeetingBrief(name = "Chai"), settings, "Standup", segments, 0, emptyList()).toList()

    private fun List<LiveReplyEvent>.text() =
        filterIsInstance<LiveReplyEvent.Delta>().joinToString("") { it.text }

    private fun List<LiveReplyEvent>.sources() =
        filterIsInstance<LiveReplyEvent.Source>().map { it.label }

    @Test
    fun `cloud off uses the on-device model and never calls the cloud`() = runTest {
        val cloud = FakeCloud(emptyMap())
        val events = run(GenerateLiveReplyUseCase(cloud, FakeLlm()), cloudSettings.copy(cloudEnabled = false))
        assertEquals("local answer", events.text())
        assertEquals(listOf(GenerateLiveReplyUseCase.LOCAL_LABEL), events.sources())
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun `first cloud step answers`() = runTest {
        val cloud = FakeCloud(mapOf(haiku.model to flowOf("Hi ", "there")))
        val llm = FakeLlm()
        val events = run(GenerateLiveReplyUseCase(cloud, llm), cloudSettings)
        assertEquals("Hi there", events.text())
        assertEquals(listOf(haiku.label), events.sources())
        assertEquals(0, llm.replyCalls)
    }

    @Test
    fun `failing step before output falls back to the next`() = runTest {
        val cloud = FakeCloud(
            mapOf(
                haiku.model to flow { throw IOException("HTTP 401") },
                deepseek.model to flowOf("from deepseek")
            )
        )
        val events = run(GenerateLiveReplyUseCase(cloud, FakeLlm()), cloudSettings)
        assertEquals("from deepseek", events.text())
        assertEquals(listOf(haiku.label, deepseek.label), events.sources())
    }

    @Test
    fun `silent step times out and hands over`() = runTest {
        val cloud = FakeCloud(
            mapOf(
                haiku.model to flow<String> { awaitCancellation() },
                deepseek.model to flowOf("fast")
            )
        )
        val events = run(GenerateLiveReplyUseCase(cloud, FakeLlm(), firstTokenTimeoutMillis = 1_000), cloudSettings)
        assertEquals("fast", events.text())
    }

    @Test
    fun `step without api key is skipped`() = runTest {
        val cloud = FakeCloud(mapOf(deepseek.model to flowOf("ds")))
        val events = run(GenerateLiveReplyUseCase(cloud, FakeLlm()), cloudSettings.copy(openRouterApiKey = " "))
        assertEquals(listOf(deepseek.model), cloud.calls)
        assertEquals("ds", events.text())
    }

    @Test
    fun `failure after text was shown does not splice in another answer`() = runTest {
        val cloud = FakeCloud(
            mapOf(
                haiku.model to flow { emit("partial "); throw IOException("connection reset") },
                deepseek.model to flowOf("other")
            )
        )
        val llm = FakeLlm()
        try {
            run(GenerateLiveReplyUseCase(cloud, llm), cloudSettings)
            fail("expected LiveReplyException")
        } catch (e: LiveReplyException) {
            assertTrue(e.message!!.contains("stopped mid-reply"))
        }
        assertEquals(listOf(haiku.model), cloud.calls)
        assertEquals(0, llm.replyCalls)
    }

    @Test
    fun `all cloud steps fail then local answers`() = runTest {
        val cloud = FakeCloud(
            mapOf(
                haiku.model to flow { throw IOException("down") },
                deepseek.model to flow { throw IOException("down") }
            )
        )
        val llm = FakeLlm()
        val events = run(GenerateLiveReplyUseCase(cloud, llm), cloudSettings)
        assertEquals("local answer", events.text())
        assertFalse(llm.isGenerating)
    }

    @Test
    fun `local model is not loaded when memory is constrained`() = runTest {
        val llm = FakeLlm(isModelLoaded = false, constrained = true)
        try {
            run(GenerateLiveReplyUseCase(FakeCloud(emptyMap()), llm), LiveAssistSettings())
            fail("expected LiveReplyException")
        } catch (e: LiveReplyException) {
            assertTrue(e.message!!.contains("memory"))
        }
        assertEquals(0, llm.replyCalls)
    }

    @Test
    fun `unloaded local model is loaded when there is headroom`() = runTest {
        val llm = FakeLlm(isModelLoaded = false)
        val events = run(GenerateLiveReplyUseCase(FakeCloud(emptyMap()), llm), LiveAssistSettings())
        assertEquals("local answer", events.text())
    }

    @Test
    fun `no model available reports every failure`() = runTest {
        val cloud = FakeCloud(mapOf(haiku.model to flow { throw IOException("HTTP 401") }))
        val settings = cloudSettings.copy(chain = listOf(haiku), localFallback = false)
        try {
            run(GenerateLiveReplyUseCase(cloud, FakeLlm()), settings)
            fail("expected LiveReplyException")
        } catch (e: LiveReplyException) {
            assertTrue(e.message!!.contains("HTTP 401"))
        }
    }
}
