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

    /** The user's own Ollama server ("http://192.168.1.20:11434") and the model picked from its list. */
    var ollamaUrl: String
        get() = prefs.getString(KEY_OLLAMA_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OLLAMA_URL, value.trim()).apply()
    var ollamaModel: String
        get() = prefs.getString(KEY_OLLAMA_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OLLAMA_MODEL, value).apply()

    /** The user's own OpenAI-compatible server (its base URL, ending in /v1), its key if it needs one, and the model. */
    var openaiUrl: String
        get() = prefs.getString(KEY_OPENAI_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OPENAI_URL, value.trim()).apply()
    var openaiKey: String
        get() = prefs.getString(KEY_OPENAI_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OPENAI_KEY, value.trim()).apply()
    var openaiModel: String
        get() = prefs.getString(KEY_OPENAI_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_OPENAI_MODEL, value).apply()

    /** How far a dictation is cleaned up before it goes in. ADVANCED until the user picks (BASIC before 0.24). */
    var cleanupLevel: CleanupLevel
        get() = prefs.getString(KEY_LEVEL, null)?.let { runCatching { CleanupLevel.valueOf(it) }.getOrNull() }
            ?: CleanupLevel.ADVANCED
        set(value) = prefs.edit().putString(KEY_LEVEL, value.name).apply()

    /** Whether the keyboard has fun styles at all. */
    var funOn: Boolean
        get() = prefs.getBoolean(KEY_FUN_ON, true)
        set(value) = prefs.edit().putBoolean(KEY_FUN_ON, value).apply()

    /** Buttons under "⋯" that translate into LarkBoard's other languages. */
    var translate: Boolean
        get() = prefs.getBoolean(KEY_TRANSLATE, false)
        set(value) = prefs.edit().putBoolean(KEY_TRANSLATE, value).apply()

    /** The languages there are buttons for while [translate] is on: all, until the user takes some away. */
    var translations: Set<Style>
        get() = prefs.getString(KEY_NO_BUTTON, "").orEmpty().split(',').let { off -> Style.translations.filter { it.name !in off }.toSet() }
        set(value) {
            // What's off is kept, over every language LarkBoard works in: the one it's in now isn't offered, but may be later.
            val now = Style.translations.toSet()
            val before = prefs.getString(KEY_NO_BUTTON, "").orEmpty().split(',').filter { name -> name.isNotEmpty() && now.none { it.name == name } }
            prefs.edit().putString(KEY_NO_BUTTON, (before + (now - value).map { it.name }).joinToString(",")).apply()
        }

    /** What the keyboard's "⋯" offers. */
    val moreStyles: Set<Style> get() = (if (translate) translations else emptySet()) + if (funOn) funStyles else emptySet()

    /** The fun styles the keyboard's "⋯" offers while [funOn], picked for each language: they don't all have the same. */
    var funStyles: Set<Style>
        get() = prefs.getString(funKey, null)?.let { saved -> saved.split(',').let { names -> Style.dialects.filter { it.name in names } } }?.toSet()
            ?: Style.dialects.filter { it.standard }.toSet()
        set(value) = prefs.edit().putString(funKey, value.joinToString(",") { it.name }).apply()

    /** When an engine elsewhere fails, have one on the phone do the job. Only matters while the phone has one ready. */
    var localFallback: Boolean
        get() = prefs.getBoolean(KEY_FALLBACK, false)
        set(value) = prefs.edit().putBoolean(KEY_FALLBACK, value).apply()

    /** Leave background voices out of dictation. */
    var quietBackground: Boolean
        get() = prefs.getBoolean(KEY_QUIET, true)
        set(value) = prefs.edit().putBoolean(KEY_QUIET, value).apply()

    /** A third symbols page with terminal keys (Esc, Tab, Ctrl, arrows) and shell shortcuts. */
    var toolKeys: Boolean
        get() = prefs.getBoolean(KEY_TOOLS, false)
        set(value) = prefs.edit().putBoolean(KEY_TOOLS, value).apply()

    /** Fix typos in tapped words. */
    var autocorrect: Boolean
        get() = prefs.getBoolean(KEY_AUTOCORRECT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOCORRECT, value).apply()

    /** Swipe typing: slide over a word's letters to type it. */
    var glide: Boolean
        get() = prefs.getBoolean(KEY_GLIDE, true)
        set(value) = prefs.edit().putBoolean(KEY_GLIDE, value).apply()

    /** Words offered above the keys while typing. */
    var suggestions: Boolean
        get() = prefs.getBoolean(KEY_SUGGEST, true)
        set(value) = prefs.edit().putBoolean(KEY_SUGGEST, value).apply()

    /** On a wide screen (unfolded, sideways, a tablet), half of the keys at each edge. */
    var splitWide: Boolean
        get() = prefs.getBoolean(KEY_SPLIT, true)
        set(value) = prefs.edit().putBoolean(KEY_SPLIT, value).apply()

    /** The language LarkBoard works in ([Lang]). */
    var language: LanguageChoice
        get() = prefs.getString(KEY_LANGUAGE, null)?.let { runCatching { LanguageChoice.valueOf(it) }.getOrNull() } ?: LanguageChoice.PHONE
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.name).apply()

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
        private const val KEY_LEVEL = "cleanup_level"
        private const val KEY_GLIDE = "swipe_typing"
        private const val KEY_FALLBACK = "local_fallback"
        private const val KEY_TOOLS = "tool_keys"
        private const val KEY_AUTOCORRECT = "autocorrect"
        private const val KEY_LANGUAGE = "language"
        private val funKey get() = KEY_FUN + Lang.pack?.let { "_${it.code}" }.orEmpty()
        private const val KEY_FUN = "fun_styles"
        private const val KEY_FUN_ON = "fun_on"
        private const val KEY_TRANSLATE = "translate"
        private const val KEY_NO_BUTTON = "translate_not_to"
        private const val KEY_SUGGEST = "suggestions"
        private const val KEY_SPLIT = "split_wide"
        private const val KEY_QUIET = "quiet_background"
        private const val KEY_OLLAMA_URL = "ollama_url"
        private const val KEY_OLLAMA_MODEL = "ollama_model"
        private const val KEY_OPENAI_URL = "openai_url"
        private const val KEY_OPENAI_KEY = "openai_key"
        private const val KEY_OPENAI_MODEL = "openai_model"
    }
}

/** What goes in when a dictation ends. The strip's buttons still switch to any other version. */
enum class CleanupLevel(private val english: String, private val englishDetail: String, /** Made from the basic cleanup; null for that itself. */ val style: Style?) {
    BASIC("Basic", "Punctuation added and fillers like “um” removed. Your words stay as you said them.", null),
    ADVANCED("Advanced", "Basic, plus grammar mistakes fixed. The same as tapping Grammar.", Style.GRAMMAR),
    PROFESSIONAL("Professional", "Reworded to sound friendly and professional. The same as tapping Pro.", Style.PRO),
    ;

    val label: String get() = tr(english)
    val detail: String get() = tr(englishDetail)
}

enum class ThemeMode(private val english: String) {
    SYSTEM("System"), LIGHT("Light"), DARK("Dark");

    val label: String get() = tr(english)

    /** Whether to draw dark, given the phone's own setting. */
    fun isDark(systemDark: Boolean) = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}
