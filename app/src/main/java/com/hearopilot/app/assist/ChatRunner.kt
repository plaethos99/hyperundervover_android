package com.hearopilot.app.assist

import android.content.Context
import com.hearopilot.app.data.assist.AssistDao
import com.hearopilot.app.data.assist.ChatMessageEntity
import com.hearopilot.app.data.assist.ChatThreadEntity
import com.hearopilot.app.domain.assist.AssistMessage
import com.hearopilot.app.domain.assist.AssistResponder
import com.hearopilot.app.domain.usecase.cloud.ChainEvent
import com.hearopilot.app.ui.R
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Sends chat messages and keeps replies streaming when the user leaves the screen. Snap uses
 * the same path: an image opens a new chat, so follow-up questions just continue it.
 */
@Singleton
class ChatRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val responder: AssistResponder,
    private val dao: AssistDao
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val jobs = ConcurrentHashMap<String, Job>()

    private val _streaming = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Reply text so far, per chat, while a reply is streaming. */
    val streaming: StateFlow<Map<String, String>> = _streaming.asStateFlow()

    suspend fun newThread(title: String = context.getString(R.string.chat_new_title)): String {
        val id = UUID.randomUUID().toString()
        dao.insertThread(ChatThreadEntity(id = id, title = title, updatedAt = System.currentTimeMillis()))
        return id
    }

    /** Opens a new chat and answers the image right away. Returns the chat's id. */
    suspend fun startImageChat(image: StoredImage, instruction: String, fromCamera: Boolean): String {
        val title = instruction.trim().ifEmpty { context.getString(R.string.chat_image_title) }.take(TITLE_CHARS)
        val id = newThread(title)
        send(id, instruction, image, fromCamera)
        return id
    }

    fun send(threadId: String, text: String, image: StoredImage? = null, fromCamera: Boolean = false) {
        if (text.isBlank() && image == null) return
        if (jobs[threadId]?.isActive == true) return
        jobs[threadId] = scope.launch {
            // Earlier messages go as text only; an image travels with the message it belongs to.
            val history = dao.messages(threadId).first()
                .filter { !it.text.startsWith(ERROR_MARK) && it.text.isNotBlank() }
                .map {
                    AssistMessage(
                        if (it.role == ROLE_USER) AssistMessage.Role.USER else AssistMessage.Role.ASSISTANT,
                        it.text
                    )
                }
            if (history.isEmpty() && text.isNotBlank()) dao.renameThread(threadId, text.trim().take(TITLE_CHARS))
            dao.insertMessage(
                ChatMessageEntity(
                    threadId = threadId,
                    role = ROLE_USER,
                    text = text.trim(),
                    imagePath = image?.path,
                    imageMime = image?.mime,
                    createdAt = System.currentTimeMillis()
                )
            )
            dao.touchThread(threadId, System.currentTimeMillis())
            setStreaming(threadId, "")
            val reply = StringBuilder()
            var failure: String? = null
            try {
                responder.chat(text.trim(), history, image?.readBase64(), image?.mime, fromCamera).collect { event ->
                    if (event is ChainEvent.Delta) {
                        reply.append(event.text)
                        setStreaming(threadId, reply.toString())
                    }
                }
            } catch (e: CancellationException) {
                // Stop was pressed: keep what arrived
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
            }
            val final = buildString {
                append(reply)
                failure?.let {
                    if (isNotEmpty()) append("\n\n")
                    append(ERROR_MARK).append(' ').append(it)
                }
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                if (final.isNotEmpty()) {
                    dao.insertMessage(
                        ChatMessageEntity(
                            threadId = threadId,
                            role = ROLE_ASSISTANT,
                            text = final,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
                _streaming.update { it - threadId }
            }
        }
    }

    fun stop(threadId: String) {
        jobs[threadId]?.cancel()
    }

    /** Deletes a chat and its images. */
    suspend fun delete(threadId: String) {
        stop(threadId)
        dao.imagePaths(threadId).forEach { File(it).delete() }
        dao.deleteThread(threadId)
    }

    private fun setStreaming(threadId: String, text: String) = _streaming.update { it + (threadId to text) }

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val ERROR_MARK = "❌"
        private const val TITLE_CHARS = 60
    }
}
