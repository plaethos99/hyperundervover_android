package com.hearopilot.app.domain.assist

/** One message sent to a chat model, optionally with an image (base64, no data: prefix). */
data class AssistMessage(
    val role: Role,
    val text: String,
    val imageBase64: String? = null,
    val imageMime: String? = null
) {
    enum class Role { SYSTEM, USER, ASSISTANT }
}

/**
 * The desktop app's prompts, word for word. Stored as assets, generated from the desktop
 * sources by tools/sync-desktop-prompts.js. Never edit these copies by hand.
 *
 * @property system The built-in interview system prompt (src/lib/llm/systemPrompt.js)
 * @property vision VISION_INSTRUCTION from ModelRouter.js
 * @property searchDecision SEARCH_DECISION_PROMPT from ModelRouter.js
 * @property webNotes WEB_NOTES_PROMPT from ModelRouter.js
 * @property sessionAnalysis SESSION_ANALYSIS_PROMPT from session-transcript.service.js
 * @property resumeBlock The resume block from resumeContext.js, with {{RESUME}} for the resume
 */
data class DesktopPrompts(
    val system: String,
    val vision: String,
    val searchDecision: String,
    val webNotes: String,
    val sessionAnalysis: String,
    val resumeBlock: String
)

/** What the user set up for answers: the desktop's custom prompt, Resume and JD panels. */
data class AssistContext(
    val customPrompt: String = "",
    val resume: String = "",
    val jobDescription: String = "",
    val skillPrompt: String = "",
    val webSearch: Boolean = false
)

/** A web search result, from DeepSeek's search endpoint. */
data class WebResult(
    val title: String,
    val url: String,
    val siteName: String,
    val date: String?,
    val summary: String,
    val score: Double
)

/** Entry kinds of the session transcript, the same three as the desktop app. */
enum class TranscriptKind(val label: String) {
    QUESTION("QUESTION"),
    ANSWER("ANSWER SHOWN"),
    MY_ANSWER("MY ANSWER (spoken)")
}

data class TranscriptEntry(
    val kind: TranscriptKind,
    val text: String,
    val atMillis: Long,
    val fromImage: Boolean = false
)
