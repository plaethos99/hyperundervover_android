package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.ReportActionItem
import com.hearopilot.app.domain.model.ReportAgendaItem
import com.hearopilot.app.domain.model.ReportForMe
import com.hearopilot.app.domain.model.ReportQuestion
import com.hearopilot.app.domain.model.ReportTimelineEntry
import com.hearopilot.app.domain.model.ReportTopic
import com.hearopilot.app.domain.usecase.llm.InsightOutputParser

/** The model's answer could not be read as a report. */
class ReportParseException(message: String) : Exception(message)

/**
 * Reads the report JSON a model returned.
 *
 * Accepts a bare object, one wrapped in ```json fences, or one with stray text (or a
 * reasoning block) around it. Missing fields get defaults and loosely typed values are
 * coerced ("5" minutes, "true" for a boolean, a single string where a list was expected),
 * since small on-device models are not strict about types.
 */
object MeetingReportParser {

    /** Parses [text] into a report. */
    fun parse(text: String): MeetingReport = toReport(parseObject(extractJson(text)))

    /**
     * The JSON object inside [text]: from the first '{' to the last '}'.
     *
     * @throws ReportParseException when there is no object
     */
    fun extractJson(text: String): String {
        val cleaned = InsightOutputParser.stripThinkingBlock(text)
        val start = cleaned.indexOf('{')
        if (start < 0) throw ReportParseException("The model did not return JSON")
        val end = cleaned.lastIndexOf('}')
        if (end < start) throw ReportParseException("The model returned incomplete JSON")
        return cleaned.substring(start, end + 1)
    }

    internal fun parseObject(json: String): Map<String, Any?> {
        val value = try {
            MiniJson.parse(json)
        } catch (e: MiniJson.JsonParseException) {
            throw ReportParseException("Could not read the model's summary: ${e.message}")
        }
        @Suppress("UNCHECKED_CAST")
        return value as? Map<String, Any?> ?: throw ReportParseException("The model did not return a JSON object")
    }

    internal fun toReport(o: Map<String, Any?>): MeetingReport = MeetingReport(
        title = o.str("title"),
        overview = o.str("overview"),
        agenda = o.objects("agenda").map { a ->
            ReportAgendaItem(
                item = a.str("item"),
                status = normalizeStatus(a.str("status")),
                minutes = a.num("minutes"),
                summary = a.str("summary"),
                decisions = a.strings("decisions"),
                openQuestions = a.strings("open_questions")
            )
        },
        otherTopics = o.objects("other_topics").map { t ->
            ReportTopic(topic = t.str("topic"), minutes = t.num("minutes"), summary = t.str("summary"))
        },
        decisions = o.strings("decisions"),
        actionItems = o.objects("action_items").map { a ->
            ReportActionItem(owner = a.str("owner"), task = a.str("task"), due = a.str("due"), forMe = a.bool("for_me"))
        }.filter { it.task.isNotBlank() },
        forMe = o.obj("for_me").let { m ->
            ReportForMe(
                commitments = m.strings("commitments"),
                questionsAsked = m.objects("questions_asked").map { q ->
                    ReportQuestion(
                        question = q.str("question"),
                        answered = normalizeAnswered(q.str("answered")),
                        note = q.str("note")
                    )
                }.filter { it.question.isNotBlank() },
                followUps = m.strings("follow_ups"),
                risks = m.strings("risks"),
                prepareNext = m.strings("prepare_next")
            )
        },
        timeline = o.objects("timeline").map { t ->
            ReportTimelineEntry(minute = t.num("minute"), topic = t.str("topic"))
        }
    )

    private fun normalizeStatus(raw: String): String = when (raw.trim().lowercase().replace(' ', '_').replace('-', '_')) {
        "covered", "done", "yes" -> ReportAgendaItem.STATUS_COVERED
        "partial", "partly", "partially", "partially_covered" -> ReportAgendaItem.STATUS_PARTIAL
        else -> ReportAgendaItem.STATUS_NOT_COVERED
    }

    private fun normalizeAnswered(raw: String): String = when (raw.trim().lowercase()) {
        "yes", "true", "answered" -> "yes"
        "partly", "partial", "partially" -> "partly"
        else -> "no"
    }

    // ── Lenient field access ─────────────────────────────────────────────────

    private fun Map<String, Any?>.str(key: String): String = when (val v = this[key]) {
        is String -> v.trim()
        is Double -> if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        is Boolean -> v.toString()
        else -> ""
    }

    private fun Map<String, Any?>.num(key: String): Double {
        val v = when (val raw = this[key]) {
            is Double -> raw
            // "12", "12 min", "~12"
            is String -> Regex("""-?\d+(\.\d+)?""").find(raw)?.value?.toDoubleOrNull() ?: 0.0
            else -> 0.0
        }
        return if (v.isFinite() && v > 0) v else 0.0
    }

    private fun Map<String, Any?>.bool(key: String): Boolean = when (val v = this[key]) {
        is Boolean -> v
        is String -> v.trim().lowercase() in setOf("true", "yes", "1")
        is Double -> v != 0.0
        else -> false
    }

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.obj(key: String): Map<String, Any?> = this[key] as? Map<String, Any?> ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    private fun Map<String, Any?>.objects(key: String): List<Map<String, Any?>> = when (val v = this[key]) {
        is List<*> -> v.filterIsInstance<Map<*, *>>().map { it as Map<String, Any?> }
        is Map<*, *> -> listOf(v as Map<String, Any?>)
        else -> emptyList()
    }

    private fun Map<String, Any?>.strings(key: String): List<String> = when (val v = this[key]) {
        is List<*> -> v.mapNotNull { item ->
            when (item) {
                is String -> item
                is Double, is Boolean -> item.toString()
                else -> null
            }
        }
        is String -> listOf(v)
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }
}
