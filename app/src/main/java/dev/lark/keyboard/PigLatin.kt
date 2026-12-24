package dev.lark.keyboard

/**
 * Pig Latin, by its rules rather than an AI's guess: the consonants a word starts with move to its end,
 * followed by "ay" ("milk" to "ilkmay"); a word that starts with a vowel gets "way" ("on" to "onway").
 * Numbers, links, email addresses, @names and #tags stay as they are.
 */
object PigLatin {
    private val SKIP_OR_WORD = Regex("""\S*(?:://|\w@\w|\w\.\w)\S*|[@#]\w+|\p{L}+(?:['’]\p{L}+)*""")
    /** "qu" goes together ("quick", "square"); y is a consonant only at the start ("yellow", but "my" and "style"). */
    private val START = Regex("""^(?:y(?=[aeiou])|(?:[^\Waeiouy\d_]*qu)|[^\Waeiouy\d_]+)""", RegexOption.IGNORE_CASE)

    fun of(text: String): String = SKIP_OR_WORD.replace(text) { m -> if (m.value.all { it.isLetter() || it in "'’" }) word(m.value) else m.value }

    private fun word(w: String): String {
        val start = START.find(w)?.value.orEmpty()
        val shouted = w.length > 1 && w.none { it.isLowerCase() }
        val made = if (start.isEmpty()) w + "way" else if (start.length == w.length) w + "ay" else w.drop(start.length) + start.lowercase() + "ay"
        return when {
            shouted -> made.uppercase()
            w[0].isUpperCase() -> made.replaceFirstChar { it.uppercase() }
            else -> made
        }
    }
}
