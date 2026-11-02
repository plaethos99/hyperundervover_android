package com.hearopilot.app.data.repository

import com.hearopilot.app.data.database.dao.MeetingSummaryDao
import com.hearopilot.app.data.database.entity.LiveAssistReplyEntity
import com.hearopilot.app.data.database.entity.MeetingSummaryEntity
import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.MeetingSummaryRecord
import com.hearopilot.app.domain.repository.MeetingSummaryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject

/**
 * Room-backed storage for end-of-meeting summaries and Answer-button replies.
 */
class MeetingSummaryRepositoryImpl @Inject constructor(
    private val dao: MeetingSummaryDao
) : MeetingSummaryRepository {

    override fun getSummary(sessionId: String): Flow<MeetingSummaryRecord?> =
        dao.getSummary(sessionId).map { entity ->
            entity?.let {
                MeetingSummaryRecord(
                    sessionId = it.sessionId,
                    brief = decodeBrief(it.briefJson),
                    reportJson = it.reportJson,
                    model = it.model,
                    generatedAt = it.generatedAt
                )
            }
        }

    override suspend fun saveSummary(summary: MeetingSummaryRecord): Result<Unit> = runCatching {
        dao.upsertSummary(
            MeetingSummaryEntity(
                sessionId = summary.sessionId,
                reportJson = summary.reportJson,
                briefJson = encodeBrief(summary.brief),
                model = summary.model,
                generatedAt = summary.generatedAt
            )
        )
    }

    override fun getReplies(sessionId: String): Flow<List<LiveAssistReply>> =
        dao.getReplies(sessionId).map { list ->
            list.map {
                LiveAssistReply(
                    id = it.id,
                    atMillis = it.atMillis,
                    text = it.text,
                    source = it.source,
                    isStreaming = false
                )
            }
        }

    override suspend fun saveReply(sessionId: String, reply: LiveAssistReply): Result<Unit> = runCatching {
        dao.upsertReply(
            LiveAssistReplyEntity(
                id = reply.id,
                sessionId = sessionId,
                atMillis = reply.atMillis,
                text = reply.text,
                source = reply.source
            )
        )
    }

    private fun encodeBrief(brief: MeetingBrief): String = JSONObject()
        .put("name", brief.name)
        .put("nicknames", JSONArray(brief.nicknames))
        .put("role", brief.role)
        .put("agenda", brief.agenda)
        .put("workStatus", brief.workStatus)
        .put("notes", brief.notes)
        .toString()

    private fun decodeBrief(json: String): MeetingBrief = try {
        val o = JSONObject(json)
        val nicknames = o.optJSONArray("nicknames")
        MeetingBrief(
            name = o.optString("name"),
            nicknames = if (nicknames == null) emptyList() else (0 until nicknames.length()).map { nicknames.optString(it) },
            role = o.optString("role"),
            agenda = o.optString("agenda"),
            workStatus = o.optString("workStatus"),
            notes = o.optString("notes")
        )
    } catch (e: Exception) {
        MeetingBrief()
    }
}
