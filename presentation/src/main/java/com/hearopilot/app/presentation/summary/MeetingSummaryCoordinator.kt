package com.hearopilot.app.presentation.summary

import android.util.Log
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.data.di.LocalLlm
import com.hearopilot.app.domain.repository.CloudChatRepository
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.hearopilot.app.domain.repository.LlmRepository
import com.hearopilot.app.domain.repository.MeetingSummaryRepository
import com.hearopilot.app.domain.repository.SettingsRepository
import com.hearopilot.app.domain.repository.TranscriptionRepository
import com.hearopilot.app.domain.service.LlmProcessingServiceController
import com.hearopilot.app.domain.usecase.llm.InitializeLlmUseCase
import com.hearopilot.app.domain.usecase.summary.GenerateMeetingReportUseCase
import com.hearopilot.app.domain.usecase.summary.MeetingReportProgress
import com.hearopilot.app.domain.usecase.summary.SummarizeSessionUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** State of one session's summary generation. */
sealed interface SummaryJobState {
    /** Waiting for another session's summary to finish. */
    data object Queued : SummaryJobState

    data class Running(val progress: MeetingReportProgress?) : SummaryJobState

    data class Failed(val message: String) : SummaryJobState
}

/**
 * Runs end-of-meeting summaries outside any screen's lifetime, so a summary started when
 * recording stops keeps going after the user leaves the recording screen. The finished
 * summary is saved to the database; screens observe it there and follow progress via [states].
 *
 * Summaries run one at a time: two would compete for the single on-device model.
 */
@Singleton
class MeetingSummaryCoordinator @Inject constructor(
    transcriptionRepository: TranscriptionRepository,
    summaryRepository: MeetingSummaryRepository,
    private val liveAssistRepository: LiveAssistRepository,
    cloudChatRepository: CloudChatRepository,
    // The real on-device model: the cloud-first wrapper skips loads while cloud AI is ready,
    // which would leave the local fallback with an unloaded model.
    @LocalLlm private val llmRepository: LlmRepository,
    private val settingsRepository: SettingsRepository,
    private val llmProcessingServiceController: LlmProcessingServiceController
) {
    // Failures are reported through [states]; the handler only keeps a stray one from
    // crashing the app.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            CoroutineExceptionHandler { _, e -> Log.e(TAG, "Summary job failed", e) }
    )
    private val mutex = Mutex()
    private val jobs = mutableMapOf<String, Job>()

    private val _states = MutableStateFlow<Map<String, SummaryJobState>>(emptyMap())

    /** Sessions with a summary queued, running or failed (cleared on success). */
    val states: StateFlow<Map<String, SummaryJobState>> = _states.asStateFlow()

    private val initializeLlmUseCase = InitializeLlmUseCase(llmRepository, settingsRepository)

    private val summarizeSessionUseCase = SummarizeSessionUseCase(
        transcriptionRepository = transcriptionRepository,
        summaryRepository = summaryRepository,
        liveAssistRepository = liveAssistRepository,
        generateMeetingReportUseCase = GenerateMeetingReportUseCase(
            cloudChatRepository = cloudChatRepository,
            llmRepository = llmRepository,
            prepareLocalModel = ::prepareLocalModel
        )
    )

    /**
     * Whether a summary should be written automatically when a recording stops: only when
     * the user is using Live Assist (a brief, Answer replies, or cloud AI with a key set). Otherwise the
     * summary is generated on demand from the session screen.
     */
    fun onRecordingStopped(sessionId: String, brief: MeetingBrief, hadReplies: Boolean) {
        scope.launch {
            val wanted = !brief.isEmpty() || hadReplies || liveAssistRepository.getSettings().first().isCloudAiReady
            if (wanted) start(sessionId, brief)
        }
    }

    /**
     * Starts (or restarts) the summary of [sessionId].
     *
     * @param brief Brief to write it with; null reuses the one the last summary used, else the current one
     */
    fun start(sessionId: String, brief: MeetingBrief? = null) {
        synchronized(jobs) {
            jobs.remove(sessionId)?.cancel()
            setState(sessionId, SummaryJobState.Queued)
            jobs[sessionId] = scope.launch {
                mutex.withLock { run(sessionId, brief) }
            }.also { job ->
                job.invokeOnCompletion { synchronized(jobs) { if (jobs[sessionId] === job) jobs.remove(sessionId) } }
            }
        }
    }

    fun cancel(sessionId: String) {
        synchronized(jobs) { jobs.remove(sessionId)?.cancel() }
        setState(sessionId, null)
    }

    /** Forgets a failure once the user has seen it. */
    fun clearFailure(sessionId: String) {
        if (_states.value[sessionId] is SummaryJobState.Failed) setState(sessionId, null)
    }

    private suspend fun run(sessionId: String, brief: MeetingBrief?) {
        setState(sessionId, SummaryJobState.Running(null))
        var usedLocal = false
        // Keeps the process alive (foreground service) while the summary is written. Starting
        // it can be refused when the app is in the background (Android 12+); the summary
        // still runs, it just isn't protected from the process being killed.
        try {
            llmProcessingServiceController.startProcessing()
        } catch (e: Exception) {
            Log.w(TAG, "Could not start the processing service: ${e.message}")
        }
        try {
            summarizeSessionUseCase(sessionId, brief) { progress ->
                if (progress !is MeetingReportProgress.Cloud) usedLocal = true
                setState(sessionId, SummaryJobState.Running(progress))
            }.onSuccess { result ->
                Log.i(TAG, "Summary for $sessionId written by ${result.model}")
                setState(sessionId, null)
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "Summary for $sessionId failed: ${e.message}")
                setState(sessionId, SummaryJobState.Failed(e.message ?: "Could not write the summary"))
            }
        } finally {
            try {
                llmProcessingServiceController.stopProcessing()
            } catch (e: Exception) {
                Log.w(TAG, "Could not stop the processing service: ${e.message}")
            }
            if (usedLocal) {
                // The model is not needed after the summary; free its ~1-3 GB.
                try {
                    llmRepository.cleanup()
                } catch (e: Exception) {
                    Log.e(TAG, "Error releasing LLM after summary", e)
                }
            }
        }
    }

    /** Points the LLM at the downloaded model (if not already) and loads it. */
    private suspend fun prepareLocalModel(): Result<Unit> {
        if (!llmRepository.isModelLoaded) {
            val settings = settingsRepository.getSettings().first()
            if (settings.llmModelPath.isBlank()) {
                return Result.failure(IllegalStateException("not downloaded. Download it in Settings."))
            }
            if (settings.memoryConstrainedDetected) llmRepository.useConservativeThreads()
            initializeLlmUseCase(settings.llmModelPath, loadImmediately = false).onFailure { return Result.failure(it) }
        }
        return llmRepository.reloadModel().onSuccess { llmRepository.checkAndCacheMemoryConstraint() }
    }

    private fun setState(sessionId: String, state: SummaryJobState?) {
        _states.update { if (state == null) it - sessionId else it + (sessionId to state) }
    }

    companion object {
        private const val TAG = "MeetingSummary"
    }
}
