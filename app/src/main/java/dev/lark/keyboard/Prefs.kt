package dev.lark.keyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/** Settings, stored encrypted on the device. The API key never leaves this store except to call the API. */
class Prefs(context: Context) {

    private val app = context.applicationContext

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        "lark_secure_prefs",
        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
        context.applicationContext,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    var apiKey: String
        get() = prefs.getString(KEY_API_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_API_KEY, value.trim()).apply()

    var model: String
        get() = prefs.getString(KEY_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        set(value) = prefs.edit().putString(KEY_MODEL, value.trim()).apply()

    /**
     * Which engine cleans up dictation. Until the user picks one: Gemma once its model is
     * downloaded (on-device, and unlike Nano it never takes focus from the app being typed in,
     * which makes Chrome hide the keyboard), otherwise Gemini Nano (free, on-device, no key).
     */
    var engine: Engine
        get() = prefs.getString(KEY_ENGINE, null)?.let { runCatching { Engine.valueOf(it) }.getOrNull() }
            ?: if (GemmaModel(app).file.exists()) Engine.GEMMA else Engine.NANO
        set(value) = prefs.edit().putString(KEY_ENGINE, value.name).apply()

    /** When false, the raw transcript is inserted without an AI pass. */
    var refineEnabled: Boolean
        get() = prefs.getBoolean(KEY_REFINE, true)
        set(value) = prefs.edit().putBoolean(KEY_REFINE, value).apply()

    /** Light or dark for the keyboard and this app; SYSTEM follows the phone. */
    var theme: ThemeMode
        get() = prefs.getString(KEY_THEME, null)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
            ?: ThemeMode.SYSTEM
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        private const val KEY_API_KEY = "anthropic_api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_REFINE = "refine_enabled"
        private const val KEY_ENGINE = "engine"
        private const val KEY_THEME = "theme"
    }
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark");

    /** Whether to draw dark, given the phone's own setting. */
    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}
