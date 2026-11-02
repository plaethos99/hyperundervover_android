package com.hearopilot.app.data.assist

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** One Interview mode session. */
@Entity(tableName = "interview_sessions")
data class InterviewSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "started_at") val startedAt: Long,
    @ColumnInfo(name = "ended_at") val endedAt: Long? = null,
    val analysis: String? = null
)

/** A question, the answer shown, or the user's own spoken reply. */
@Entity(
    tableName = "interview_entries",
    foreignKeys = [
        ForeignKey(
            entity = InterviewSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("session_id")]
)
data class InterviewEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "session_id") val sessionId: String,
    val kind: String,
    val text: String,
    @ColumnInfo(name = "at_millis") val atMillis: Long,
    @ColumnInfo(name = "from_image") val fromImage: Boolean
)

@Entity(tableName = "chat_threads")
data class ChatThreadEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

/** A chat message. Images stay in app-private storage and go with the thread when deleted. */
@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatThreadEntity::class,
            parentColumns = ["id"],
            childColumns = ["thread_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("thread_id")]
)
data class ChatMessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "thread_id") val threadId: String,
    val role: String,
    val text: String,
    @ColumnInfo(name = "image_path") val imagePath: String? = null,
    @ColumnInfo(name = "image_mime") val imageMime: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Dao
interface AssistDao {
    @Insert
    suspend fun insertSession(session: InterviewSessionEntity)

    @Query("UPDATE interview_sessions SET ended_at = :endedAt WHERE id = :id")
    suspend fun endSession(id: String, endedAt: Long)

    @Query("UPDATE interview_sessions SET analysis = :analysis WHERE id = :id")
    suspend fun saveAnalysis(id: String, analysis: String)

    @Query("UPDATE interview_sessions SET title = :title WHERE id = :id")
    suspend fun renameSession(id: String, title: String)

    @Query("DELETE FROM interview_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    @Query("SELECT * FROM interview_sessions ORDER BY started_at DESC")
    fun sessions(): Flow<List<InterviewSessionEntity>>

    @Query(
        "SELECT * FROM interview_sessions WHERE title LIKE '%' || :query || '%' OR id IN " +
            "(SELECT session_id FROM interview_entries WHERE text LIKE '%' || :query || '%') " +
            "ORDER BY started_at DESC"
    )
    fun searchSessions(query: String): Flow<List<InterviewSessionEntity>>

    @Query("SELECT * FROM interview_sessions WHERE id = :id")
    fun session(id: String): Flow<InterviewSessionEntity?>

    @Insert
    suspend fun insertEntry(entry: InterviewEntryEntity)

    @Query("SELECT * FROM interview_entries WHERE session_id = :sessionId ORDER BY id")
    fun entries(sessionId: String): Flow<List<InterviewEntryEntity>>

    @Insert
    suspend fun insertThread(thread: ChatThreadEntity)

    @Query("UPDATE chat_threads SET updated_at = :updatedAt WHERE id = :id")
    suspend fun touchThread(id: String, updatedAt: Long)

    @Query("UPDATE chat_threads SET title = :title WHERE id = :id")
    suspend fun renameThread(id: String, title: String)

    @Query("DELETE FROM chat_threads WHERE id = :id")
    suspend fun deleteThread(id: String)

    @Query("SELECT * FROM chat_threads ORDER BY updated_at DESC")
    fun threads(): Flow<List<ChatThreadEntity>>

    @Insert
    suspend fun insertMessage(message: ChatMessageEntity): Long

    @Query("SELECT * FROM chat_messages WHERE thread_id = :threadId ORDER BY id")
    fun messages(threadId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT image_path FROM chat_messages WHERE thread_id = :threadId AND image_path IS NOT NULL")
    suspend fun imagePaths(threadId: String): List<String>
}

/** Interview sessions and chats. Separate from the meeting database so neither needs migrating for the other. */
@Database(
    entities = [
        InterviewSessionEntity::class,
        InterviewEntryEntity::class,
        ChatThreadEntity::class,
        ChatMessageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class AssistDatabase : RoomDatabase() {
    abstract fun dao(): AssistDao

    companion object {
        const val NAME = "assist.db"
    }
}
