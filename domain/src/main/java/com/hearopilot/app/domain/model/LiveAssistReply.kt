package com.hearopilot.app.domain.model

/**
 * A reply produced by the Answer button during a recording.
 *
 * @property id Unique identifier for this reply
 * @property atMillis Recording time (ms from session start) when Answer was pressed
 * @property text Reply text streamed so far
 * @property source Model that produced the reply, e.g. "claude-haiku-5.5 (OpenRouter)"
 * @property isStreaming Whether tokens are still arriving
 * @property error Why the reply failed, null on success
 */
data class LiveAssistReply(
    val id: String,
    val atMillis: Long,
    val text: String = "",
    val source: String? = null,
    val isStreaming: Boolean = true,
    val error: String? = null
)

/**
 * A name mention detected in the live transcript.
 *
 * @property matched Which of the user's names matched
 * @property text The transcript line that mentioned them
 * @property timestamp Unix time (ms) of the transcript line
 */
data class NameMention(
    val matched: String,
    val text: String,
    val timestamp: Long
)
