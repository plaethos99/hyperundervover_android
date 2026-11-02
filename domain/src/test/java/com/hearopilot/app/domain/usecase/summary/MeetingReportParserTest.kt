package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.MeetingReport
import com.hearopilot.app.domain.model.ReportAgendaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingReportParserTest {

    private val json = """{
  "title": "Payments weekly sync",
  "overview": "Rollout is on track.",
  "agenda": [
    {"item": "Q3 rollout", "status": "covered", "minutes": 18, "summary": "Webhooks left.", "decisions": ["Ship Oct 20"], "open_questions": []},
    {"item": "Hiring", "status": "not_covered", "minutes": 0}
  ],
  "other_topics": [{"topic": "Vendor: sandbox [access]", "minutes": 9, "summary": "Still blocked."}],
  "decisions": ["Ship Oct 20"],
  "action_items": [
    {"owner": "Chaithanya", "task": "Finish webhooks: retries", "due": "2026-10-20", "for_me": true},
    {"owner": "Priya", "task": "Chase vendor", "due": "next week", "for_me": false}
  ],
  "for_me": {"commitments": ["Webhooks by Oct 20"], "questions_asked": [{"question": "ETA?", "answered": "partly", "note": "No buffer given"}], "follow_ups": [], "risks": ["Sandbox delay"], "prepare_next": []},
  "timeline": [{"minute": 12, "topic": "Vendor"}, {"minute": 0, "topic": "Rollout status"}]
}"""

    private fun assertSample(report: MeetingReport) {
        assertEquals("Payments weekly sync", report.title)
        assertEquals(2, report.agenda.size)
        assertEquals(ReportAgendaItem.STATUS_COVERED, report.agenda[0].status)
        assertEquals(18.0, report.agenda[0].minutes, 0.0)
        assertEquals(listOf("Ship Oct 20"), report.agenda[0].decisions)
        // Missing fields get defaults.
        assertEquals("", report.agenda[1].summary)
        assertEquals(ReportAgendaItem.STATUS_NOT_COVERED, report.agenda[1].status)
        assertEquals("Vendor: sandbox [access]", report.otherTopics[0].topic)
        assertTrue(report.actionItems[0].forMe)
        assertFalse(report.actionItems[1].forMe)
        assertEquals("partly", report.forMe.questionsAsked[0].answered)
        assertEquals(listOf("Sandbox delay"), report.forMe.risks)
        assertEquals(2, report.timeline.size)
    }

    @Test
    fun `parses bare JSON`() {
        assertSample(MeetingReportParser.parse(json))
    }

    @Test
    fun `parses JSON inside code fences`() {
        assertSample(MeetingReportParser.parse("```json\n$json\n```"))
    }

    @Test
    fun `parses JSON with stray text and a reasoning block around it`() {
        val text = "<think>The user wants {a report}.</think>Here you go:\n```json\n$json\n```\nHope this helps!"
        assertSample(MeetingReportParser.parse(text))
    }

    @Test
    fun `extractJson keeps only the object`() {
        assertEquals("{\"a\":1}", MeetingReportParser.extractJson("Sure! {\"a\":1} done"))
    }

    @Test(expected = ReportParseException::class)
    fun `text without JSON is rejected`() {
        MeetingReportParser.parse("no json here")
    }

    @Test(expected = ReportParseException::class)
    fun `braces in the wrong order are rejected`() {
        MeetingReportParser.parse("} {")
    }

    @Test(expected = ReportParseException::class)
    fun `truncated JSON is rejected`() {
        MeetingReportParser.parse("{\"title\": \"x\", \"agenda\": [{\"item\": \"a\"} }")
    }

    @Test
    fun `loosely typed values are coerced`() {
        val report = MeetingReportParser.parse(
            """{"agenda":[{"item":"A","status":"Partially covered","minutes":"12 min"}],
               "decisions":"One decision",
               "action_items":[{"task":"Do it","for_me":"true"},{"task":"  "}],
               "for_me":{"questions_asked":[{"question":"Q?","answered":"Yes"}]},
               "timeline":[{"minute":"5","topic":"Start"}],}"""
        )
        assertEquals(ReportAgendaItem.STATUS_PARTIAL, report.agenda[0].status)
        assertEquals(12.0, report.agenda[0].minutes, 0.0)
        assertEquals(listOf("One decision"), report.decisions)
        assertEquals(1, report.actionItems.size)
        assertTrue(report.actionItems[0].forMe)
        assertEquals("yes", report.forMe.questionsAsked[0].answered)
        assertEquals(5.0, report.timeline[0].minute, 0.0)
    }

    @Test
    fun `escapes and raw newlines in strings are read`() {
        val report = MeetingReportParser.parse("{\"overview\":\"Line \\\"one\\\"\\nLine two \\u00e9\nraw\"}")
        assertEquals("Line \"one\"\nLine two é\nraw", report.overview)
    }

    @Test
    fun `written JSON reads back to the same report`() {
        val report = MeetingReportParser.parse(json)
        assertEquals(report, MeetingReportParser.parse(MeetingReportJson.write(report)))
    }
}
