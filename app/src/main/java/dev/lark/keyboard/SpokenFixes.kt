package dev.lark.keyboard

/**
 * Fixes made by rule before the basic cleanup, where a small model is unreliable. Gemma turns
 * "meet at 3 no 4" into "meet at 3 or 4" even with that exact case as an example in its prompt.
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

    fun apply(transcript: String): String = transcript.replace(NUMBER_CORRECTION, "")
}
