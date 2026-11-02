package com.hearopilot.app.data.assist

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hearopilot.app.domain.assist.AssistContext
import com.hearopilot.app.domain.assist.DesktopPrompts
import com.hearopilot.app.domain.assist.VoiceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private val Context.assistDataStore: DataStore<Preferences> by preferencesDataStore(name = "assist")

/**
 * How the app hears the call.
 * MIC: the phone's mic, for a call on another device or on speaker in the room.
 * SYSTEM_AUDIO: sound playing on this phone. Android does not allow call audio to be captured this way.
 * MEET_CAPTIONS: Meet's own captions, for a call on this phone, where Android silences the mic.
 */
enum class HearingSource { MIC, SYSTEM_AUDIO, MEET_CAPTIONS }

/**
 * The desktop's custom prompt, Resume and JD panels, plus a few switches. allowBackup=false in
 * the manifest keeps all of this off cloud backups.
 */
class AssistStore(private val context: Context) {

    private object Keys {
        val CUSTOM_PROMPT = stringPreferencesKey("custom_prompt")
        val RESUME = stringPreferencesKey("resume")
        val JOB_DESCRIPTION = stringPreferencesKey("job_description")
        val SKILL = stringPreferencesKey("skill")
        val WEB_SEARCH = booleanPreferencesKey("web_search")
        val VOICE_MODE = stringPreferencesKey("voice_mode")
        val HEARING_SOURCE = stringPreferencesKey("hearing_source")
        val BLOCK_SCREENSHOTS = booleanPreferencesKey("block_screenshots")
    }

    val customPrompt: Flow<String> = text(Keys.CUSTOM_PROMPT)
    val resume: Flow<String> = text(Keys.RESUME)
    val jobDescription: Flow<String> = text(Keys.JOB_DESCRIPTION)
    val skill: Flow<String> = text(Keys.SKILL)
    val webSearch: Flow<Boolean> = context.assistDataStore.data.map { it[Keys.WEB_SEARCH] ?: false }
    val blockScreenshots: Flow<Boolean> = context.assistDataStore.data.map { it[Keys.BLOCK_SCREENSHOTS] ?: false }
    val voiceMode: Flow<VoiceMode> = context.assistDataStore.data.map { prefs ->
        VoiceMode.entries.firstOrNull { it.name == prefs[Keys.VOICE_MODE] } ?: VoiceMode.AUTO
    }
    val hearingSource: Flow<HearingSource> = context.assistDataStore.data.map { prefs ->
        HearingSource.entries.firstOrNull { it.name == prefs[Keys.HEARING_SOURCE] } ?: HearingSource.MIC
    }

    suspend fun saveCustomPrompt(value: String) = save(Keys.CUSTOM_PROMPT, value.trim())
    suspend fun saveResume(value: String) = save(Keys.RESUME, value.trim())
    suspend fun saveJobDescription(value: String) = save(Keys.JOB_DESCRIPTION, value.trim())
    suspend fun saveSkill(name: String) = save(Keys.SKILL, name)
    suspend fun saveVoiceMode(mode: VoiceMode) = save(Keys.VOICE_MODE, mode.name)
    suspend fun saveHearingSource(source: HearingSource) = save(Keys.HEARING_SOURCE, source.name)
    suspend fun saveWebSearch(on: Boolean) {
        context.assistDataStore.edit { it[Keys.WEB_SEARCH] = on }
    }

    suspend fun saveBlockScreenshots(on: Boolean) {
        context.assistDataStore.edit { it[Keys.BLOCK_SCREENSHOTS] = on }
    }

    /** Everything an answer depends on, read fresh for each request. */
    suspend fun assistContext(): AssistContext {
        val prefs = context.assistDataStore.data.first()
        return AssistContext(
            customPrompt = prefs[Keys.CUSTOM_PROMPT].orEmpty(),
            resume = prefs[Keys.RESUME].orEmpty(),
            jobDescription = prefs[Keys.JOB_DESCRIPTION].orEmpty(),
            skillPrompt = prefs[Keys.SKILL].orEmpty().takeIf { it.isNotEmpty() }?.let { readSkill(it) }.orEmpty(),
            webSearch = prefs[Keys.WEB_SEARCH] ?: false
        )
    }

    /** Skill prompt names, from the desktop's prompts folder. */
    fun skillNames(): List<String> =
        context.assets.list(SKILLS_DIR).orEmpty().filter { it.endsWith(".md") }.map { it.removeSuffix(".md") }.sorted()

    suspend fun readSkill(name: String): String = withContext(Dispatchers.IO) {
        runCatching { asset("$SKILLS_DIR/$name.md") }.getOrDefault("")
    }

    /** The desktop's prompts, word for word. Cached after the first read. */
    suspend fun desktopPrompts(): DesktopPrompts = cached ?: withContext(Dispatchers.IO) {
        DesktopPrompts(
            system = asset("$DIR/system_prompt.md"),
            vision = asset("$DIR/vision_instruction.md"),
            searchDecision = asset("$DIR/search_decision.md"),
            webNotes = asset("$DIR/web_notes.md"),
            sessionAnalysis = asset("$DIR/session_analysis.md"),
            resumeBlock = asset("$DIR/resume_block.md")
        ).also { cached = it }
    }

    private fun text(key: Preferences.Key<String>): Flow<String> =
        context.assistDataStore.data.map { it[key].orEmpty() }

    private suspend fun save(key: Preferences.Key<String>, value: String) {
        context.assistDataStore.edit { it[key] = value }
    }

    private fun asset(path: String): String =
        context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Volatile private var cached: DesktopPrompts? = null

    private companion object {
        const val DIR = "desktop"
        const val SKILLS_DIR = "desktop/skills"
    }
}
