package dev.lark.keyboard

/** What the user can choose in settings: their phone's language where LarkBoard has it, or one of ours. */
enum class LanguageChoice(/** In itself, so whoever needs it can read it. */ private val own: String) {
    PHONE("Auto"), ENGLISH("English"), SPANISH("Español"), PORTUGUESE("Português"), FRENCH("Français (Canada)"), SWEDISH("Svenska");

    val label: String get() = if (this == PHONE) tr(own) else own
}

/** The language LarkBoard works in, for everything at once: speech, cleanup, keys, words and its own texts. */
object Lang {
    /** Every language but English. */
    val packs: List<LanguagePack> get() = listOf(Spanish, Portuguese, French, Swedish)

    /** Null for English, which the shared code holds itself. */
    @Volatile var pack: LanguagePack? = null
        private set
    /** The phone is set to something else than English, so its speech recognizer has to be asked for it. */
    @Volatile private var foreignPhone = false

    /** Sets the language from the user's choice and the phone's; true when that changed it. */
    fun choose(choice: LanguageChoice, phone: java.util.Locale): Boolean {
        foreignPhone = phone.language != "en"
        val wanted = when (choice) {
            LanguageChoice.PHONE -> packs.find { it.code == phone.language }
            LanguageChoice.ENGLISH -> null
            LanguageChoice.PORTUGUESE -> Portuguese
            LanguageChoice.SPANISH -> Spanish
            LanguageChoice.FRENCH -> French
            LanguageChoice.SWEDISH -> Swedish
        }
        return (wanted !== pack).also { pack = wanted }
    }

    fun choose(context: android.content.Context, prefs: Prefs): Boolean = choose(prefs.language, context.resources.configuration.locales[0])

    /** For tests. */
    internal fun use(pack: LanguagePack?) { this.pack = pack }

    /** What the recognizer is asked to listen for; null leaves an English phone to its own English. */
    val speech: String? get() = pack?.speech ?: if (foreignPhone) "en-US" else null

    val words: String get() = "words_${pack?.code ?: "en"}.txt"
    val nextWords: String get() = "next_${pack?.code ?: "en"}.bin"
    val emoji: String get() = pack?.let { "emoji_${it.code}.txt" } ?: "emoji.txt"
}

/** A fun style in another language: what [Style] itself holds in English. */
class Voice(val label: String, val voice: String, val example: String, val second: String = "", val standard: Boolean = true)

/** Everything LarkBoard needs to work in a language other than English. */
abstract class LanguagePack(
    /** As in the asset names: "pt". */
    val code: String,
    /** What the speech recognizer is asked to listen for. */
    val speech: String,
) {
    /** What Cloud calls this language's instructions: "PT_BASIC". Translations have the same in every language. */
    fun cloudName(style: Style) = if (style.isTranslation) style.name else "${code.uppercase()}_${style.name}"

    /** The app's own texts, by their English (see [tr]). */
    abstract val texts: Map<String, String>

    // Cleanup. The headings "Examples:" and "Example:" stay English: CleanupPrompt.chat and the Cloud gateway look for them.
    /** The fun styles there are in this language; the others stay out of sight. */
    abstract val voices: Map<Style, Voice>
    abstract val sharedExample: String
    protected abstract val basic: String
    protected abstract val grammar: String
    protected abstract val pro: String
    protected abstract fun dialect(v: Voice): String
    /** What the Basic and Grammar buttons are called. */
    protected abstract val basicLabel: String
    protected abstract val grammarLabel: String

    fun label(style: Style): String? = when (style) {
        Style.BASIC -> basicLabel
        Style.GRAMMAR -> grammarLabel
        Style.PRO -> "Pro"
        else -> voices[style]?.label
    }

    /** Null for a style this language doesn't have. */
    fun system(style: Style): String? = when (style) {
        Style.BASIC -> basic
        Style.GRAMMAR -> grammar
        Style.PRO -> pro
        else -> voices[style]?.let(::dialect)
    }

    /** [SpokenFixes]: what a small model gets wrong, fixed by rule before the basic cleanup. */
    abstract fun spokenFixes(transcript: String): String

    // Autocorrect and suggestions: what they know beyond the word list, which has the missing accents.
    abstract val classics: Map<String, String>
    /** Texting shorthand and spoken forms: typed on purpose. */
    abstract val casual: Set<String>
    /** Laughter, however long. */
    abstract val laugh: Regex
    /** Never offered out of the blue; typing them works like any other word. */
    abstract val unasked: Set<String>
    /** The accented form [lower] can only be after the text [ahead], if there is one: "que" after "¿". */
    open fun accentAfter(ahead: String, lower: String): String? = null

    /** The letter keys, row by row. */
    open val rows: List<String> = QWERTY
    /** Letters beyond A to Z that have a key of their own, in the order swiping counts them ([GlideLexicon.letter]). */
    val extraKeys: String by lazy { rows.joinToString("").filter { it !in 'a'..'z' } }
    /** Those are letters in their own right, so a word with one can't be swiped, or meant, over the plain letter. */
    open val extrasAreLetters: Boolean = false
    /** Words are freely joined into new ones ("lastbil" + "chaufför"): one made of two known words isn't a typo. */
    open val compounds: Boolean = false
    /** What can be joined to the front of a word with an apostrophe, which is then looked at without it: "l'" in "l'école". */
    open val elision: Regex? = null
    /** What holding a key offers, where it isn't the same as in English. */
    abstract val alternates: Map<String, String>

    /** Typos to run through once, so the first real one is quick, and words to put before them. */
    abstract val warmUp: List<String>
    abstract val warmUpAfter: String
    /** Debug builds: what holding the mic dictates. */
    abstract val sample: String

    companion object {
        val QWERTY = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

        /** "voce" for "você": without its accents, in small letters. */
        fun plain(word: String): String {
            val lower = word.lowercase()
            return if (lower.all { it.code < 128 }) lower
            else java.text.Normalizer.normalize(lower.replace("œ", "oe").replace("æ", "ae"), java.text.Normalizer.Form.NFD).filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        }
    }
}

/**
 * [english], one of the app's own texts, in the language LarkBoard works in ([Lang]); {0}, {1}… become [values].
 * The English stays where it's used; the other languages find theirs by it ([LanguagePack.texts]). TranslationTest checks that none is missing.
 */
fun tr(english: String, vararg values: Any?): String {
    var text = Lang.pack?.texts?.get(english) ?: english
    if (values.isEmpty()) return text
    // In one go: a value may itself hold a "{1}".
    text = PLACE.replace(text) { m -> values.getOrNull(m.groupValues[1].toInt())?.toString() ?: "" }
    return text
}

private val PLACE = Regex("""\{(\d)\}""")
