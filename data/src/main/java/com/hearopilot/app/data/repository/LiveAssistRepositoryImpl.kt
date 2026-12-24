package com.hearopilot.app.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.hearopilot.app.data.security.SecretCipher
import com.hearopilot.app.domain.model.CloudModelStep
import com.hearopilot.app.domain.model.CloudProvider
import com.hearopilot.app.domain.model.LiveAssistSettings
import com.hearopilot.app.domain.model.MeetingBrief
import com.hearopilot.app.domain.model.TranscriptionProvider
import com.hearopilot.app.domain.repository.LiveAssistRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

// Separate file from app_settings so API keys and the brief are isolated from general
// settings. allowBackup=false in the manifest keeps both off cloud backups.
private val Context.liveAssistDataStore: DataStore<Preferences> by preferencesDataStore(name = "live_assist")

/**
 * DataStore-backed persistence for the meeting brief and Live Assist settings.
 * API keys are encrypted with an Android Keystore key (see [SecretCipher]).
 */
class LiveAssistRepositoryImpl(
    private val context: Context
) : LiveAssistRepository {

    private object Keys {
        val BRIEF_NAME = stringPreferencesKey("brief_name")
        val BRIEF_NICKNAMES = stringPreferencesKey("brief_nicknames") // JSON array
        val BRIEF_ROLE = stringPreferencesKey("brief_role")
        val BRIEF_AGENDA = stringPreferencesKey("brief_agenda")
        val BRIEF_WORK_STATUS = stringPreferencesKey("brief_work_status")
        val BRIEF_NOTES = stringPreferencesKey("brief_notes")

        val CLOUD_ENABLED = booleanPreferencesKey("cloud_enabled")
        val CHAIN = stringPreferencesKey("cloud_chain") // JSON array of steps
        val OPENROUTER_API_KEY = stringPreferencesKey("openrouter_api_key")
        val DEEPSEEK_API_KEY = stringPreferencesKey("deepseek_api_key")
        val LOCAL_FALLBACK = booleanPreferencesKey("local_fallback")
        val NAME_ALERT_SOUND = booleanPreferencesKey("name_alert_sound")
        val TRANSCRIPTION_PROVIDER = stringPreferencesKey("transcription_provider")
        val GROQ_API_KEY = stringPreferencesKey("groq_api_key")
        val CARTESIA_API_KEY = stringPreferencesKey("cartesia_api_key")
        val GROQ_MODEL = stringPreferencesKey("groq_model")
    }

    override fun getBrief(): Flow<MeetingBrief> = context.liveAssistDataStore.data.map { prefs ->
        MeetingBrief(
            name = prefs[Keys.BRIEF_NAME].orEmpty(),
            nicknames = decodeStrings(prefs[Keys.BRIEF_NICKNAMES]),
            role = prefs[Keys.BRIEF_ROLE].orEmpty(),
            agenda = prefs[Keys.BRIEF_AGENDA].orEmpty(),
            workStatus = prefs[Keys.BRIEF_WORK_STATUS].orEmpty(),
            notes = prefs[Keys.BRIEF_NOTES].orEmpty()
        )
    }

    override suspend fun saveBrief(brief: MeetingBrief) {
        val clean = brief.normalized()
        context.liveAssistDataStore.edit { prefs ->
            prefs[Keys.BRIEF_NAME] = clean.name
            prefs[Keys.BRIEF_NICKNAMES] = JSONArray(clean.nicknames).toString()
            prefs[Keys.BRIEF_ROLE] = clean.role
            prefs[Keys.BRIEF_AGENDA] = clean.agenda
            prefs[Keys.BRIEF_WORK_STATUS] = clean.workStatus
            prefs[Keys.BRIEF_NOTES] = clean.notes
        }
    }

    override fun getSettings(): Flow<LiveAssistSettings> = context.liveAssistDataStore.data.map { prefs ->
        val defaults = LiveAssistSettings()
        LiveAssistSettings(
            cloudEnabled = prefs[Keys.CLOUD_ENABLED] ?: defaults.cloudEnabled,
            chain = decodeChain(prefs[Keys.CHAIN]) ?: defaults.chain,
            openRouterApiKey = SecretCipher.decrypt(prefs[Keys.OPENROUTER_API_KEY]),
            deepSeekApiKey = SecretCipher.decrypt(prefs[Keys.DEEPSEEK_API_KEY]),
            localFallback = prefs[Keys.LOCAL_FALLBACK] ?: defaults.localFallback,
            nameAlertSound = prefs[Keys.NAME_ALERT_SOUND] ?: defaults.nameAlertSound,
            transcriptionProvider = prefs[Keys.TRANSCRIPTION_PROVIDER]
                ?.let { stored -> TranscriptionProvider.entries.firstOrNull { it.name == stored } }
                ?: defaults.transcriptionProvider,
            groqApiKey = SecretCipher.decrypt(prefs[Keys.GROQ_API_KEY]),
            cartesiaApiKey = SecretCipher.decrypt(prefs[Keys.CARTESIA_API_KEY]),
            groqModel = prefs[Keys.GROQ_MODEL]
                ?.takeIf { it in LiveAssistSettings.GROQ_MODELS }
                ?: defaults.groqModel
        )
    }

    override suspend fun saveSettings(settings: LiveAssistSettings) {
        context.liveAssistDataStore.edit { prefs ->
            prefs[Keys.CLOUD_ENABLED] = settings.cloudEnabled
            prefs[Keys.CHAIN] = encodeChain(settings.chain)
            prefs[Keys.OPENROUTER_API_KEY] = SecretCipher.encrypt(settings.openRouterApiKey.trim())
            prefs[Keys.DEEPSEEK_API_KEY] = SecretCipher.encrypt(settings.deepSeekApiKey.trim())
            prefs[Keys.LOCAL_FALLBACK] = settings.localFallback
            prefs[Keys.NAME_ALERT_SOUND] = settings.nameAlertSound
            prefs[Keys.TRANSCRIPTION_PROVIDER] = settings.transcriptionProvider.name
            prefs[Keys.GROQ_API_KEY] = SecretCipher.encrypt(settings.groqApiKey.trim())
            prefs[Keys.CARTESIA_API_KEY] = SecretCipher.encrypt(settings.cartesiaApiKey.trim())
            prefs[Keys.GROQ_MODEL] = settings.groqModel
        }
    }

    private fun decodeStrings(json: String?): List<String> = try {
        val array = JSONArray(json ?: return emptyList())
        List(array.length()) { array.getString(it) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun encodeChain(chain: List<CloudModelStep>): String = JSONArray(
        chain.filter { it.model.isNotBlank() }.map { step ->
            JSONObject()
                .put("provider", step.provider.name)
                .put("model", step.model.trim())
                .put("enabled", step.enabled)
        }
    ).toString()

    /** Returns null (use defaults) for missing or unreadable data. */
    private fun decodeChain(json: String?): List<CloudModelStep>? = try {
        val array = JSONArray(json ?: return null)
        List(array.length()) { i ->
            val obj = array.getJSONObject(i)
            CloudModelStep(
                provider = CloudProvider.valueOf(obj.getString("provider")),
                model = obj.getString("model"),
                enabled = obj.optBoolean("enabled", true)
            )
        }.takeIf { it.isNotEmpty() }
    } catch (e: Exception) {
        null
    }
}
