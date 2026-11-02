package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.model.MeetingSummaryRecord
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.model.TranscriptionSession
import com.hearopilot.app.domain.repository.LiveAssistRepository
import com.hearopilot.app.domain.repository.MeetingSummaryRepository
import com.hearopilot.app.domain.repository.TranscriptionRepository
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Generates and saves a session's end-of-meeting summary.
 *
 * The brief is the one passed in (a snapshot taken when recording stopped), else the one
 * the previous summary used, else the current brief. Unnamed sessions get the summary's
 * title as their name, like the desktop app renames automatically named meetings.
 */
class SummarizeSessionUseCase(
    private val transcriptionRepository: TranscriptionRepository,
    private val summaryRepository: MeetingSummaryRepository,
    private val liveAssistRepository: LiveAssistRepository,
    private val generateMeetingReportUseCase: GenerateMeetingReportUseCase,
    private val clock: () -> Long = System::currentTimeMillis
) {
    suspend operator fun invoke(
        sessionId: String,
        brief: MeetingBrief? = null,
        onProgress: (MeetingReportProgress) -> Unit = {}
    ): Result<GeneratedMeetingReport> = runCatching {
        val details = transcriptionRepository.getSessionWithDetails(sessionId).first()
            ?: throw MeetingReportException("Session not found")
        val segments = details.segments.filter { it.isComplete && it.text.isNotBlank() }.sortedBy { it.timestamp }
        val usedBrief = brief
            ?: summaryRepository.getSummary(sessionId).first()?.brief
            ?: liveAssistRepository.getBrief().first()
        val settings = liveAssistRepository.getSettings().first()
        val replies = summaryRepository.getReplies(sessionId).first()

        val result = generateMeetingReportUseCase(
            MeetingReportInput(
                info = meetingInfo(details.session, segments),
                brief = usedBrief,
                replies = replies,
                segments = segments,
                topic = details.session.topic
            ),
            settings,
            onProgress
        )

        summaryRepository.saveSummary(
            MeetingSummaryRecord(
                sessionId = sessionId,
                brief = usedBrief,
                reportJson = result.reportJson,
                model = result.model,
                generatedAt = clock()
            )
        ).getOrThrow()

        val title = result.report.title.trim()
        if (details.session.name.isNullOrBlank() && title.isNotEmpty()) {
            transcriptionRepository.renameSession(sessionId, title.take(MAX_TITLE_CHARS))
        }
        result
    }

    companion object {
        private const val MAX_TITLE_CHARS = 120

        /** Meeting facts for prompts and rendering, in the device's time zone. */
        fun meetingInfo(session: TranscriptionSession, segments: List<TranscriptionSegment>): MeetingInfo {
            val start = Date(session.createdAt)
            val spanMillis = if (segments.size >= 2) segments.last().timestamp - segments.first().timestamp else 0L
            return MeetingInfo(
                title = session.name?.trim().orEmpty().ifEmpty { "Meeting" },
                started = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(start),
                date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(start),
                durationMillis = if (session.durationMs > 0) session.durationMs else spanMillis
            )
        }
    }
}
