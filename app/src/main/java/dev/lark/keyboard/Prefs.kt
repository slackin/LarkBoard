package dev.lark.keyboard

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

/** Settings, stored encrypted on the device. The API key never leaves this store except to call the API. */
class Prefs(context: Context) {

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
     * Which engine cleans up dictation. Gemma until the user picks (settings asks on first run):
     * it runs on most phones, on-device, and unlike Nano never takes focus from the app being
     * typed in. Until its model is downloaded, dictation goes in uncleaned with a note to get it.
     */
    var engine: Engine
        get() = prefs.getString(KEY_ENGINE, null)?.let { runCatching { Engine.valueOf(it) }.getOrNull() }
            ?: Engine.GEMMA
        set(value) = prefs.edit().putString(KEY_ENGINE, value.name).apply()

    /** Whether the user has picked an engine yet (settings asks once, on first run). */
    val engineChosen: Boolean get() = prefs.contains(KEY_ENGINE)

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
