package dev.lark.keyboard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The user's personal dictionary: words spelled their way (names, products, jargon),
 * each with the mishearings the speech recognizer produced for it.
 *
 * Used three ways: as hints to the speech recognizer, to replace known mishearings
 * in the transcript, and as a vocabulary list for the cleanup engine.
 */
class Dictionary(context: Context) {

    data class Entry(val word: String, val heardAs: Set<String>)

    private val prefs = context.applicationContext.getSharedPreferences("dictionary", Context.MODE_PRIVATE)

    fun entries(): List<Entry> {
        val json = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val heard = o.optJSONArray("heardAs") ?: JSONArray()
                Entry(o.getString("word"), (0 until heard.length()).map { heard.getString(it) }.toSet())
            }
        }.getOrDefault(emptyList())
    }

    fun words(): List<String> = entries().map { it.word }

    /**
     * Adds [word], remembering [heard] as a way the recognizer misspells it (if it differs).
     * Adding to an existing word keeps its earlier mishearings.
     */
    fun add(word: String, heard: String? = null) {
        val w = word.trim()
        if (w.isEmpty()) return
        val h = heard?.trim()?.takeIf { it.isNotEmpty() && !it.equals(w, ignoreCase = false) }
        val list = entries().toMutableList()
        val i = list.indexOfFirst { it.word.equals(w, ignoreCase = true) }
        val previous = if (i >= 0) list.removeAt(i) else null
        // A mishearing belongs to one word only.
        val cleaned = list.map { e -> if (h != null) e.copy(heardAs = e.heardAs.filterNot { it.equals(h, true) }.toSet()) else e }
        val heardAs = (previous?.heardAs.orEmpty() + listOfNotNull(h)).toSet()
        save(cleaned + Entry(w, heardAs))
    }

    fun remove(word: String) = save(entries().filterNot { it.word == word })

    /** Replaces known mishearings with the user's spelling (whole words, any case). */
    fun applyTo(text: String): String = applyEntries(entries(), text)

    private fun save(list: List<Entry>) {
        val arr = JSONArray()
        list.sortedBy { it.word.lowercase() }.forEach { e ->
            arr.put(JSONObject().put("word", e.word).put("heardAs", JSONArray(e.heardAs.sorted())))
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val KEY = "entries"

        private fun wholeWord(s: String) =
            Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(s) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)

        /**
         * Casing only an unusual word has: a capital after the first letter ("iPhone", "LiteRT")
         * or a digit ("GPT4o"). A word like that never means anything else in lowercase, so its
         * casing can be fixed everywhere. A plain capitalized word ("Will", "Mark") can't: "will"
         * is usually just "will". The cleanup engine gets those from the vocabulary instead, and
         * a mishearing the user saved ("will" for "Will") still applies, since they chose it.
         */
        internal fun hasDistinctiveCasing(word: String): Boolean =
            word.any { it.isDigit() } ||
                (word.drop(1).any { it.isUpperCase() } && word.any { it.isLowerCase() })

        internal fun applyEntries(entries: List<Entry>, text: String): String {
            var out = text
            for (e in entries) {
                for (h in e.heardAs.sortedByDescending { it.length }) {
                    out = wholeWord(h).replace(out) { e.word }
                }
                if (hasDistinctiveCasing(e.word)) {
                    out = wholeWord(e.word).replace(out, Regex.escapeReplacement(e.word))
                }
            }
            return out
        }
    }
}
