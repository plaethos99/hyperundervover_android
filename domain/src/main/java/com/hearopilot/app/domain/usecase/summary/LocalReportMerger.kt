package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.ReportAgendaItem
import com.hearopilot.app.domain.model.ReportForMe
import com.hearopilot.app.domain.model.ReportTopic

/**
 * Merges the per-part reports the on-device model wrote into one report.
 *
 * Done in code rather than by the model: several parts' JSON would not fit in a 4096-token
 * context, and a deterministic merge cannot drop or invent items.
 */
object LocalReportMerger {

    /**
     * @param agendaItems Agenda items from the brief. When present, the result has exactly these
     *   items in this order (items the model named that match none of them become other topics).
     */
    fun merge(parts: List<MeetingReport>, agendaItems: List<String>): MeetingReport {
        val agenda = LinkedHashMap<String, ReportAgendaItem>()
        val extraTopics = mutableListOf<ReportTopic>()

        agendaItems.forEach { agenda[key(it)] = ReportAgendaItem(item = it) }
        for (part in parts) {
            for (item in part.agenda) {
                if (item.item.isBlank()) continue
                val target = if (agendaItems.isEmpty()) key(item.item) else matchAgenda(item.item, agendaItems)
                if (target == null) {
                    // Not on the agenda: keep it, unless the model only said it wasn't discussed.
                    if (item.status != ReportAgendaItem.STATUS_NOT_COVERED || item.summary.isNotBlank()) {
                        extraTopics += ReportTopic(topic = item.item, summary = item.summary)
                    }
                    continue
                }
                val existing = agenda[target]
                agenda[target] = if (existing == null) item else mergeAgendaItem(existing, item)
            }
        }

        return MeetingReport(
            agenda = agenda.values.toList(),
            otherTopics = mergeTopics(parts.flatMap { it.otherTopics } + extraTopics),
            decisions = distinct(parts.flatMap { it.decisions }),
            actionItems = parts.flatMap { it.actionItems }
                .filter { it.task.isNotBlank() }
                .distinctBy { key(it.task) },
            forMe = ReportForMe(
                commitments = distinct(parts.flatMap { it.forMe.commitments }),
                questionsAsked = parts.flatMap { it.forMe.questionsAsked }.distinctBy { key(it.question) },
                followUps = distinct(parts.flatMap { it.forMe.followUps }),
                risks = distinct(parts.flatMap { it.forMe.risks }),
                prepareNext = distinct(parts.flatMap { it.forMe.prepareNext })
            )
        )
    }

    /** One line per agenda item ("Item: covered"), for the final overview prompt. */
    fun agendaStatusLines(report: MeetingReport): String =
        report.agenda.joinToString("") { "- ${it.item}: ${it.status.replace('_', ' ')}\n" }

    private fun mergeAgendaItem(a: ReportAgendaItem, b: ReportAgendaItem): ReportAgendaItem = a.copy(
        status = if (rank(b.status) > rank(a.status)) b.status else a.status,
        minutes = a.minutes + b.minutes,
        summary = listOf(a.summary, b.summary).filter { it.isNotBlank() }.joinToString(" "),
        decisions = distinct(a.decisions + b.decisions),
        openQuestions = distinct(a.openQuestions + b.openQuestions)
    )

    private fun mergeTopics(topics: List<ReportTopic>): List<ReportTopic> {
        val merged = LinkedHashMap<String, ReportTopic>()
        for (t in topics) {
            if (t.topic.isBlank()) continue
            val k = key(t.topic)
            val existing = merged[k]
            merged[k] = if (existing == null) t else existing.copy(
                minutes = existing.minutes + t.minutes,
                summary = listOf(existing.summary, t.summary).filter { it.isNotBlank() }.joinToString(" ")
            )
        }
        return merged.values.toList()
    }

    private fun rank(status: String) = when (status) {
        ReportAgendaItem.STATUS_COVERED -> 2
        ReportAgendaItem.STATUS_PARTIAL -> 1
        else -> 0
    }

    /** The brief item [name] refers to: same text, or one contains the other. */
    private fun matchAgenda(name: String, agendaItems: List<String>): String? {
        val k = key(name)
        if (k.isEmpty()) return null
        agendaItems.firstOrNull { key(it) == k }?.let { return key(it) }
        return agendaItems.firstOrNull { val a = key(it); a.isNotEmpty() && (a.contains(k) || k.contains(a)) }
            ?.let { key(it) }
    }

    private fun distinct(items: List<String>): List<String> =
        items.filter { it.isNotBlank() }.distinctBy { key(it) }

    /** Case-, punctuation- and list-marker-insensitive key. */
    internal fun key(text: String): String =
        com.hearopilot.app.domain.model.MeetingBrief.stripListMarker(text.trim())
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
}
