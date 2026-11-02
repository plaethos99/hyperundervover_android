package com.hearopilot.app.domain.usecase.liveassist

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.TranscriptionSegment

/**
 * A prompt for one Answer press.
 *
 * @property system Instructions plus the meeting brief
 * @property stablePrefix Leading part of [user] (meeting + transcript) that only grows at the
 *   end between presses, so cloud providers can reuse their prompt cache
 * @property user Full user message
 */
data class LiveAssistPrompt(
    val system: String,
    val stablePrefix: String,
    val user: String
)

/**
 * Builds Answer-button prompts. The system prompt (with the brief) and the transcript come
 * first; everything that changes per press comes after.
 *
 * Two budgets: cloud models get (almost) the whole meeting; the on-device model has a
 * 4096-token context, so it gets a compact prompt and only the most recent minutes.
 */
object LiveAssistPromptBuilder {

    /** ~150k tokens: keeps cloud input costs bounded for very long meetings. */
    const val CLOUD_TRANSCRIPT_CHARS = 600_000

    /** ~1.5k tokens: leaves room for the system prompt and the reply in a 4096 context. */
    const val LOCAL_TRANSCRIPT_CHARS = 6_000

    /** Brief fields are clipped for the on-device model so the transcript still fits. */
    private const val LOCAL_BRIEF_FIELD_CHARS = 600

    private const val MAX_PREVIOUS_REPLIES = 5
    private const val MAX_PREVIOUS_REPLY_CHARS = 800

    fun buildCloud(
        brief: MeetingBrief,
        meetingName: String?,
        segments: List<TranscriptionSegment>,
        startMillis: Long,
        previous: List<LiveAssistReply>,
        guidance: String = ""
    ): LiveAssistPrompt {
        val system = buildString {
            append(
                "You are HyperUndercover Live Assist. The user is in a meeting right now and reads your reply " +
                    "while the meeting continues, often to say it out loud.\n" +
                    "You receive the transcript so far. It comes from speech recognition: there are no " +
                    "speaker labels, people talk over each other, and some words are misheard or garbled.\n" +
                    "Rules:\n" +
                    "- Ground everything in the transcript and the user's brief below. If neither covers " +
                    "something, say so in a few words; mark anything from general knowledge as such.\n" +
                    "- Never invent what someone said, numbers, dates, progress or commitments.\n" +
                    "- Be brief and scannable. Plain text only; simple '-' bullets are fine. No headings or tables.\n" +
                    "- Reply in the language of the meeting unless the user writes in another language."
            )
            appendBrief(brief, fieldLimit = Int.MAX_VALUE)
        }

        val (transcript, truncated) = renderTranscript(segments, startMillis, CLOUD_TRANSCRIPT_CHARS)
        val stable = buildString {
            meetingName?.trim()?.takeIf { it.isNotEmpty() }?.let { append("Meeting: $it\n") }
            append("Transcript so far ([mm:ss] from the start of the recording):\n")
            if (truncated) append("(earlier part omitted for length)\n")
            append("<transcript>\n").append(transcript).append("\n</transcript>\n\n")
        }

        val user = buildString {
            append(stable)
            val earlier = renderPreviousReplies(previous)
            if (earlier.isNotEmpty()) {
                append(
                    "Replies already shown to the user in this meeting (build on these; don't repeat " +
                        "them unless the same thing is asked again):\n"
                )
                append(earlier).append('\n')
            }
            append(
                "The user just pressed Answer: they need something to say right now.\n" +
                    "1. Find the most recent question, request or point the user should respond to, " +
                    "near the end of the transcript: addressed to them by name, to \"you\", or to the " +
                    "group. Look through crosstalk and garbled words.\n" +
                    "2. Write what the user can say now: first person, 2-4 natural spoken sentences, " +
                    "using facts from their brief (progress, numbers, dates, blockers).\n" +
                    "3. Then up to 3 short '-' bullets with the key facts to mention.\n" +
                    "If several questions came at once, answer the most recent or most important " +
                    "first and add one line on each other one. If the transcript is too unclear to " +
                    "tell what was asked, say so in a few words and give one short clarifying line " +
                    "the user can say. If the meeting moved on since an earlier reply, answer the new " +
                    "point."
            )
            guidance.trim().takeIf { it.isNotEmpty() }?.let { append("\nExtra guidance from the user: $it") }
        }
        return LiveAssistPrompt(system = system, stablePrefix = stable, user = user)
    }

    fun buildLocal(
        brief: MeetingBrief,
        segments: List<TranscriptionSegment>,
        startMillis: Long
    ): LiveAssistPrompt {
        val system = buildString {
            append(
                "You help the user answer in a live meeting. Read the recent transcript (speech " +
                    "recognition, no speaker labels, some words misheard). Find the latest question " +
                    "aimed at the user or the group and write what the user can say now: first person, " +
                    "2-3 short spoken sentences, then up to 3 '-' bullets with key facts. Use only facts " +
                    "from the transcript and the brief. Never invent numbers, dates or commitments. " +
                    "Plain text. Reply in the language of the meeting."
            )
            appendBrief(brief, fieldLimit = LOCAL_BRIEF_FIELD_CHARS)
        }
        val (transcript, _) = renderTranscript(segments, startMillis, LOCAL_TRANSCRIPT_CHARS)
        val user = "Recent transcript:\n$transcript\n\nWhat should I say now?"
        return LiveAssistPrompt(system = system, stablePrefix = "", user = user)
    }

    private fun StringBuilder.appendBrief(brief: MeetingBrief, fieldLimit: Int) {
        if (brief.isEmpty()) return
        append("\n\n<user_brief>\n")
        val names = brief.names()
        if (names.isNotEmpty()) append("Name: ${names.joinToString(" / ")}\n")
        listOf(
            "Role" to brief.role,
            "Meeting agenda" to brief.agenda,
            "What I'm working on and progress" to brief.workStatus,
            "Notes" to brief.notes
        ).forEach { (title, value) ->
            if (value.isNotBlank()) append("$title:\n${value.take(fieldLimit)}\n")
        }
        append("</user_brief>\nWhen speaking for the user, use their brief as their own knowledge.")
    }

    internal fun formatTime(offsetMillis: Long): String {
        val total = (offsetMillis / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total / 60) % 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    /** Renders transcript lines, keeping the most recent ones if over [maxChars]. */
    internal fun renderTranscript(
        segments: List<TranscriptionSegment>,
        startMillis: Long,
        maxChars: Int
    ): Pair<String, Boolean> {
        val rendered = segments
            .filter { it.text.isNotBlank() }
            .map { "[${formatTime(it.timestamp - startMillis)}] ${it.text.trim()}" }
        var total = 0
        var firstKept = rendered.size
        for (i in rendered.indices.reversed()) {
            if (total + rendered[i].length + 1 > maxChars) break
            total += rendered[i].length + 1
            firstKept = i
        }
        return rendered.subList(firstKept, rendered.size).joinToString("\n") to (firstKept > 0)
    }

    private fun renderPreviousReplies(previous: List<LiveAssistReply>): String =
        previous.filter { it.error == null && it.text.isNotBlank() }
            .takeLast(MAX_PREVIOUS_REPLIES)
            .joinToString("") { reply ->
                "[${formatTime(reply.atMillis)}] (Answer button) ${reply.text.trim().take(MAX_PREVIOUS_REPLY_CHARS)}\n"
            }
}
