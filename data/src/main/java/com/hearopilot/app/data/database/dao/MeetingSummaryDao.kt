package com.hearopilot.app.data.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.hearopilot.app.data.database.entity.LiveAssistReplyEntity
import com.hearopilot.app.data.database.entity.MeetingSummaryEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for end-of-meeting summaries and the Answer-button replies they include.
 */
@Dao
interface MeetingSummaryDao {

    @Query("SELECT * FROM meeting_summaries WHERE session_id = :sessionId")
    fun getSummary(sessionId: String): Flow<MeetingSummaryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: MeetingSummaryEntity)

    @Query("SELECT * FROM live_assist_replies WHERE session_id = :sessionId ORDER BY at_millis ASC")
    fun getReplies(sessionId: String): Flow<List<LiveAssistReplyEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReply(reply: LiveAssistReplyEntity)
}
