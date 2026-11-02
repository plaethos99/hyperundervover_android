package com.hearopilot.app.domain.usecase.summary

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingInfo
import com.hearopilot.app.domain.model.MeetingReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingReportRendererTest {

    private val info = MeetingInfo(title = "Weekly sync", started = "2026-10-07 14:30", date = "2026-10-07", durationMillis = 1_800_000)

    private val sample = MeetingReportParser.parse(
        """Here you go:
```json
{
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
}
```"""
    )

    private val brief = MeetingBrief(name = "Chaithanya")
    private val replies = listOf(
        LiveAssistReply(id = "1", atMillis = 125_000, text = "Webhooks are left.", isStreaming = false),
        LiveAssistReply(id = "2", atMillis = 200_000, text = "", isStreaming = false, error = "failed")
    )

    @Test
    fun `renders sections, charts and safe labels`() {
        val md = MeetingReportRenderer.markdown(info, brief, replies, sample, "[00:05] hello\n[00:09] bye")
        assertTrue(md.startsWith("# Payments weekly sync\n\n*2026-10-07 14:30 · 30 min* · *Report for Chaithanya*"))
        assertTrue(md.contains("## Overview\n\nRollout is on track.\n"))
        assertTrue(md.contains("| 1 | Q3 rollout | ✅ Covered | 18 min |"))
        assertTrue(md.contains("| 2 | Hiring | ⚪ Not covered | 0 min |"))
        assertTrue(md.contains("### 1. Q3 rollout\n\nWebhooks left.\n\n**Decided:**\n\n- Ship Oct 20\n"))
        assertTrue(md.contains("## Other topics\n\n### Vendor: sandbox [access]\n\nStill blocked."))
        // Pie: zero-minute items are skipped, unsafe characters stripped.
        assertTrue(md.contains("pie showData title Minutes per topic\n    \"Q3 rollout\" : 18\n    \"Vendor sandbox access\" : 9\n"))
        // Timeline sorted by minute, periods without ':'.
        assertTrue(md.contains("    min 0 : Rollout status\n    min 12 : Vendor\n"))
        // Gantt only for ISO due dates, mine in their own section.
        assertTrue(md.contains("    section For me\n    Finish webhooks retries : 2026-10-07, 2026-10-20\n"))
        assertFalse(md.contains("Chase vendor :"))
        assertTrue(md.contains("| **Chaithanya (you)** | Finish webhooks: retries | 2026-10-20 |"))
        assertTrue(md.contains("| Priya | Chase vendor | next week |"))
        assertTrue(md.contains("## For you\n\n### What you committed to\n\n- Webhooks by Oct 20\n"))
        assertTrue(md.contains("| ETA? | 🔵 Partly | No buffer given |"))
        assertTrue(md.contains("### Risks to your work\n\n- Sandbox delay"))
        assertFalse(md.contains("Suggested follow-ups"))
        // Failed replies are left out.
        assertTrue(md.contains("## Replies you were given\n\n**02:05 · Answer**\n\n> Webhooks are left.\n"))
        assertFalse(md.contains("03:20"))
        assertTrue(md.contains("<details>\n<summary>Show transcript</summary>\n\n[00:05] hello  \n"))
    }

    @Test
    fun `charts and empty sections are skipped without enough data`() {
        val md = MeetingReportRenderer.markdown(info, MeetingBrief(), emptyList(), MeetingReport(overview = "Short."), "")
        assertTrue(md.startsWith("# Weekly sync\n\n*2026-10-07 14:30 · 30 min*\n\n"))
        assertFalse(md.contains("```mermaid"))
        assertFalse(md.contains("## For you"))
        assertFalse(md.contains("## Agenda"))
        assertFalse(md.contains("Replies you were given"))
        assertFalse(md.contains("Full transcript"))
        assertNull(MeetingReportRenderer.actionGantt(sample, "not-a-date"))
    }

    @Test
    fun `discussion heading is used when there is no agenda`() {
        val md = MeetingReportRenderer.markdown(info, brief, emptyList(), sample.copy(agenda = emptyList()), "")
        assertTrue(md.contains("## Discussion\n\n### Vendor"))
    }

    @Test
    fun `table cells stay on one line`() {
        val report = MeetingReport(decisions = emptyList(), actionItems = listOf(
            com.hearopilot.app.domain.model.ReportActionItem(owner = "", task = "a | b\nc", due = "")
        ))
        val md = MeetingReportRenderer.markdown(info, brief, emptyList(), report, "")
        assertTrue(md.contains("| Unassigned | a / b c |  |"))
    }

    @Test
    fun `labels and dates`() {
        assertEquals("a quoted x", MeetingReportRenderer.chartLabel("  a \"quoted\": [x]  "))
        assertEquals("Untitled", MeetingReportRenderer.chartLabel(""))
        assertTrue(MeetingReportRenderer.chartLabel("word ".repeat(30)).endsWith("…"))
        assertTrue(MeetingReportRenderer.isIsoDate("2026-10-20"))
        assertFalse(MeetingReportRenderer.isIsoDate("2026/10/20"))
        assertFalse(MeetingReportRenderer.isIsoDate("next week"))
    }

    @Test
    fun `html escapes model text and has no scripts`() {
        val report = sample.copy(overview = "<script>alert(1)</script> & more")
        val html = MeetingReportRenderer.html(info, brief, replies, report, "[00:05] <b>hi</b>")
        assertTrue(html.startsWith("<!doctype html>"))
        assertFalse(html.contains("<script>"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; more"))
        assertTrue(html.contains("<td class=\"status covered\">✅ Covered</td>"))
        assertTrue(html.contains("<strong>Chaithanya (you)</strong>"))
        assertTrue(html.contains("<span class=\"minute\">min 0</span> Rollout status"))
        assertTrue(html.contains("[00:05] &lt;b&gt;hi&lt;/b&gt;"))
    }
}
