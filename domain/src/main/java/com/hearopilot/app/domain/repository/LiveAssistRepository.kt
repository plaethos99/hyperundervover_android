package com.hearopilot.app.domain.repository

import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.MeetingBrief
import kotlinx.coroutines.flow.Flow

/**
 * Persistence for the meeting brief and Live Assist settings (including the user's
 * cloud API keys, which never leave the app's private storage).
 */
interface LiveAssistRepository {
    fun getBrief(): Flow<MeetingBrief>

    /** Saves the brief after [MeetingBrief.normalized]. */
    suspend fun saveBrief(brief: MeetingBrief)

    fun getSettings(): Flow<LiveAssistSettings>

    suspend fun saveSettings(settings: LiveAssistSettings)
}
