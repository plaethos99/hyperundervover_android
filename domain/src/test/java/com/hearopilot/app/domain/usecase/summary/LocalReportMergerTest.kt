package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.ReportActionItem
import com.hearopilot.app.domain.model.ReportAgendaItem
import com.hearopilot.app.domain.model.ReportForMe
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalReportMergerTest {

    @Test
    fun `agenda follows the brief and keeps the best status`() {
        val part1 = MeetingReport(
            agenda = listOf(
                ReportAgendaItem(item = "q3 Rollout", status = "partial", summary = "Started.", decisions = listOf("Ship Oct 20")),
                ReportAgendaItem(item = "Budget", status = "covered", summary = "Approved.")
            ),
            decisions = listOf("Ship Oct 20"),
            actionItems = listOf(ReportActionItem(owner = "Me", task = "Write docs", forMe = true))
        )
        val part2 = MeetingReport(
            agenda = listOf(ReportAgendaItem(item = "1. Q3 rollout", status = "covered", summary = "Done.", decisions = listOf("ship oct 20"))),
            decisions = listOf("Hire one more"),
            actionItems = listOf(ReportActionItem(owner = "Me", task = "write docs", forMe = true)),
            forMe = ReportForMe(commitments = listOf("Docs by Friday"))
        )

        val merged = LocalReportMerger.merge(listOf(part1, part2), listOf("Q3 rollout", "Hiring"))

        assertEquals(listOf("Q3 rollout", "Hiring"), merged.agenda.map { it.item })
        assertEquals(ReportAgendaItem.STATUS_COVERED, merged.agenda[0].status)
        assertEquals("Started. Done.", merged.agenda[0].summary)
        assertEquals(listOf("Ship Oct 20"), merged.agenda[0].decisions)
        assertEquals(ReportAgendaItem.STATUS_NOT_COVERED, merged.agenda[1].status)
        // "Budget" is not on the agenda: it becomes another topic.
        assertEquals(listOf("Budget"), merged.otherTopics.map { it.topic })
        assertEquals(listOf("Ship Oct 20", "Hire one more"), merged.decisions)
        assertEquals(1, merged.actionItems.size)
        assertEquals(listOf("Docs by Friday"), merged.forMe.commitments)
    }

    @Test
    fun `without a brief agenda the model's items are kept`() {
        val merged = LocalReportMerger.merge(
            listOf(
                MeetingReport(agenda = listOf(ReportAgendaItem(item = "Intro", status = "covered"))),
                MeetingReport(agenda = listOf(ReportAgendaItem(item = "intro", status = "partial", summary = "More.")))
            ),
            emptyList()
        )
        assertEquals(1, merged.agenda.size)
        assertEquals(ReportAgendaItem.STATUS_COVERED, merged.agenda[0].status)
    }
}
