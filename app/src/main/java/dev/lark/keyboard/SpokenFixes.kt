package dev.lark.keyboard

/**
 * Fixes made by rule before the basic cleanup, where a small model is unreliable. Gemma turns
 * "meet at 3 no 4" into "meet at 3 or 4" even with that exact case as an example in its prompt, and Qwen
 * leaves in the "um"s.
 * The Original button still shows exactly what was said.
 */
internal object SpokenFixes {

    private const val NUMBER = """(?:\d{1,4}(?::\d{2})?|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)"""
    private const val MARKER = """(?:no wait|wait no|no|wait|i mean|sorry|actually|or rather)"""

    /** A number, a correction marker, then another number: the first one was taken back. */
    private val NUMBER_CORRECTION = Regex(
        """(?<![\p{L}\p{N}])$NUMBER(?:\s*o'?clock)?\s*,?\s+$MARKER\s*,?\s+(?=$NUMBER(?![\p{L}]))""",
        RegexOption.IGNORE_CASE,
    )

    /** "um" and "uh", which are never words of the message; but "uh-huh" and "uh oh" are, and "UM" can be. */
    private val FILLER = Regex("""(?<![\p{L}\p{N}'’-])(?:[Uu]m+|[Uu]h+|[Uu]hm+|[Ee]rm+)(?![\p{L}\p{N}'’-])(?!\s+(?:huh|oh)(?!\p{L}))\s*,?\s*""")

    /** "You know" between commas is filler. Opening a sentence it can be the sentence ("You know, some of them would"), so that stays. */
    private val YOU_KNOW_INSIDE = Regex(""",\s+you know,""", RegexOption.IGNORE_CASE)

    /** Run on what the AI returns: takes out a "you know" that it punctuated but left in. */
    fun after(cleaned: String): String = if (Lang.pack != null) cleaned else cleaned.replace(YOU_KNOW_INSIDE, ",")

    fun apply(transcript: String): String {
        Lang.pack?.let { return it.spokenFixes(transcript) }
        val spoken = transcript.replace(FILLER, "").trim()
        // Nothing but "um": leave it, rather than insert nothing.
        return spoken.ifEmpty { transcript }.replace(NUMBER_CORRECTION, "")
    }
}
