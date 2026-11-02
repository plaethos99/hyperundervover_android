package com.hearopilot.app.domain.model

/**
 * End-of-meeting summary, written from the user's point of view.
 *
 * The model only extracts these facts as JSON; Markdown and HTML are rendered by
 * [com.hearopilot.app.domain.usecase.summary.MeetingReportRenderer], so a model's formatting
 * slip can never break the layout. Field names mirror the JSON keys the model returns.
 */
data class MeetingReport(
    val title: String = "",
    val overview: String = "",
    val agenda: List<ReportAgendaItem> = emptyList(),
    val otherTopics: List<ReportTopic> = emptyList(),
    val decisions: List<String> = emptyList(),
    val actionItems: List<ReportActionItem> = emptyList(),
    val forMe: ReportForMe = ReportForMe(),
    val timeline: List<ReportTimelineEntry> = emptyList()
)

/**
 * @property item Agenda item as written in the brief
 * @property status [STATUS_COVERED], [STATUS_PARTIAL] or [STATUS_NOT_COVERED]
 * @property minutes Estimated minutes spent on it (0 when unknown)
 */
data class ReportAgendaItem(
    val item: String = "",
    val status: String = STATUS_NOT_COVERED,
    val minutes: Double = 0.0,
    val summary: String = "",
    val decisions: List<String> = emptyList(),
    val openQuestions: List<String> = emptyList()
) {
    companion object {
        const val STATUS_COVERED = "covered"
        const val STATUS_PARTIAL = "partial"
        const val STATUS_NOT_COVERED = "not_covered"
    }
}

/** A topic discussed that was not on the agenda. */
data class ReportTopic(
    val topic: String = "",
    val minutes: Double = 0.0,
    val summary: String = ""
)

/**
 * @property owner Name, or "Unassigned"
 * @property due ISO date (YYYY-MM-DD) when one was stated, otherwise free text or empty
 * @property forMe Whether the user owns this item
 */
data class ReportActionItem(
    val owner: String = "",
    val task: String = "",
    val due: String = "",
    val forMe: Boolean = false
)

/** The "For you" section. */
data class ReportForMe(
    val commitments: List<String> = emptyList(),
    val questionsAsked: List<ReportQuestion> = emptyList(),
    val followUps: List<String> = emptyList(),
    val risks: List<String> = emptyList(),
    val prepareNext: List<String> = emptyList()
) {
    fun isEmpty(): Boolean = commitments.isEmpty() && questionsAsked.isEmpty() && followUps.isEmpty() &&
        risks.isEmpty() && prepareNext.isEmpty()
}

/**
 * A question put to the user.
 *
 * @property answered "yes", "partly" or "no"
 * @property note What is still missing
 */
data class ReportQuestion(
    val question: String = "",
    val answered: String = "no",
    val note: String = ""
)

/** @property minute Minutes from the start of the recording */
data class ReportTimelineEntry(
    val minute: Double = 0.0,
    val topic: String = ""
)

/**
 * Meeting facts the summary is rendered with.
 *
 * @property title Session name (used when the model gives no title)
 * @property started Local start time, e.g. "2026-10-07 14:30"
 * @property date Local start date (YYYY-MM-DD); action items due on or after it get a chart bar
 * @property durationMillis Recording length
 */
data class MeetingInfo(
    val title: String,
    val started: String,
    val date: String,
    val durationMillis: Long
)

/**
 * A session's saved summary.
 *
 * @property brief Meeting brief the summary was written with, so regenerating it later
 *   uses the same agenda even after the user edited the brief for another meeting
 * @property reportJson The model's JSON answer; parsed again whenever the summary is shown
 * @property model Model that wrote it, e.g. "claude-haiku-5.5 (OpenRouter)"
 * @property generatedAt Unix time (ms)
 */
data class MeetingSummaryRecord(
    val sessionId: String,
    val brief: MeetingBrief,
    val reportJson: String,
    val model: String,
    val generatedAt: Long
)
