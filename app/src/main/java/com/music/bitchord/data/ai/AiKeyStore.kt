package com.music.bitchord.data.ai

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.BuildConfig
import com.music.bitchord.auth.EncryptedPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Encrypted-at-rest storage for the user's optional Google Gemini API key and
 * preferred model.
 *
 * Priority order:
 * 1. User-entered key saved in [EncryptedPrefs] (`bitchord_ai`)
 * 2. Optional build-time `BuildConfig.GEMINI_API_KEY` (supplied via local.properties / CI secret)
 * 3. Blank — falls back seamlessly to open-source Wikipedia + MusicBrainz + YouTube reports.
 */
object AiKeyStore {
    private const val PREFS_ENCRYPTED = "bitchord_ai"
    private const val PREFS_PLAIN_FALLBACK = "bitchord_ai_plain"
    private const val KEY_GEMINI_API_KEY = "gemini_api_key"
    private const val KEY_GEMINI_MODEL = "gemini_model"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _customApiKey = MutableStateFlow("")
    val customApiKey: StateFlow<String> = _customApiKey.asStateFlow()

    private val _selectedModel = MutableStateFlow(GeminiModel.DEFAULT)
    val selectedModel: StateFlow<GeminiModel> = _selectedModel.asStateFlow()

    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        val store = EncryptedPrefs.open(context, PREFS_ENCRYPTED, PREFS_PLAIN_FALLBACK)
        prefs = store
        _customApiKey.value = store.getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()
        val storedModelId = store.getString(KEY_GEMINI_MODEL, null)
        val resolvedModel = GeminiModel.fromId(storedModelId)
        _selectedModel.value = resolvedModel
        if (storedModelId != null && storedModelId.trim() != resolvedModel.id) {
            store.edit().putString(KEY_GEMINI_MODEL, resolvedModel.id).apply()
        }
        _revision.value++
    }

    /** Returns the active Gemini API key (user override first, then optional BuildConfig). */
    fun effectiveApiKey(): String =
        _customApiKey.value.ifBlank { BuildConfig.GEMINI_API_KEY.trim() }

    fun keyOrigin(): AiKeyOrigin = when {
        _customApiKey.value.isNotBlank() -> AiKeyOrigin.USER_CUSTOM
        BuildConfig.GEMINI_API_KEY.trim().isNotBlank() -> AiKeyOrigin.BUILD_CONFIG
        else -> AiKeyOrigin.NONE
    }

    fun hasAnyKey(): Boolean = keyOrigin() != AiKeyOrigin.NONE

    fun setCustomApiKey(key: String) {
        val cleaned = key.trim()
        _customApiKey.value = cleaned
        prefs?.edit()?.putString(KEY_GEMINI_API_KEY, cleaned)?.apply()
        _revision.value++
    }

    fun clearCustomApiKey() {
        _customApiKey.value = ""
        prefs?.edit()?.remove(KEY_GEMINI_API_KEY)?.apply()
        _revision.value++
    }

    fun setSelectedModel(model: GeminiModel) {
        _selectedModel.value = model
        prefs?.edit()?.putString(KEY_GEMINI_MODEL, model.id)?.apply()
        _revision.value++
    }
}
