package com.hearopilot.app.domain.repository

import com.hearopilot.app.domain.model.LiveAssistReply
import com.hearopilot.app.domain.model.MeetingSummaryRecord
import kotlinx.coroutines.flow.Flow

/**
 * Per-session storage for the end-of-meeting summary and the Answer-button replies it
 * includes. Both are deleted with their session.
 */
interface MeetingSummaryRepository {

    /** The session's saved summary, or null if none was generated. */
    fun getSummary(sessionId: String): Flow<MeetingSummaryRecord?>

    /** Saves (or replaces) a session's summary. */
    suspend fun saveSummary(summary: MeetingSummaryRecord): Result<Unit>

    /** Answer-button replies given during the session, oldest first. */
    fun getReplies(sessionId: String): Flow<List<LiveAssistReply>>

    /** Saves a finished reply (replaces one with the same id). */
    suspend fun saveReply(sessionId: String, reply: LiveAssistReply): Result<Unit>
}
