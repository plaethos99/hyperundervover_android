package com.hearopilot.app.data.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A session's end-of-meeting summary (one per session, replaced on regeneration).
 *
 * The model's JSON is stored rather than rendered text, so Markdown and HTML are always
 * rendered by the current app version.
 */
@Entity(
    tableName = "meeting_summaries",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptionSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class MeetingSummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "report_json")
    val reportJson: String,

    @ColumnInfo(name = "brief_json")
    val briefJson: String, // MeetingBrief used for this summary

    @ColumnInfo(name = "model")
    val model: String,

    @ColumnInfo(name = "generated_at")
    val generatedAt: Long
)

/**
 * An Answer-button reply given during a session, kept so the summary can include it.
 */
@Entity(
    tableName = "live_assist_replies",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptionSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["session_id"])
    ]
)
data class LiveAssistReplyEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "session_id")
    val sessionId: String,

    @ColumnInfo(name = "at_millis")
    val atMillis: Long, // Recording time when Answer was pressed

    @ColumnInfo(name = "text")
    val text: String,

    @ColumnInfo(name = "source")
    val source: String? = null
)
