package com.hearopilot.app.domain.assist

/**
 * Builds system prompts and user messages the same way the desktop app does:
 * custom prompt if saved, otherwise the built-in prompt, then the resume block on the end.
 */
object AssistPrompts {

    private const val RESUME_MARK = "{{RESUME}}"

    private const val CAMERA_LINE =
        "This is a photo taken with a phone camera; ignore glare, perspective and the device bezel."

    /** Desktop withResumeContext(): the prompt unchanged, plus the block when a resume is saved. */
    fun withResume(prompts: DesktopPrompts, systemPrompt: String?, resume: String): String? {
        val clean = resume.trim()
        if (clean.isEmpty()) return systemPrompt
        val block = prompts.resumeBlock.replace(RESUME_MARK, clean)
        return if (systemPrompt.isNullOrEmpty()) block else "$systemPrompt\n\n$block"
    }

    /** The system prompt for voice and typed interview answers. */
    fun interviewSystem(prompts: DesktopPrompts, context: AssistContext): String {
        val base = context.customPrompt.trim().ifEmpty { prompts.system }
        val withSkill = if (context.skillPrompt.isBlank()) base else "$base\n\n${context.skillPrompt.trim()}"
        return withResume(prompts, withSkill, context.resume).orEmpty()
    }

    /** AI chat and screenshots send no persona on desktop, only the resume block if there is one. */
    fun plainSystem(prompts: DesktopPrompts, context: AssistContext): String? =
        withResume(prompts, null, context.resume)

    /**
     * Desktop buildPromptWithJD(). The "30 years" line is left out when a resume is loaded,
     * because the resume block says years of experience come from the resume.
     */
    fun withJobDescription(text: String, context: AssistContext): String {
        val jd = context.jobDescription.trim()
        if (jd.isEmpty()) return text
        return buildString {
            append("JOB DESCRIPTION CONTEXT:\n").append(jd).append("\n\n---\n\n")
            if (context.resume.isBlank()) {
                append("IMPORTANT: You are responding as a candidate with 30 years of experience who perfectly matches this job description. ")
            }
            append("Tailor your response to the specific technologies, requirements, and responsibilities mentioned in the JD.\n\n")
            append("Current question: ").append(text)
        }
    }

    /** The instruction sent with an image, as in ModelRouter.analyzeScreenshot(). */
    fun visionInstruction(
        prompts: DesktopPrompts,
        context: AssistContext,
        userPrompt: String,
        fromCamera: Boolean
    ): String {
        val task = if (fromCamera) "${prompts.vision}\n\n$CAMERA_LINE" else prompts.vision
        val text = if (userPrompt.isNotBlank()) "User Context: ${userPrompt.trim()}\n\nTask: $task" else task
        val jd = context.jobDescription.trim()
        return if (jd.isEmpty()) text else "$text\n\nJOB DESCRIPTION CONTEXT:\n$jd"
    }

    /** Short prompt for the on-device model: the full prompt does not fit its 4096-token context. */
    fun localSystem(context: AssistContext): String = buildString {
        append(
            "You help the user answer a live interview question. Answer in first person, in plain " +
                "simple English. Give 2-3 short sentences that answer the question, then up to 3 " +
                "'-' bullets with the key technical details. Never invent facts."
        )
        context.resume.trim().takeIf { it.isNotEmpty() }?.let {
            append("\n\nThe user's resume:\n").append(it.take(LOCAL_RESUME_CHARS))
        }
    }

    private const val LOCAL_RESUME_CHARS = 2_000
}

/** The desktop's isTranscriptJunk(): drops Whisper hallucinations and non-speech. */
object JunkFilter {
    private val HALLUCINATIONS = setOf(
        "thank you.", "thank you", "uh-huh.", "uh-huh",
        "thanks for watching.", "thanks for watching", "bye.",
        "subtitles", "subtitles by", "you", "i", ".", "...", "ok.", "ok"
    )
    private val ONLY_PUNCTUATION = Regex("^[\\s.?!,;:]+$")

    fun isJunk(text: String?): Boolean {
        if (text == null) return true
        val clean = text.trim().lowercase()
        return clean.length < 3 || clean in HALLUCINATIONS || ONLY_PUNCTUATION.matches(clean)
    }
}

/** One labelled part of an answer, for showing it as blocks like the desktop response window. */
data class AnswerSection(val title: String?, val body: String)

object AnswerSections {
    private val LABELS = listOf("SHORT ANSWER", "🔍 DETAILED ANALYSIS", "✅ CLOSING REMARKS")
    private const val WEB_RULE = "---"

    /** Splits on the three desktop labels. Text before the first label has no title. */
    fun split(answer: String): List<AnswerSection> {
        val sections = mutableListOf<AnswerSection>()
        var title: String? = null
        val body = StringBuilder()
        fun close() {
            val text = body.toString().trim()
            if (text.isNotEmpty() || title != null) sections += AnswerSection(title, text)
            body.clear()
        }
        for (line in answer.lines()) {
            val trimmed = line.trim().trim('*', '#', ' ')
            val label = LABELS.firstOrNull { it.equals(trimmed, ignoreCase = true) }
            when {
                label != null -> { close(); title = label }
                line.trim() == WEB_RULE -> { close(); title = null }
                else -> body.append(line).append('\n')
            }
        }
        close()
        return sections
    }
}

/** The desktop session transcript's plain-text layout, used for analysis and export. */
object TranscriptText {
    private const val MAX_CHARS = 400_000

    private fun stamp(millis: Long): String =
        java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(millis), java.time.ZoneId.systemDefault())
            .withNano(0).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))

    /** For the analysis model: keeps the newest part if a session is extremely long. */
    fun forAnalysis(entries: List<TranscriptEntry>): String {
        val text = entries.joinToString("\n\n") { "[${stamp(it.atMillis)}] ${it.kind.label}\n${it.text}" }
        return if (text.length > MAX_CHARS) text.substring(text.length - MAX_CHARS) else text
    }

    /** For export: the same layout as the desktop's session-*.txt files. */
    fun forExport(title: String, entries: List<TranscriptEntry>, analysis: String?): String = buildString {
        append("HyperUndercover session - ").append(title).append('\n').append("=".repeat(60)).append('\n')
        entries.forEach { e ->
            append(if (e.kind == TranscriptKind.QUESTION) "\n${"-".repeat(60)}\n" else "\n")
            val label = if (e.kind == TranscriptKind.QUESTION && e.fromImage) "QUESTION (screenshot)" else e.kind.label
            append("[${stamp(e.atMillis)}] ").append(label).append('\n').append(e.text).append('\n')
        }
        if (!analysis.isNullOrBlank()) {
            append("\n").append("=".repeat(60)).append("\nSession analysis\n\n").append(analysis.trim()).append('\n')
        }
    }
}
