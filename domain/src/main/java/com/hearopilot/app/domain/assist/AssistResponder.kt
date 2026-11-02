package com.hearopilot.app.domain.assist

import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.repository.WebSearchRepository
import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import com.hearopilot.app.domain.usecase.cloud.CloudChain
import com.hearopilot.app.domain.usecase.cloud.CloudChainException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.withTimeoutOrNull

/** The answers an interview session asks for. Separate so the engine can be tested without a network. */
interface InterviewAnswers {
    fun voice(question: String, history: List<AssistMessage>): Flow<ChainEvent>
    fun typed(question: String): Flow<ChainEvent>
    fun image(imageBase64: String, mime: String, userPrompt: String, fromCamera: Boolean, history: List<AssistMessage>): Flow<ChainEvent>
}

/**
 * Sends every request the same way the desktop's ModelRouter does, with the same prompts,
 * temperatures and token limits. The answer streams first; when web search is on, a
 * "From the web" section is added to the end of the same reply.
 *
 * If the first model fails, the next one in the user's chain answers. The on-device model is
 * the last fallback and gets a short prompt, because the full one does not fit it.
 */
class AssistResponder(
    private val cloud: CloudChatRepository,
    private val webSearch: WebSearchRepository,
    private val localLlm: LlmRepository?,
    private val settings: suspend () -> LiveAssistSettings,
    private val context: suspend () -> AssistContext,
    private val prompts: suspend () -> DesktopPrompts
) : InterviewAnswers {

    private val chain = CloudChain(cloud, FIRST_TOKEN_TIMEOUT_MS)

    override fun voice(question: String, history: List<AssistMessage>): Flow<ChainEvent> = flow {
        val ctx = context()
        val system = AssistPrompts.interviewSystem(prompts(), ctx)
        val user = AssistPrompts.withJobDescription(question, ctx)
        answerWithWeb(ctx, question, buildMessages(system, history, user), VOICE_TEMPERATURE, VOICE_MAX_TOKENS)
    }

    override fun typed(question: String): Flow<ChainEvent> = flow {
        val ctx = context()
        val system = AssistPrompts.interviewSystem(prompts(), ctx)
        val user = AssistPrompts.withJobDescription(question, ctx)
        answerWithWeb(ctx, question, buildMessages(system, emptyList(), user), DEFAULT_TEMPERATURE, DEFAULT_MAX_TOKENS)
    }

    override fun image(
        imageBase64: String,
        mime: String,
        userPrompt: String,
        fromCamera: Boolean,
        history: List<AssistMessage>
    ): Flow<ChainEvent> = flow {
        answerImage(context(), imageBase64, mime, userPrompt, fromCamera, history)
    }

    /** AI chat: history, no persona, and an image when one is attached. */
    fun chat(
        text: String,
        history: List<AssistMessage>,
        imageBase64: String? = null,
        mime: String? = null,
        fromCamera: Boolean = false
    ): Flow<ChainEvent> = flow {
        val ctx = context()
        if (imageBase64 != null && mime != null) {
            answerImage(ctx, imageBase64, mime, text, fromCamera, history)
        } else {
            val system = AssistPrompts.plainSystem(prompts(), ctx)
            val user = AssistPrompts.withJobDescription(text, ctx)
            answerWithWeb(ctx, text, buildMessages(system, history, user), DEFAULT_TEMPERATURE, DEFAULT_MAX_TOKENS)
        }
    }

    /** The Analyze button: an interview-coach report on the whole session. */
    fun analyze(entries: List<TranscriptEntry>): Flow<ChainEvent> = flow {
        val messages = buildMessages(prompts().sessionAnalysis, emptyList(), TranscriptText.forAnalysis(entries))
        chain.streamMessages(settings(), messages, DEFAULT_TEMPERATURE, ANALYSIS_MAX_TOKENS).collect { emit(it) }
    }

    private suspend fun FlowCollector<ChainEvent>.answerImage(
        ctx: AssistContext,
        imageBase64: String,
        mime: String,
        userPrompt: String,
        fromCamera: Boolean,
        history: List<AssistMessage>
    ) {
        val desktop = prompts()
        val instruction = AssistPrompts.visionInstruction(desktop, ctx, userPrompt, fromCamera)
        val messages = buildList {
            AssistPrompts.plainSystem(desktop, ctx)?.let { add(AssistMessage(AssistMessage.Role.SYSTEM, it)) }
            addAll(history.filter { it.text.isNotBlank() })
            add(AssistMessage(AssistMessage.Role.USER, instruction, imageBase64, mime))
        }
        val answer = streamAnswer(ctx, userPrompt, messages, DEFAULT_TEMPERATURE, DEFAULT_MAX_TOKENS, allowLocal = false)
        // A screenshot has no question text until it is answered, so the decision uses the answer.
        if (ctx.webSearch) streamWebSection(userPrompt, answer, planWeb(userPrompt, answer))
    }

    private suspend fun FlowCollector<ChainEvent>.answerWithWeb(
        ctx: AssistContext,
        question: String,
        messages: List<AssistMessage>,
        temperature: Double,
        maxTokens: Int
    ) = coroutineScope {
        // Started before the answer so the search is back by the time it ends
        val plan: Deferred<WebPlan?>? = if (ctx.webSearch) async { planWeb(question, "") } else null
        val answer = streamAnswer(ctx, question, messages, temperature, maxTokens, allowLocal = true)
        if (plan != null) {
            val ready = withTimeoutOrNull(PLAN_WAIT_MS) { plan.await() }
            plan.cancel()
            streamWebSection(question, answer, ready)
        }
    }

    /** Streams from the chain, then the on-device model. Returns the full answer text. */
    private suspend fun FlowCollector<ChainEvent>.streamAnswer(
        ctx: AssistContext,
        question: String,
        messages: List<AssistMessage>,
        temperature: Double,
        maxTokens: Int,
        allowLocal: Boolean
    ): String {
        val config = settings()
        val answer = StringBuilder()
        val failures = mutableListOf<String>()
        if (config.runnableCloudSteps().isNotEmpty()) {
            try {
                chain.streamMessages(config, messages, temperature, maxTokens).collect { event ->
                    if (event is ChainEvent.Delta) answer.append(event.text)
                    emit(event)
                }
                return answer.toString()
            } catch (e: CloudChainException) {
                if (e.emittedAny) throw e
                failures += e.message.orEmpty()
            }
        }
        val local = localLlm
        if (allowLocal && local != null && config.localFallback) {
            val failure = tryLocal(local, ctx, question, answer) ?: return answer.toString()
            failures += "On-device model: $failure"
        }
        throw CloudChainException(
            if (failures.isEmpty()) "No model is set up. Add a DeepSeek key in Settings." else failures.joinToString("\n")
        )
    }

    private suspend fun FlowCollector<ChainEvent>.tryLocal(
        local: LlmRepository,
        ctx: AssistContext,
        question: String,
        answer: StringBuilder
    ): String? {
        if (!local.isModelLoaded) {
            if (local.isMemoryConstrained()) return "not loaded, and memory is too low to load it now"
            local.reloadModel().exceptionOrNull()?.let { return "not available (${it.message ?: "load failed"})" }
        }
        emit(ChainEvent.Source(LOCAL_LABEL))
        local.beginInference()
        try {
            local.generateReply(question, AssistPrompts.localSystem(ctx), LOCAL_MAX_TOKENS).collect { text ->
                answer.append(text)
                emit(ChainEvent.Delta(text))
            }
        } finally {
            local.endInference()
        }
        return null
    }

    private data class WebPlan(val results: List<WebResult>)

    /** Asks the model whether the question needs the web and runs the search. Never throws. */
    private suspend fun planWeb(question: String, answer: String): WebPlan? = try {
        val desktop = prompts()
        val key = settings().deepSeekApiKey.trim()
        if (key.isEmpty()) {
            null
        } else {
            val decision = complete(
                key,
                listOf(
                    AssistMessage(AssistMessage.Role.SYSTEM, desktop.searchDecision),
                    AssistMessage(AssistMessage.Role.USER, WebNotes.decisionInput(question, answer))
                ),
                DECISION_MAX_TOKENS
            )
            WebNotes.parseDecision(decision)?.let { query ->
                val results = webSearch.search(WebNotes.clip(query), WebNotes.clip(question.ifBlank { query }), key)
                WebNotes.usableResults(results).takeIf { it.isNotEmpty() }?.let { WebPlan(it) }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Any failure here leaves the answer above untouched. */
    private suspend fun FlowCollector<ChainEvent>.streamWebSection(question: String, answer: String, plan: WebPlan?) {
        if (plan == null) return
        val key = settings().deepSeekApiKey.trim()
        val desktop = prompts()
        val answerWords = WebNotes.contentWords(answer)
        // What the line must stay within: the question, or for a screenshot the answer
        val scope = question.trim().ifEmpty { answer }
        val kept = mutableListOf<String>()
        var buffer = ""
        var discarded = false

        suspend fun takeLine(raw: String) {
            if (discarded) return
            val line = WebNotes.cleanLine(raw) ?: return
            if (WebNotes.isNone(line)) {
                discarded = true
                return
            }
            if (!WebNotes.keep(line, scope, answerWords, plan.results)) return
            emit(ChainEvent.Delta("${if (kept.isEmpty()) WebNotes.HEADER else "\n"}- $line"))
            kept += line
        }

        try {
            cloud.streamMessages(
                CloudProvider.DEEPSEEK,
                LiveAssistSettings.DEFAULT_DEEPSEEK_MODEL,
                key,
                listOf(
                    AssistMessage(AssistMessage.Role.SYSTEM, desktop.webNotes),
                    AssistMessage(AssistMessage.Role.USER, WebNotes.notesInput(question, answer, plan.results))
                ),
                0.0,
                WEB_NOTES_MAX_TOKENS
            ).collect { chunk ->
                buffer += chunk
                val lines = buffer.split("\n")
                buffer = lines.last()
                lines.dropLast(1).forEach { takeLine(it) }
            }
            takeLine(buffer)
            if (kept.isNotEmpty()) emit(ChainEvent.Delta(WebNotes.formatSources(kept.joinToString("\n"), plan.results)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever was already appended stays; the answer above is intact
        }
    }

    private suspend fun complete(key: String, messages: List<AssistMessage>, maxTokens: Int): String =
        cloud.streamMessages(
            CloudProvider.DEEPSEEK, LiveAssistSettings.DEFAULT_DEEPSEEK_MODEL, key, messages, 0.0, maxTokens
        ).fold("") { acc, text -> acc + text }

    private fun buildMessages(system: String?, history: List<AssistMessage>, user: String): List<AssistMessage> =
        buildList {
            if (!system.isNullOrEmpty()) add(AssistMessage(AssistMessage.Role.SYSTEM, system))
            addAll(history.filter { it.text.isNotBlank() })
            add(AssistMessage(AssistMessage.Role.USER, user))
        }

    companion object {
        // The desktop's values
        const val VOICE_TEMPERATURE = 0.5
        const val VOICE_MAX_TOKENS = 8000
        const val DEFAULT_TEMPERATURE = 0.2
        const val DEFAULT_MAX_TOKENS = 8192
        const val ANALYSIS_MAX_TOKENS = 3000
        private const val DECISION_MAX_TOKENS = 40
        private const val WEB_NOTES_MAX_TOKENS = 450
        private const val PLAN_WAIT_MS = 2_500L

        private const val LOCAL_MAX_TOKENS = 300
        const val LOCAL_LABEL = "On-device model"

        /** Images and the long system prompt can start slower than a Live Assist reply. */
        private const val FIRST_TOKEN_TIMEOUT_MS = 20_000L
    }
}
