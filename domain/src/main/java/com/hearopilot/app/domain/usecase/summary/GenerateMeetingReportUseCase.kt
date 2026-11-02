package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.usecase.liveassist.LiveAssistPromptBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Where summary generation is. */
sealed interface MeetingReportProgress {
    /** A cloud model is writing the summary. */
    data class Cloud(val label: String) : MeetingReportProgress

    /** The on-device model is reading part [part] of [parts]. */
    data class LocalPart(val part: Int, val parts: Int) : MeetingReportProgress

    /** The on-device model is writing the overview from all parts. */
    data object LocalOverview : MeetingReportProgress
}

/**
 * What the summary is written from.
 *
 * @property segments Complete transcript segments, in time order
 * @property replies Answer-button replies given during the meeting
 * @property topic Session topic, if the user set one
 */
data class MeetingReportInput(
    val info: MeetingInfo,
    val brief: MeetingBrief,
    val replies: List<LiveAssistReply>,
    val segments: List<TranscriptionSegment>,
    val topic: String? = null
)

/**
 * @property reportJson JSON to store; parsing it with [MeetingReportParser] gives [report]
 * @property model Model that wrote it
 * @property usedLocalModel Whether the on-device model was loaded for it
 */
data class GeneratedMeetingReport(
    val report: MeetingReport,
    val reportJson: String,
    val model: String,
    val usedLocalModel: Boolean
)

/** No model could write the summary; [message] says why, per model tried. */
class MeetingReportException(message: String) : Exception(message)

/**
 * Writes the end-of-meeting summary.
 *
 * Uses the same opt-in chain as the Answer button: the user's cloud models in order (only
 * when cloud mode is on and keys are set), then the on-device model. A cloud step that
 * fails, stays silent, or returns unreadable JSON hands over to the next.
 *
 * The on-device model has a 4096-token context, so it reads the transcript in parts (like
 * [com.hearopilot.app.domain.usecase.llm.GenerateBatchInsightUseCase]) with a smaller
 * schema; the parts are merged by [LocalReportMerger].
 *
 * @param prepareLocalModel Makes sure the on-device model is set up and loaded; returns a
 *   failure with a user-readable message when it is not available
 */
class GenerateMeetingReportUseCase(
    private val cloudChatRepository: CloudChatRepository,
    private val llmRepository: LlmRepository,
    private val prepareLocalModel: suspend () -> Result<Unit>,
    private val firstTokenTimeoutMillis: Long = CLOUD_FIRST_TOKEN_TIMEOUT_MS,
    private val totalTimeoutMillis: Long = CLOUD_TOTAL_TIMEOUT_MS
) {
    suspend operator fun invoke(
        input: MeetingReportInput,
        settings: LiveAssistSettings,
        onProgress: (MeetingReportProgress) -> Unit = {}
    ): GeneratedMeetingReport {
        val segments = input.segments.filter { it.text.isNotBlank() }
        if (segments.isEmpty()) throw MeetingReportException("This meeting has no transcript to summarize.")
        val input = input.copy(segments = segments)
        val failures = mutableListOf<String>()

        val steps = settings.runnableCloudSteps()
        if (steps.isNotEmpty()) {
            val transcript = MeetingReportRenderer.transcriptText(segments)
            val prompt = MeetingReportPrompts.cloud(input.info, input.brief, input.replies, input.topic, transcript)
            for (step in steps) {
                onProgress(MeetingReportProgress.Cloud(step.label))
                try {
                    val text = runCloud(step, settings.apiKeyFor(step.provider), prompt)
                    val json = MeetingReportParser.extractJson(text)
                    val report = MeetingReportParser.parse(json)
                    return GeneratedMeetingReport(report, json, step.label, usedLocalModel = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failures += "${step.label}: ${e.message ?: e.javaClass.simpleName}"
                }
            }
        }

        if (settings.localFallback) {
            try {
                return runLocal(input, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures += "$LOCAL_LABEL: ${e.message ?: e.javaClass.simpleName}"
            }
        }

        throw MeetingReportException(
            if (failures.isEmpty()) "No model is available. Turn on the on-device fallback or add a cloud API key."
            else failures.joinToString("\n")
        )
    }

    // ── Cloud ────────────────────────────────────────────────────────────────

    private class StepFailure(message: String) : Exception(message)

    private suspend fun runCloud(step: CloudModelStep, apiKey: String, prompt: ReportPrompt): String = coroutineScope {
        val text = StringBuilder()
        val firstToken = CompletableDeferred<Unit>()
        val watchdog = launch {
            if (withTimeoutOrNull(firstTokenTimeoutMillis) { firstToken.await() } == null) {
                throw StepFailure("no response within ${firstTokenTimeoutMillis / 1000}s")
            }
        }
        val finished = withTimeoutOrNull(totalTimeoutMillis) {
            cloudChatRepository.streamChat(
                provider = step.provider,
                model = step.model,
                apiKey = apiKey,
                systemPrompt = prompt.system,
                stablePrefix = "",
                userPrompt = prompt.user,
                maxTokens = CLOUD_MAX_TOKENS
            ).collect { token ->
                text.append(token)
                firstToken.complete(Unit)
            }
        }
        watchdog.cancel()
        if (finished == null) throw StepFailure("did not finish within ${totalTimeoutMillis / 1000}s")
        if (text.isBlank()) throw StepFailure("empty response")
        text.toString()
    }

    // ── On-device ────────────────────────────────────────────────────────────

    private suspend fun runLocal(
        input: MeetingReportInput,
        onProgress: (MeetingReportProgress) -> Unit
    ): GeneratedMeetingReport {
        prepareLocalModel().exceptionOrNull()?.let { e ->
            throw MeetingReportException(e.message ?: "not available")
        }

        val startMillis = input.segments.first().timestamp
        val chunks = splitIntoChunks(input.segments, startMillis)
        val agendaItems = input.brief.agendaItems()
        val parts = mutableListOf<MeetingReport>()
        val partErrors = mutableListOf<String>()

        chunks.forEachIndexed { index, chunk ->
            onProgress(MeetingReportProgress.LocalPart(index + 1, chunks.size))
            val from = chunk.first().timestamp - startMillis
            val to = if (index + 1 < chunks.size) chunks[index + 1].first().timestamp - startMillis else Long.MAX_VALUE
            val chunkReplies = input.replies.filter { it.atMillis in from until to }
            val transcript = LiveAssistPromptBuilder.renderTranscript(chunk, startMillis, Int.MAX_VALUE).first
            val prompt = MeetingReportPrompts.localChunk(
                input.brief, chunkReplies, input.topic, transcript, index + 1, chunks.size
            )
            val output = runLocalInference(prompt, LOCAL_MAX_TOKENS_PART)
            try {
                parts += MeetingReportParser.parse(output)
            } catch (e: ReportParseException) {
                partErrors += "part ${index + 1}: ${e.message}"
            }
        }
        if (parts.isEmpty()) {
            throw MeetingReportException("could not read its summary (${partErrors.joinToString("; ")})")
        }

        val merged = LocalReportMerger.merge(parts, agendaItems)
        val report = if (parts.size == 1) {
            merged.copy(title = parts[0].title, overview = parts[0].overview)
        } else {
            onProgress(MeetingReportProgress.LocalOverview)
            val prompt = MeetingReportPrompts.localOverview(
                parts.map { it.overview }.filter { it.isNotBlank() },
                LocalReportMerger.agendaStatusLines(merged)
            )
            val heading = try {
                MeetingReportParser.parse(runLocalInference(prompt, LOCAL_MAX_TOKENS_OVERVIEW))
            } catch (e: ReportParseException) {
                null
            }
            merged.copy(
                title = heading?.title.orEmpty().ifBlank { parts.firstNotNullOfOrNull { it.title.ifBlank { null } }.orEmpty() },
                overview = heading?.overview.orEmpty().ifBlank { parts.joinToString(" ") { it.overview.trim() }.trim() }
            )
        }
        return GeneratedMeetingReport(report, MeetingReportJson.write(report), LOCAL_LABEL, usedLocalModel = true)
    }

    private suspend fun runLocalInference(prompt: ReportPrompt, maxTokens: Int): String {
        val chars = prompt.system.length + prompt.user.length
        if (llmRepository.isLargeContext(chars)) llmRepository.useConservativeThreads()
        llmRepository.reloadModel().exceptionOrNull()?.let { e ->
            throw MeetingReportException(e.message ?: "could not load the model")
        }
        val out = StringBuilder()
        llmRepository.beginInference()
        try {
            llmRepository.generateReply(prompt.user, prompt.system, maxTokens).collect { out.append(it) }
        } finally {
            llmRepository.endInference()
        }
        llmRepository.recordConstrainedInference(chars)
        return out.toString()
    }

    /** Splits at segment boundaries so each part's rendered transcript stays under [LOCAL_CHUNK_CHARS]. */
    internal fun splitIntoChunks(
        segments: List<TranscriptionSegment>,
        startMillis: Long
    ): List<List<TranscriptionSegment>> {
        val chunks = mutableListOf<MutableList<TranscriptionSegment>>()
        var current = mutableListOf<TranscriptionSegment>()
        var chars = 0
        for (segment in segments) {
            // "[mm:ss] text\n"
            val len = LiveAssistPromptBuilder.formatTime(segment.timestamp - startMillis).length + 4 + segment.text.trim().length
            if (current.isNotEmpty() && chars + len > LOCAL_CHUNK_CHARS) {
                chunks += current
                current = mutableListOf()
                chars = 0
            }
            current += segment
            chars += len
        }
        if (current.isNotEmpty()) chunks += current
        return chunks
    }

    companion object {
        /** Summaries aren't time-critical; still, give up on a model that stays silent. */
        const val CLOUD_FIRST_TOKEN_TIMEOUT_MS = 45_000L
        const val CLOUD_TOTAL_TIMEOUT_MS = 300_000L
        const val CLOUD_MAX_TOKENS = 8_000

        /**
         * ~1.1k tokens of transcript per part. With the schema, brief (clipped) and a 700-token
         * answer this stays inside the on-device model's 4096-token context.
         */
        const val LOCAL_CHUNK_CHARS = 4_500
        const val LOCAL_MAX_TOKENS_PART = 700
        const val LOCAL_MAX_TOKENS_OVERVIEW = 250
        const val LOCAL_LABEL = "On-device model"
    }
}
