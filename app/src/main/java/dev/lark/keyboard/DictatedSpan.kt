package dev.lark.keyboard

/**
 * Finds a voice insert in a field again after the user edited it, so "Use original" can always
 * replace it. When the text went in, Lark kept the field's text on each side of it; whatever
 * now sits between the parts of those that are still unchanged is the dictated text, edited
 * or not. (If the user also edited the text next to it, that edit counts as part of it.)
 */
internal object DictatedSpan {

    /** [start, end) in [full] of the dictated text, given the text that was [before] and [after] it. */
    fun locate(full: String, before: String, after: String): Pair<Int, Int> {
        var start = 0
        while (start < before.length && start < full.length && full[start] == before[start]) start++
        var tail = 0
        while (tail < after.length && tail < full.length - start &&
            full[full.length - 1 - tail] == after[after.length - 1 - tail]
        ) tail++
        return start to full.length - tail
    }

    /**
     * False when nothing around the insert survives: probably a different field (some apps give
     * every field the same id), so swapping there would replace text that isn't the user's dictation.
     */
    fun plausible(full: String, before: String, after: String): Boolean {
        if (before.isEmpty() && after.isEmpty()) return true
        val (start, end) = locate(full, before, after)
        return start > 0 || end < full.length
    }
}
