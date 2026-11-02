package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.usecase.liveassist.LiveAssistPromptBuilder

/** A system + user prompt pair. */
data class ReportPrompt(val system: String, val user: String)

/**
 * Prompts for the end-of-meeting summary.
 *
 * Cloud models get the whole meeting and the full schema (ported from the desktop app).
 * The on-device model has a 4096-token context, so it reads the transcript in parts with a
 * smaller schema; the parts are merged in code and one short final call writes the overview.
 */
object MeetingReportPrompts {

    /** Same cap as Live Assist answers: ~150k tokens. */
    const val CLOUD_TRANSCRIPT_CHARS = LiveAssistPromptBuilder.CLOUD_TRANSCRIPT_CHARS

    private const val LOCAL_BRIEF_FIELD_CHARS = 400
    private const val LOCAL_AGENDA_CHARS = 800
    private const val LOCAL_REPLY_CHARS = 300
    private const val LOCAL_MAX_REPLIES = 3

    internal const val CLOUD_SCHEMA = """{
  "title": "short descriptive meeting title",
  "overview": "3-4 sentences: purpose, main outcomes, overall state",
  "agenda": [{"item": "agenda item exactly as in the brief", "status": "covered|partial|not_covered",
              "minutes": 0, "summary": "what was said", "decisions": ["..."], "open_questions": ["..."]}],
  "other_topics": [{"topic": "topic not on the agenda", "minutes": 0, "summary": "..."}],
  "decisions": ["every decision made"],
  "action_items": [{"owner": "name or 'Unassigned'", "task": "...", "due": "YYYY-MM-DD if a date was stated, else the stated text or empty", "for_me": true}],
  "for_me": {
    "commitments": ["what the user committed to, with deadlines"],
    "questions_asked": [{"question": "question put to the user", "answered": "yes|partly|no", "note": "what is still missing"}],
    "follow_ups": ["messages to send, people to check with"],
    "risks": ["risks to the user's work raised or implied"],
    "prepare_next": ["what to prepare for the next meeting"]
  },
  "timeline": [{"minute": 0, "topic": "what the discussion was about from this minute"}]
}"""

    internal const val LOCAL_SCHEMA = """{"title":"short title","overview":"1-2 sentences",
"agenda":[{"item":"agenda item as in the brief","status":"covered|partial|not_covered","summary":"...","decisions":[],"open_questions":[]}],
"other_topics":[{"topic":"...","summary":"..."}],
"decisions":[],
"action_items":[{"owner":"name or Unassigned","task":"...","due":"","for_me":false}],
"for_me":{"commitments":[],"questions_asked":[{"question":"...","answered":"yes|partly|no","note":""}],"follow_ups":[],"risks":[]}}"""

    fun cloud(
        info: MeetingInfo,
        brief: MeetingBrief,
        replies: List<LiveAssistReply>,
        topic: String?,
        transcript: String
    ): ReportPrompt {
        val system = "You turn meeting transcripts into structured reports for one participant, the user. " +
            "The transcript comes from speech recognition: no speaker labels, some words misheard.\n" +
            "Return ONLY one JSON object, no prose and no code fences, with exactly this shape:\n" +
            CLOUD_SCHEMA +
            "\nRules:\n" +
            "- Use only what the transcript and the user's brief support. Never invent names, " +
            "numbers, dates or decisions. Use empty arrays when there is nothing.\n" +
            "- agenda: one entry per agenda item from the brief, in order. If the brief has no " +
            "agenda, leave it empty and put the discussion in other_topics.\n" +
            "- minutes: estimate from the [mm:ss] timestamps; all minutes together should roughly " +
            "add up to the meeting length.\n" +
            "- for_me / action_items.for_me: from the user's point of view (their name is in the brief).\n" +
            "- timeline: 4-10 entries in time order.\n" +
            "- Write in the language of the meeting."

        val clipped = if (transcript.length > CLOUD_TRANSCRIPT_CHARS) {
            "(earlier part omitted for length)\n" + transcript.takeLast(CLOUD_TRANSCRIPT_CHARS)
        } else transcript

        val user = buildString {
            append("Meeting: ${info.title}\nStarted: ${info.started}\nLength: ${Math.round(info.durationMillis / 60_000.0)} minutes\n\n")
            appendBrief(brief, fieldLimit = Int.MAX_VALUE, agendaLimit = Int.MAX_VALUE)
            val shown = replies.filter { it.error == null && it.text.isNotBlank() }
            if (shown.isNotEmpty()) {
                append("Replies the assistant suggested to the user during the meeting:\n")
                shown.forEach { append("[${LiveAssistPromptBuilder.formatTime(it.atMillis)}] ${it.text.trim()}\n") }
                append('\n')
            }
            topic?.trim()?.takeIf { it.isNotEmpty() }?.let {
                append("Extra context from the user:\nMeeting topic: $it\n\n")
            }
            append("<transcript>\n").append(clipped).append("\n</transcript>")
        }
        return ReportPrompt(system, user)
    }

    /**
     * One part of the transcript for the on-device model.
     *
     * @param replies Answer-button replies given while this part was spoken
     */
    fun localChunk(
        brief: MeetingBrief,
        replies: List<LiveAssistReply>,
        topic: String?,
        transcriptPart: String,
        part: Int,
        parts: Int
    ): ReportPrompt {
        val system = buildString {
            append(
                "You extract facts from a meeting transcript for the user (speech recognition, no speaker " +
                    "labels, some words misheard). Return ONLY one JSON object, no other text:\n"
            )
            append(LOCAL_SCHEMA)
            append(
                "\nRules: use only facts from the transcript; never invent names, numbers or dates; use empty " +
                    "arrays when there is nothing. agenda: one entry per agenda item in the brief, in order " +
                    "(not_covered if this part does not discuss it). for_me and action_items.for_me are " +
                    "from the user's point of view. Write in the language of the meeting."
            )
        }
        val user = buildString {
            appendBrief(brief, fieldLimit = LOCAL_BRIEF_FIELD_CHARS, agendaLimit = LOCAL_AGENDA_CHARS)
            topic?.trim()?.takeIf { it.isNotEmpty() }?.let { append("Meeting topic: ${it.take(LOCAL_BRIEF_FIELD_CHARS)}\n\n") }
            val shown = replies.filter { it.error == null && it.text.isNotBlank() }.takeLast(LOCAL_MAX_REPLIES)
            if (shown.isNotEmpty()) {
                append("Replies suggested to the user during this part:\n")
                shown.forEach {
                    append("[${LiveAssistPromptBuilder.formatTime(it.atMillis)}] ${it.text.trim().take(LOCAL_REPLY_CHARS)}\n")
                }
                append('\n')
            }
            if (parts > 1) append("Transcript part $part of $parts:\n") else append("Transcript:\n")
            append(transcriptPart)
        }
        return ReportPrompt(system, user)
    }

    /** Final on-device call when the meeting was read in several parts: title and overview. */
    fun localOverview(partOverviews: List<String>, agendaSummary: String): ReportPrompt {
        val system = "You write a meeting title and overview from notes on its parts. Return ONLY one JSON " +
            "object: {\"title\":\"short descriptive meeting title\",\"overview\":\"3-4 sentences: purpose, " +
            "main outcomes, overall state\"}. Use only the notes. Write in the language of the notes."
        val user = buildString {
            partOverviews.forEachIndexed { i, overview -> append("Part ${i + 1}: ${overview.trim()}\n") }
            if (agendaSummary.isNotBlank()) append("\nAgenda status:\n").append(agendaSummary)
        }
        return ReportPrompt(system, user)
    }

    private fun StringBuilder.appendBrief(brief: MeetingBrief, fieldLimit: Int, agendaLimit: Int) {
        if (brief.isEmpty()) return
        append("<user_brief>\n")
        val names = brief.names()
        if (names.isNotEmpty()) append("Name: ${names.joinToString(" / ")}\n")
        listOf(
            Triple("Role", brief.role, fieldLimit),
            Triple("Agenda", brief.agenda, agendaLimit),
            Triple("Work status", brief.workStatus, fieldLimit),
            Triple("Notes", brief.notes, fieldLimit)
        ).forEach { (title, value, limit) ->
            if (value.isNotBlank()) append("$title:\n${value.trim().take(limit)}\n")
        }
        append("</user_brief>\n\n")
    }
}
