package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingReport

/**
 * Writes a [MeetingReport] in the schema the models return, so a merged on-device report
 * is stored the same way as a cloud one and read back with [MeetingReportParser].
 */
object MeetingReportJson {

    fun write(r: MeetingReport): String = obj(
        "title" to str(r.title),
        "overview" to str(r.overview),
        "agenda" to arr(r.agenda.map { a ->
            obj(
                "item" to str(a.item),
                "status" to str(a.status),
                "minutes" to num(a.minutes),
                "summary" to str(a.summary),
                "decisions" to strs(a.decisions),
                "open_questions" to strs(a.openQuestions)
            )
        }),
        "other_topics" to arr(r.otherTopics.map { t ->
            obj("topic" to str(t.topic), "minutes" to num(t.minutes), "summary" to str(t.summary))
        }),
        "decisions" to strs(r.decisions),
        "action_items" to arr(r.actionItems.map { a ->
            obj("owner" to str(a.owner), "task" to str(a.task), "due" to str(a.due), "for_me" to a.forMe.toString())
        }),
        "for_me" to obj(
            "commitments" to strs(r.forMe.commitments),
            "questions_asked" to arr(r.forMe.questionsAsked.map { q ->
                obj("question" to str(q.question), "answered" to str(q.answered), "note" to str(q.note))
            }),
            "follow_ups" to strs(r.forMe.followUps),
            "risks" to strs(r.forMe.risks),
            "prepare_next" to strs(r.forMe.prepareNext)
        ),
        "timeline" to arr(r.timeline.map { t -> obj("minute" to num(t.minute), "topic" to str(t.topic)) })
    )

    private fun obj(vararg fields: Pair<String, String>): String =
        fields.joinToString(",", "{", "}") { (k, v) -> "${str(k)}:$v" }

    private fun arr(items: List<String>): String = items.joinToString(",", "[", "]")

    private fun strs(items: List<String>): String = arr(items.map(::str))

    private fun num(value: Double): String =
        if (!value.isFinite()) "0" else if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()

    internal fun str(value: String): String = buildString(value.length + 2) {
        append('"')
        for (c in value) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
