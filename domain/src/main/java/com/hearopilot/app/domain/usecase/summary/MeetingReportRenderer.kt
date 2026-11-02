package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.ReportActionItem
import com.hearopilot.app.domain.model.ReportAgendaItem
import com.hearopilot.app.domain.model.TranscriptionSegment
import com.hearopilot.app.domain.usecase.liveassist.LiveAssistPromptBuilder
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Renders a [MeetingReport] as Markdown (with Mermaid charts, for viewers that support
 * them) or as a standalone HTML page (charts as plain HTML, no scripts) for the in-app
 * view, sharing and printing to PDF.
 */
object MeetingReportRenderer {

    private const val MAX_LABEL_CHARS = 48

    /** "[mm:ss] text" lines, timed from the first segment. */
    fun transcriptText(segments: List<TranscriptionSegment>): String {
        val startMillis = segments.firstOrNull()?.timestamp ?: 0L
        return LiveAssistPromptBuilder.renderTranscript(segments, startMillis, Int.MAX_VALUE).first
    }

    // ── Markdown ─────────────────────────────────────────────────────────────

    fun markdown(
        info: MeetingInfo,
        brief: MeetingBrief,
        replies: List<LiveAssistReply>,
        data: MeetingReport,
        transcript: String
    ): String = buildString {
        append("# ").append(titleOf(info, data)).append("\n\n")
        append("*${info.started} · ${minutesOf(info)} min*")
        if (brief.name.isNotBlank()) append(" · *Report for ${brief.name.trim()}*")
        append("\n\n")

        if (data.overview.isNotBlank()) {
            append("## Overview\n\n").append(data.overview.trim()).append("\n\n")
        }

        if (data.agenda.isNotEmpty()) {
            append("## Agenda\n\n| # | Item | Status | Time |\n| --- | --- | --- | --- |\n")
            data.agenda.forEachIndexed { i, item ->
                append("| ${i + 1} | ${cell(item.item)} | ${statusBadge(item.status)} | ${item.minutes.roundToLong()} min |\n")
            }
            append('\n')
            data.agenda.forEachIndexed { i, item ->
                append("### ${i + 1}. ${item.item.trim()}\n\n")
                if (item.summary.isNotBlank()) append(item.summary.trim()).append("\n\n")
                if (item.decisions.isNotEmpty()) {
                    append("**Decided:**\n\n")
                    bulletList(item.decisions)
                    append('\n')
                }
                if (item.openQuestions.isNotEmpty()) {
                    append("**Still open:**\n\n")
                    bulletList(item.openQuestions)
                    append('\n')
                }
            }
        }

        if (data.otherTopics.isNotEmpty()) {
            append(if (data.agenda.isEmpty()) "## Discussion\n\n" else "## Other topics\n\n")
            for (topic in data.otherTopics) {
                append("### ${topic.topic.trim()}\n\n${topic.summary.trim()}\n\n")
            }
        }

        val pie = timePie(data)
        val timeline = timelineChart(data)
        if (pie != null || timeline != null) {
            append("## Where the time went\n\n")
            listOfNotNull(pie, timeline).forEach { append(it).append('\n') }
        }

        if (data.decisions.isNotEmpty()) {
            append("## Decisions\n\n")
            bulletList(data.decisions)
            append('\n')
        }

        if (data.actionItems.isNotEmpty()) {
            append("## Action items\n\n| Owner | Task | Due |\n| --- | --- | --- |\n")
            for (item in data.actionItems) {
                val owner = if (item.forMe) "**${cell(ownerOf(item))} (you)**" else cell(ownerOf(item))
                append("| $owner | ${cell(item.task)} | ${cell(item.due)} |\n")
            }
            append('\n')
            actionGantt(data, info.date)?.let { append(it).append('\n') }
        }

        val me = data.forMe
        if (!me.isEmpty()) {
            append("## For you\n\n")
            listSection("What you committed to", me.commitments)
            if (me.questionsAsked.isNotEmpty()) {
                append("### Questions you were asked\n\n| Question | Answered | Note |\n| --- | --- | --- |\n")
                for (q in me.questionsAsked) {
                    append("| ${cell(q.question)} | ${answeredBadge(q.answered)} | ${cell(q.note)} |\n")
                }
                append('\n')
            }
            listSection("Suggested follow-ups", me.followUps)
            listSection("Risks to your work", me.risks)
            listSection("Prepare for next time", me.prepareNext)
        }

        val shownReplies = usableReplies(replies)
        if (shownReplies.isNotEmpty()) {
            append("## Replies you were given\n\n")
            for (reply in shownReplies) {
                append("**${LiveAssistPromptBuilder.formatTime(reply.atMillis)} · Answer**\n\n")
                reply.text.trim().lines().forEach { append("> ").append(it).append('\n') }
                append('\n')
            }
        }

        if (transcript.isNotBlank()) {
            append("## Full transcript\n\n<details>\n<summary>Show transcript</summary>\n\n")
            transcript.lines().forEach { append(it).append("  \n") }
            append("\n</details>\n")
        }
    }

    private fun StringBuilder.bulletList(items: List<String>) {
        items.filter { it.isNotBlank() }.forEach { append("- ").append(it.trim()).append('\n') }
    }

    private fun StringBuilder.listSection(heading: String, items: List<String>) {
        if (items.isEmpty()) return
        append("### $heading\n\n")
        bulletList(items)
        append('\n')
    }

    // ── Mermaid charts ───────────────────────────────────────────────────────

    internal fun timePie(data: MeetingReport): String? {
        val slices = timeSlices(data)
        if (slices.size < 2) return null
        return buildString {
            append("```mermaid\npie showData title Minutes per topic\n")
            for ((label, minutes) in slices) append("    \"$label\" : ${formatMinutes(minutes)}\n")
            append("```\n")
        }
    }

    internal fun timelineChart(data: MeetingReport): String? {
        val entries = timelineEntries(data)
        if (entries.size < 2) return null
        return buildString {
            append("```mermaid\ntimeline\n    title How the meeting went\n")
            // Timeline periods can't contain ':' so "05:30" is written "min 5".
            for ((minute, topic) in entries) append("    min $minute : $topic\n")
            append("```\n")
        }
    }

    internal fun actionGantt(data: MeetingReport, meetingDate: String): String? {
        if (!isIsoDate(meetingDate)) return null
        val dated = data.actionItems.filter { isIsoDate(it.due.trim()) && it.due.trim() >= meetingDate }
        if (dated.isEmpty()) return null
        return buildString {
            append("```mermaid\ngantt\n    title Action items by due date\n    dateFormat YYYY-MM-DD\n    axisFormat %b %d\n")
            for ((section, mine) in listOf("For me" to true, "Others" to false)) {
                val items = dated.filter { it.forMe == mine }
                if (items.isEmpty()) continue
                append("    section $section\n")
                for (item in items) {
                    val due = item.due.trim()
                    // A task due on the meeting day still needs a visible bar.
                    val span = if (due == meetingDate) "1d" else due
                    append("    ${chartLabel(item.task)} : $meetingDate, $span\n")
                }
            }
            append("```\n")
        }
    }

    /** Agenda items and other topics with at least half a minute, rounded to 0.1 min. */
    private fun timeSlices(data: MeetingReport): List<Pair<String, Double>> =
        (data.agenda.map { it.item to it.minutes } + data.otherTopics.map { it.topic to it.minutes })
            .filter { (_, m) -> m.isFinite() && m >= 0.5 }
            .map { (label, m) -> chartLabel(label) to (m * 10).roundToLong() / 10.0 }

    private fun timelineEntries(data: MeetingReport): List<Pair<Long, String>> =
        data.timeline
            .filter { it.minute.isFinite() && it.topic.isNotBlank() }
            .sortedBy { it.minute }
            .map { floor(it.minute.coerceAtLeast(0.0)).toLong() to chartLabel(it.topic) }

    /** Mermaid labels: no characters that end a label or start syntax. */
    internal fun chartLabel(text: String): String {
        val cleaned = text.map { if (it in "\":;#[]{}()<>|`\n\r") ' ' else it }.joinToString("")
        val collapsed = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return when {
            collapsed.isEmpty() -> "Untitled"
            collapsed.length > MAX_LABEL_CHARS -> collapsed.take(MAX_LABEL_CHARS - 1).trimEnd() + "…"
            else -> collapsed
        }
    }

    internal fun isIsoDate(s: String): Boolean =
        s.length == 10 && s.withIndex().all { (i, c) -> if (i == 4 || i == 7) c == '-' else c.isDigit() }

    // ── HTML ─────────────────────────────────────────────────────────────────

    /** A standalone page: no scripts, no network; light/dark aware, always light when printed. */
    fun html(
        info: MeetingInfo,
        brief: MeetingBrief,
        replies: List<LiveAssistReply>,
        data: MeetingReport,
        transcript: String
    ): String = buildString {
        val title = titleOf(info, data)
        append("<!doctype html><html><head><meta charset=\"utf-8\">")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        append("<title>").append(esc(title)).append(" – Meeting summary</title>")
        append("<style>").append(REPORT_CSS).append("</style></head><body>")

        append("<h1>").append(esc(title)).append("</h1>")
        append("<p class=\"meta\">").append(esc("${info.started} · ${minutesOf(info)} min"))
        if (brief.name.isNotBlank()) append(" · Report for ").append(esc(brief.name.trim()))
        append("</p>")

        if (data.overview.isNotBlank()) {
            append("<h2>Overview</h2>").append(paragraphs(data.overview))
        }

        if (data.agenda.isNotEmpty()) {
            append("<h2>Agenda</h2><table><tr><th>#</th><th>Item</th><th>Status</th><th>Time</th></tr>")
            data.agenda.forEachIndexed { i, item ->
                append("<tr><td>${i + 1}</td><td>${esc(item.item)}</td>")
                append("<td class=\"status ${esc(item.status)}\">${esc(statusBadge(item.status))}</td>")
                append("<td>${item.minutes.roundToLong()} min</td></tr>")
            }
            append("</table>")
            data.agenda.forEachIndexed { i, item ->
                append("<h3>${i + 1}. ${esc(item.item)}</h3>")
                if (item.summary.isNotBlank()) append(paragraphs(item.summary))
                if (item.decisions.isNotEmpty()) append("<p><strong>Decided:</strong></p>").append(htmlList(item.decisions))
                if (item.openQuestions.isNotEmpty()) append("<p><strong>Still open:</strong></p>").append(htmlList(item.openQuestions))
            }
        }

        if (data.otherTopics.isNotEmpty()) {
            append(if (data.agenda.isEmpty()) "<h2>Discussion</h2>" else "<h2>Other topics</h2>")
            for (topic in data.otherTopics) {
                append("<h3>${esc(topic.topic)}</h3>").append(paragraphs(topic.summary))
            }
        }

        val slices = timeSlices(data)
        val entries = timelineEntries(data)
        if (slices.size >= 2 || entries.size >= 2) {
            append("<h2>Where the time went</h2>")
            if (slices.size >= 2) {
                val max = slices.maxOf { it.second }
                append("<div class=\"bars\">")
                for ((label, minutes) in slices) {
                    val pct = (minutes / max * 100).coerceIn(2.0, 100.0)
                    append("<div class=\"bar-row\"><span class=\"bar-label\">${esc(label)}</span>")
                    append("<span class=\"bar-track\"><span class=\"bar\" style=\"width:${"%.1f".format(java.util.Locale.ROOT, pct)}%\"></span></span>")
                    append("<span class=\"bar-value\">${formatMinutes(minutes)} min</span></div>")
                }
                append("</div>")
            }
            if (entries.size >= 2) {
                append("<ol class=\"timeline\">")
                for ((minute, topic) in entries) {
                    append("<li><span class=\"minute\">min $minute</span> ${esc(topic)}</li>")
                }
                append("</ol>")
            }
        }

        if (data.decisions.isNotEmpty()) append("<h2>Decisions</h2>").append(htmlList(data.decisions))

        if (data.actionItems.isNotEmpty()) {
            append("<h2>Action items</h2><table><tr><th>Owner</th><th>Task</th><th>Due</th></tr>")
            for (item in data.actionItems) {
                val owner = if (item.forMe) "<strong>${esc(ownerOf(item))} (you)</strong>" else esc(ownerOf(item))
                append("<tr${if (item.forMe) " class=\"mine\"" else ""}><td>$owner</td><td>${esc(item.task)}</td><td>${esc(item.due)}</td></tr>")
            }
            append("</table>")
        }

        val me = data.forMe
        if (!me.isEmpty()) {
            append("<h2>For you</h2>")
            htmlSection("What you committed to", me.commitments)
            if (me.questionsAsked.isNotEmpty()) {
                append("<h3>Questions you were asked</h3><table><tr><th>Question</th><th>Answered</th><th>Note</th></tr>")
                for (q in me.questionsAsked) {
                    append("<tr><td>${esc(q.question)}</td><td>${esc(answeredBadge(q.answered))}</td><td>${esc(q.note)}</td></tr>")
                }
                append("</table>")
            }
            htmlSection("Suggested follow-ups", me.followUps)
            htmlSection("Risks to your work", me.risks)
            htmlSection("Prepare for next time", me.prepareNext)
        }

        val shownReplies = usableReplies(replies)
        if (shownReplies.isNotEmpty()) {
            append("<h2>Replies you were given</h2>")
            for (reply in shownReplies) {
                append("<p><strong>${LiveAssistPromptBuilder.formatTime(reply.atMillis)} · Answer</strong></p>")
                append("<blockquote>").append(esc(reply.text.trim()).replace("\n", "<br>")).append("</blockquote>")
            }
        }

        if (transcript.isNotBlank()) {
            append("<h2>Full transcript</h2><details><summary>Show transcript</summary><div class=\"transcript\">")
            append(esc(transcript.trim()).replace("\n", "<br>"))
            append("</div></details>")
        }
        append("</body></html>")
    }

    private fun StringBuilder.htmlSection(heading: String, items: List<String>) {
        if (items.isEmpty()) return
        append("<h3>").append(esc(heading)).append("</h3>").append(htmlList(items))
    }

    private fun htmlList(items: List<String>): String =
        items.filter { it.isNotBlank() }.joinToString("", "<ul>", "</ul>") { "<li>${esc(it.trim())}</li>" }

    private fun paragraphs(text: String): String =
        text.trim().split(Regex("\\n\\s*\\n")).joinToString("") { "<p>${esc(it.trim()).replace("\n", "<br>")}</p>" }

    internal fun esc(text: String): String = buildString(text.length) {
        for (c in text) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&#39;")
            else -> append(c)
        }
    }

    private const val REPORT_CSS = """
:root{--fg:#111827;--muted:#4b5563;--line:#e5e7eb;--head:#f9fafb;--quote:#f8fafc;--accent:#2563eb;--bar:#6366f1;--mine:#eef2ff;--bg:#ffffff}
@media (prefers-color-scheme: dark){:root{--fg:#e5e7eb;--muted:#9ca3af;--line:#374151;--head:#1f2937;--quote:#111827;--accent:#93c5fd;--bar:#818cf8;--mine:#1e1b4b;--bg:#121212}}
body{font-family:-apple-system,"Segoe UI",Roboto,Helvetica,Arial,sans-serif;color:var(--fg);background:var(--bg);max-width:860px;margin:24px auto;padding:0 16px;line-height:1.55;word-wrap:break-word}
h1{font-size:1.6em;margin-bottom:.2em}h2{border-bottom:1px solid var(--line);padding-bottom:.2em;margin-top:1.6em}
.meta{color:var(--muted);font-style:italic;margin-top:0}
table{border-collapse:collapse;width:100%;margin:1em 0}th,td{border:1px solid var(--line);padding:6px 10px;text-align:left;vertical-align:top}
th{background:var(--head)}tr.mine td{background:var(--mine)}
blockquote{border-left:3px solid #93c5fd;margin:0 0 1em;padding:.2em 1em;color:var(--muted);background:var(--quote)}
.bars{margin:1em 0}.bar-row{display:flex;align-items:center;gap:8px;margin:6px 0}
.bar-label{flex:0 0 38%;font-size:.9em}.bar-track{flex:1;background:var(--head);border-radius:4px;height:14px}
.bar{display:block;height:14px;border-radius:4px;background:var(--bar)}.bar-value{flex:0 0 auto;font-size:.85em;color:var(--muted)}
.timeline{padding-left:1.2em}.timeline .minute{display:inline-block;min-width:4.5em;color:var(--muted);font-variant-numeric:tabular-nums}
details summary{cursor:pointer;color:var(--accent)}.transcript{font-size:.9em;color:var(--muted)}
@media print{:root{--fg:#111827;--muted:#4b5563;--line:#e5e7eb;--head:#f9fafb;--quote:#f8fafc;--bar:#6366f1;--mine:#eef2ff;--bg:#ffffff}
body{margin:0;max-width:none}h2{break-after:avoid}table,.bars{break-inside:avoid}details>*{display:block}}
"""

    // ── Shared helpers ───────────────────────────────────────────────────────

    private fun titleOf(info: MeetingInfo, data: MeetingReport): String =
        data.title.trim().ifEmpty { info.title.trim() }.ifEmpty { "Meeting summary" }

    private fun minutesOf(info: MeetingInfo): Long = (info.durationMillis / 60_000.0).roundToLong().coerceAtLeast(1)

    private fun ownerOf(item: ReportActionItem): String = item.owner.trim().ifEmpty { "Unassigned" }

    private fun usableReplies(replies: List<LiveAssistReply>): List<LiveAssistReply> =
        replies.filter { it.error == null && it.text.isNotBlank() }.sortedBy { it.atMillis }

    /** Table cells: keep on one line and don't break the table. */
    private fun cell(text: String): String = text.replace('|', '/').replace('\n', ' ').replace('\r', ' ').trim()

    private fun statusBadge(status: String): String = when (status) {
        ReportAgendaItem.STATUS_COVERED -> "✅ Covered"
        ReportAgendaItem.STATUS_PARTIAL -> "🔵 Partly"
        else -> "⚪ Not covered"
    }

    private fun answeredBadge(answered: String): String = when (answered) {
        "yes" -> "✅ Yes"
        "partly" -> "🔵 Partly"
        else -> "⚪ No"
    }

    private fun formatMinutes(minutes: Double): String =
        if (minutes % 1.0 == 0.0) minutes.toLong().toString() else minutes.toString()
}
