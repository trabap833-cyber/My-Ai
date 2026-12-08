package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "my_ai_prefs")

data class LocalAppPreferences(
    val darkMode: Boolean = true,
    val preferredLanguage: String = "auto",
    val preferredModel: String = AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
    val autoSpeakResponses: Boolean = false,
    val streamResponses: Boolean = true,
    val speechRate: Double = 1.0,
    val rememberDevice: Boolean = true,
    val engineMode: String = AiEngineMode.AUTO.name,
    val selectedLocalModelId: String = "qwen3-0.6b-int4",
    val preferGpuForLocalLlm: Boolean = false,
    val cloudSyncEnabled: Boolean = true,
    val encryptLocalStorage: Boolean = false,
    val useOfflineVoiceEngine: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val selectedTtsVoiceName: String = "",
    val googleSearchGrounding: Boolean = false,
    val customInstructions: String = "",
    val wifiOnlyDownloads: Boolean = true
)

interface PreferencesStore {
    val preferencesFlow: Flow<LocalAppPreferences>
    suspend fun updatePreferences(
        darkMode: Boolean? = null,
        preferredLanguage: String? = null,
        preferredModel: String? = null,
        autoSpeakResponses: Boolean? = null,
        streamResponses: Boolean? = null,
        speechRate: Double? = null,
        rememberDevice: Boolean? = null,
        engineMode: String? = null,
        selectedLocalModelId: String? = null,
        preferGpuForLocalLlm: Boolean? = null,
        cloudSyncEnabled: Boolean? = null,
        encryptLocalStorage: Boolean? = null,
        useOfflineVoiceEngine: Boolean? = null,
        wakeWordEnabled: Boolean? = null,
        selectedTtsVoiceName: String? = null,
        googleSearchGrounding: Boolean? = null,
        customInstructions: String? = null,
        wifiOnlyDownloads: Boolean? = null
    )
}

class PreferencesRepository(private val context: Context) : PreferencesStore {
    private object Keys {
        val DARK_MODE = booleanPreferencesKey("dark_mode")
        val PREFERRED_LANGUAGE = stringPreferencesKey("preferred_language")
        val PREFERRED_MODEL = stringPreferencesKey("preferred_model")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_responses")
        val STREAM_RESPONSES = booleanPreferencesKey("stream_responses")
        val SPEECH_RATE = doublePreferencesKey("speech_rate")
        val REMEMBER_DEVICE = booleanPreferencesKey("remember_device")
        val ENGINE_MODE = stringPreferencesKey("engine_mode")
        val SELECTED_LOCAL_MODEL_ID = stringPreferencesKey("selected_local_model_id")
        val PREFER_GPU_LOCAL_LLM = booleanPreferencesKey("prefer_gpu_local_llm")
        val CLOUD_SYNC_ENABLED = booleanPreferencesKey("cloud_sync_enabled")
        val ENCRYPT_LOCAL_STORAGE = booleanPreferencesKey("encrypt_local_storage")
        val USE_OFFLINE_VOICE = booleanPreferencesKey("use_offline_voice")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val SELECTED_TTS_VOICE = stringPreferencesKey("selected_tts_voice")
        val GOOGLE_SEARCH_GROUNDING = booleanPreferencesKey("google_search_grounding")
        val CUSTOM_INSTRUCTIONS = stringPreferencesKey("custom_instructions")
        val WIFI_ONLY_DOWNLOADS = booleanPreferencesKey("wifi_only_downloads")
    }

    override val preferencesFlow: Flow<LocalAppPreferences> = context.dataStore.data.map { prefs ->
        LocalAppPreferences(
            darkMode = prefs[Keys.DARK_MODE] ?: true,
            preferredLanguage = prefs[Keys.PREFERRED_LANGUAGE] ?: "auto",
            preferredModel = prefs[Keys.PREFERRED_MODEL] ?: AiModelOption.GEMINI_3_5_FLASH_LITE.modelId,
            autoSpeakResponses = prefs[Keys.AUTO_SPEAK] ?: false,
            streamResponses = prefs[Keys.STREAM_RESPONSES] ?: true,
            speechRate = prefs[Keys.SPEECH_RATE] ?: 1.0,
            rememberDevice = prefs[Keys.REMEMBER_DEVICE] ?: true,
            engineMode = prefs[Keys.ENGINE_MODE] ?: AiEngineMode.AUTO.name,
            selectedLocalModelId = prefs[Keys.SELECTED_LOCAL_MODEL_ID] ?: "qwen3-0.6b-int4",
            preferGpuForLocalLlm = prefs[Keys.PREFER_GPU_LOCAL_LLM] ?: false,
            cloudSyncEnabled = prefs[Keys.CLOUD_SYNC_ENABLED] ?: true,
            encryptLocalStorage = prefs[Keys.ENCRYPT_LOCAL_STORAGE] ?: false,
            useOfflineVoiceEngine = prefs[Keys.USE_OFFLINE_VOICE] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            selectedTtsVoiceName = prefs[Keys.SELECTED_TTS_VOICE] ?: "",
            googleSearchGrounding = prefs[Keys.GOOGLE_SEARCH_GROUNDING] ?: false,
            customInstructions = prefs[Keys.CUSTOM_INSTRUCTIONS] ?: "",
            wifiOnlyDownloads = prefs[Keys.WIFI_ONLY_DOWNLOADS] ?: true
        )
    }

    override suspend fun updatePreferences(
        darkMode: Boolean?,
        preferredLanguage: String?,
        preferredModel: String?,
        autoSpeakResponses: Boolean?,
        streamResponses: Boolean?,
        speechRate: Double?,
        rememberDevice: Boolean?,
        engineMode: String?,
        selectedLocalModelId: String?,
        preferGpuForLocalLlm: Boolean?,
        cloudSyncEnabled: Boolean?,
        encryptLocalStorage: Boolean?,
        useOfflineVoiceEngine: Boolean?,
        wakeWordEnabled: Boolean?,
        selectedTtsVoiceName: String?,
        googleSearchGrounding: Boolean?,
        customInstructions: String?,
        wifiOnlyDownloads: Boolean?
    ) {
        context.dataStore.edit { prefs ->
            darkMode?.let { prefs[Keys.DARK_MODE] = it }
            preferredLanguage?.let { prefs[Keys.PREFERRED_LANGUAGE] = it }
            preferredModel?.let { prefs[Keys.PREFERRED_MODEL] = it }
            autoSpeakResponses?.let { prefs[Keys.AUTO_SPEAK] = it }
            streamResponses?.let { prefs[Keys.STREAM_RESPONSES] = it }
            speechRate?.let { prefs[Keys.SPEECH_RATE] = it.coerceIn(0.5, 2.0) }
            rememberDevice?.let { prefs[Keys.REMEMBER_DEVICE] = it }
            engineMode?.let { prefs[Keys.ENGINE_MODE] = AiEngineMode.fromName(it).name }
            selectedLocalModelId?.let { prefs[Keys.SELECTED_LOCAL_MODEL_ID] = it }
            preferGpuForLocalLlm?.let { prefs[Keys.PREFER_GPU_LOCAL_LLM] = it }
            cloudSyncEnabled?.let { prefs[Keys.CLOUD_SYNC_ENABLED] = it }
            encryptLocalStorage?.let { prefs[Keys.ENCRYPT_LOCAL_STORAGE] = it }
            useOfflineVoiceEngine?.let { prefs[Keys.USE_OFFLINE_VOICE] = it }
            wakeWordEnabled?.let { prefs[Keys.WAKE_WORD_ENABLED] = it }
            selectedTtsVoiceName?.let { prefs[Keys.SELECTED_TTS_VOICE] = it }
            googleSearchGrounding?.let { prefs[Keys.GOOGLE_SEARCH_GROUNDING] = it }
            customInstructions?.let { prefs[Keys.CUSTOM_INSTRUCTIONS] = it.take(2000) }
            wifiOnlyDownloads?.let { prefs[Keys.WIFI_ONLY_DOWNLOADS] = it }
        }
    }
}
