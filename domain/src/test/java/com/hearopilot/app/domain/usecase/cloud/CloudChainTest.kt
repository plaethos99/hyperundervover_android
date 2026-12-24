package com.hearopilot.app.domain.usecase.cloud

import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.domain.repository.CloudChatRepository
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

class CloudChainTest {

    private val haiku = CloudModelStep(CloudProvider.OPENROUTER, LiveAssistSettings.DEFAULT_HAIKU_MODEL)

    private fun repo(response: Flow<String>) = object : CloudChatRepository {
        override fun streamMessages(
            provider: CloudProvider, model: String, apiKey: String,
            messages: List<com.hearopilot.app.domain.assist.AssistMessage>, temperature: Double, maxTokens: Int
        ): Flow<String> = throw UnsupportedOperationException()
        override fun streamChat(
            provider: CloudProvider, model: String, apiKey: String, systemPrompt: String,
            stablePrefix: String, userPrompt: String, maxTokens: Int
        ) = response
    }

    @Test
    fun `defaults are cloud first with haiku and groq`() {
        val defaults = LiveAssistSettings()
        assertTrue(defaults.cloudEnabled)
        assertEquals(TranscriptionProvider.GROQ, defaults.transcriptionProvider)
        assertEquals(LiveAssistSettings.DEFAULT_DEEPSEEK_MODEL, defaults.chain.first().model)
        // Nothing runs without the user's own keys.
        assertFalse(defaults.isCloudAiReady)
        assertFalse(defaults.useCloudTranscription)
        val keyed = defaults.copy(openRouterApiKey = "or", groqApiKey = "gq")
        assertTrue(keyed.isCloudAiReady)
        assertTrue(keyed.useCloudTranscription)
        assertFalse(keyed.copy(transcriptionProvider = TranscriptionProvider.ON_DEVICE).useCloudTranscription)
    }

    @Test
    fun `the chosen speech service comes first and needs a key`() {
        val both = LiveAssistSettings(groqApiKey = "g", cartesiaApiKey = "c")
        assertEquals(listOf(TranscriptionProvider.GROQ, TranscriptionProvider.CARTESIA), both.cloudSpeechOrder)
        val chosen = both.copy(transcriptionProvider = TranscriptionProvider.CARTESIA)
        assertEquals(listOf(TranscriptionProvider.CARTESIA, TranscriptionProvider.GROQ), chosen.cloudSpeechOrder)
        assertEquals(listOf(TranscriptionProvider.CARTESIA), both.copy(groqApiKey = "").cloudSpeechOrder)
    }

    @Test
    fun `streams text from the first step`() = runTest {
        val settings = LiveAssistSettings(chain = listOf(haiku), openRouterApiKey = "k")
        val events = CloudChain(repo(flowOf("a", "b"))).stream(settings, "sys", "", "user", 100).toList()
        assertEquals(listOf(ChainEvent.Source(haiku.label), ChainEvent.Delta("a"), ChainEvent.Delta("b")), events)
    }

    @Test
    fun `failure before text is reported as not emitted`() = runTest {
        val settings = LiveAssistSettings(chain = listOf(haiku), openRouterApiKey = "k")
        try {
            CloudChain(repo(flow { throw IOException("HTTP 500") })).stream(settings, "s", "", "u", 10).toList()
            fail("expected CloudChainException")
        } catch (e: CloudChainException) {
            assertFalse(e.emittedAny)
            assertTrue(e.message!!.contains("HTTP 500"))
        }
    }

    @Test
    fun `failure after text is reported as emitted`() = runTest {
        val settings = LiveAssistSettings(chain = listOf(haiku), openRouterApiKey = "k")
        try {
            CloudChain(repo(flow { emit("x"); throw IOException("reset") })).stream(settings, "s", "", "u", 10).toList()
            fail("expected CloudChainException")
        } catch (e: CloudChainException) {
            assertTrue(e.emittedAny)
        }
    }

    @Test
    fun `no runnable step fails without calling the cloud`() = runTest {
        try {
            CloudChain(repo(flow { fail("must not be called") })).stream(LiveAssistSettings(), "s", "", "u", 10).toList()
            fail("expected CloudChainException")
        } catch (e: CloudChainException) {
            assertFalse(e.emittedAny)
        }
    }
}
