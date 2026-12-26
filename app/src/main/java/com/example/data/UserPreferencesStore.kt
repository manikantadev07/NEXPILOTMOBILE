package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.nexPilotDataStore: DataStore<Preferences> by preferencesDataStore(name = "nexpilot_prefs")

data class LocalSessionPrefs(
    val setupCompleted: Boolean = false,
    val serviceActive: Boolean = false,
    val guestMode: Boolean = false,
    val lockedVoiceName: String? = null,
    val lockedTeluguVoiceName: String? = null,
    val lockedVoiceLocaleMap: Map<String, String> = emptyMap(),
    val preferredSpeechLocale: String = "auto",
)

class UserPreferencesStore(private val context: Context) {

    private object Keys {
        val SETUP_COMPLETED = booleanPreferencesKey("setup_completed")
        val SERVICE_ACTIVE = booleanPreferencesKey("service_active")
        val GUEST_MODE = booleanPreferencesKey("guest_mode")
        val LOCKED_VOICE_NAME = stringPreferencesKey("locked_voice_name")
        val LOCKED_TELUGU_VOICE_NAME = stringPreferencesKey("locked_telugu_voice_name")
        val LOCKED_HINDI_VOICE_NAME = stringPreferencesKey("locked_hindi_voice_name")
        val LOCKED_TAMIL_VOICE_NAME = stringPreferencesKey("locked_tamil_voice_name")
        val LOCKED_KANNADA_VOICE_NAME = stringPreferencesKey("locked_kannada_voice_name")
        val LOCKED_MALAYALAM_VOICE_NAME = stringPreferencesKey("locked_malayalam_voice_name")
        val PREFERRED_SPEECH_LOCALE = stringPreferencesKey("preferred_speech_locale")
    }

    val prefsFlow: Flow<LocalSessionPrefs> = context.nexPilotDataStore.data.map { prefs ->
        val map = buildMap {
            prefs[Keys.LOCKED_VOICE_NAME]?.let { put("en", it) }
            prefs[Keys.LOCKED_TELUGU_VOICE_NAME]?.let { put("te", it) }
            prefs[Keys.LOCKED_HINDI_VOICE_NAME]?.let { put("hi", it) }
            prefs[Keys.LOCKED_TAMIL_VOICE_NAME]?.let { put("ta", it) }
            prefs[Keys.LOCKED_KANNADA_VOICE_NAME]?.let { put("kn", it) }
            prefs[Keys.LOCKED_MALAYALAM_VOICE_NAME]?.let { put("ml", it) }
        }
        LocalSessionPrefs(
            setupCompleted = prefs[Keys.SETUP_COMPLETED] ?: false,
            serviceActive = prefs[Keys.SERVICE_ACTIVE] ?: false,
            guestMode = prefs[Keys.GUEST_MODE] ?: false,
            lockedVoiceName = prefs[Keys.LOCKED_VOICE_NAME],
            lockedTeluguVoiceName = prefs[Keys.LOCKED_TELUGU_VOICE_NAME],
            lockedVoiceLocaleMap = map,
            preferredSpeechLocale = prefs[Keys.PREFERRED_SPEECH_LOCALE] ?: "auto",
        )
    }

    suspend fun getSnapshot(): LocalSessionPrefs = prefsFlow.first()

    suspend fun setSetupCompleted(completed: Boolean) {
        context.nexPilotDataStore.edit { it[Keys.SETUP_COMPLETED] = completed }
    }

    suspend fun setServiceActive(active: Boolean) {
        context.nexPilotDataStore.edit { it[Keys.SERVICE_ACTIVE] = active }
    }

    suspend fun setGuestMode(enabled: Boolean) {
        context.nexPilotDataStore.edit { it[Keys.GUEST_MODE] = enabled }
    }

    suspend fun setPreferredSpeechLocale(localeTag: String) {
        context.nexPilotDataStore.edit { it[Keys.PREFERRED_SPEECH_LOCALE] = localeTag.ifBlank { "auto" } }
    }

    suspend fun setLockedVoiceName(name: String) {
        context.nexPilotDataStore.edit { it[Keys.LOCKED_VOICE_NAME] = name }
    }

    suspend fun setLockedTeluguVoiceName(name: String) {
        context.nexPilotDataStore.edit { it[Keys.LOCKED_TELUGU_VOICE_NAME] = name }
    }

    suspend fun setLockedVoiceForLang(langCode: String, name: String) {
        val key = when (langCode.lowercase()) {
            "te" -> Keys.LOCKED_TELUGU_VOICE_NAME
            "hi" -> Keys.LOCKED_HINDI_VOICE_NAME
            "ta" -> Keys.LOCKED_TAMIL_VOICE_NAME
            "kn" -> Keys.LOCKED_KANNADA_VOICE_NAME
            "ml" -> Keys.LOCKED_MALAYALAM_VOICE_NAME
            else -> Keys.LOCKED_VOICE_NAME
        }
        context.nexPilotDataStore.edit { it[key] = name }
    }

    suspend fun clearOnSignOut() {
        context.nexPilotDataStore.edit {
            it[Keys.SETUP_COMPLETED] = false
            it[Keys.SERVICE_ACTIVE] = false
            it[Keys.GUEST_MODE] = false
        }
    }
}
