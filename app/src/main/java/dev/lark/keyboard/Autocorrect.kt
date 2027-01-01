package dev.lark.keyboard

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Fixes typos in tapped words, from the same word list as swipe typing. All on the phone.
 *
 * It is cautious: a word it knows is never changed (but for missing apostrophes and capitals, as in
 * "dont" and "monday"), nor is anything that looks deliberate, like a name or an abbreviation. For
 * the rest it weighs how likely the slip is (a neighboring key, two letters swapped) against how
 * common the word is, and leaves alone what isn't a clear case.
 */
class Autocorrect(words: List<GlideLexicon.Word>, /** Null for English. */ private val pack: LanguagePack? = null) {

    private class Entry(val word: GlideLexicon.Word, val letters: String)

    /** Every spelling by its lowercase form, commonest first. */
    private val known = HashMap<String, MutableList<GlideLexicon.Word>>(words.size * 2)
    private val byLength = Array(MAX_LENGTH + 2) { ArrayList<Entry>() }
    /** Not in English: the words with accents by what they are without, commonest first ("esta" → está). */
    private val accented = HashMap<String, MutableList<GlideLexicon.Word>>()

    init {
        for (w in words) {
            known.getOrPut(w.text.lowercase()) { ArrayList(1) } += w
            val letters = (if (pack != null) LanguagePack.plain(w.text) else w.text.lowercase()).filter { it != '\'' }
            if (pack != null && !w.offensive && letters != w.text.lowercase()) accented.getOrPut(letters) { ArrayList(1) } += w
            if (letters.length in 2..MAX_LENGTH + 1 && letters.all { it in 'a'..'z' }) byLength[letters.length] += Entry(w, letters)
        }
    }

    /**
     * What [typed] should have been, best guess first; empty when it's fine or unclear.
     * [own] are the user's dictionary words; [sentenceStart] says a capital first letter means nothing.
     * [likely] is how much the words before speak for a word (see [NextWords.bonus]): it chooses among
     * the words a typo could be, but doesn't make a typo of anything. [ahead] is the text before it.
     */
    fun fix(typed: String, own: Collection<String> = emptyList(), sentenceStart: Boolean = false, likely: ((String, Int) -> Float)? = null, ahead: String = ""): List<String> {
        if (typed.isEmpty() || typed.length > MAX_LENGTH || typed.any { !(it in 'a'..'z' || it in 'A'..'Z' || it == '\'' || (pack != null && it.lowercaseChar() in pack.extraKeys)) }) return emptyList()
        if (own.any { it.equals(typed, ignoreCase = true) }) return emptyList()
        // Capitals inside a word, or starting one mid-sentence, were put there on purpose.
        if (typed.drop(1).any { it.isUpperCase() } || (typed[0].isUpperCase() && !sentenceStart)) return emptyList()
        val lower = typed.lowercase()
        fun cased(s: String) = if (typed[0].isUpperCase()) s.replaceFirstChar { it.uppercase() } else s

        pack?.elision?.find(typed)?.let { start ->
            // "l'ecole": what's after the apostrophe is the word, unless the whole is one ("aujourd'hui", "c'est").
            if (lower in known) return emptyList()
            return fix(typed.substring(start.value.length), own, likely = null).map { start.value + it }
        }
        if (pack != null) {
            if (lower in pack.casual || pack.laugh.matches(lower)) return emptyList()
            (pack.accentAfter(ahead, lower) ?: pack.classics[lower])?.let { return listOf(cased(it)) }
            // Left out the accents: "voce", "nao". Where both are words ("esta", "e"), only when the plain one is rare.
            val with = accented[lower].orEmpty()
            val without = known[lower]?.firstOrNull { it.text == lower }
            if (with.isNotEmpty() && with[0].freq > (without?.freq ?: 0) + ACCENT_FREQ) return with.take(OFFERED).map { cased(it.text) }
        } else if (lower == "i") return if (typed == "i") listOf("I") else emptyList()
        if (pack == null) (CONTRACTIONS[lower] ?: CLASSICS[lower])?.let { return listOf(cased(it)) }
        if (pack == null && lower in CASUAL) return emptyList()
        known[lower]?.let { spellings ->
            // Known, but only with a capital: "monday", "i'm". Short ones ("la", "pm") are too often something else.
            val only = spellings.singleOrNull()?.text ?: return emptyList()
            val proper = only != lower && only[0].isUpperCase() && only.drop(1).none { it.isUpperCase() }
            val sure = lower.startsWith("i'") || (lower.length >= 4 && spellings[0].freq >= PROPER_FREQ)
            return if (proper && sure && typed[0].isLowerCase()) listOf(only) else emptyList()
        }
        val letters = (if (pack != null) LanguagePack.plain(lower) else lower).filter { it != '\'' }
        if (letters.length < 3) return emptyList()
        if (pack?.compounds == true && isCompound(lower)) return emptyList()

        val allowed = when (letters.length) { 3 -> 5.5f; 4 -> 7.5f; in 5..7 -> 11f; else -> 14f }
        val guesses = guess(letters, own, allowed, UNKNOWN, likely, lower.filter { it in pack?.extraKeys.orEmpty() })
        // Two words about as likely as each other: a guess would be wrong half the time.
        if (guesses.size > 1 && letters.length <= 4 && guesses[1].second - guesses[0].second < 0.7f) return emptyList()
        return guesses.take(OFFERED).map { cased(it.first) }
    }

    /**
     * The word [typed] was probably meant to be when it's a word itself but the ones before call for a
     * similar one, as in "a message form you". Only a suggestion: it may well be right as it is.
     */
    fun meant(typed: String, likely: (String, Int) -> Float): String? {
        val lower = typed.lowercase()
        val word = known[lower]?.firstOrNull() ?: return null
        if (lower.length !in 2..MAX_LENGTH || lower.any { it !in 'a'..'z' }) return null
        val asIs = (255 - word.freq) * LOG_STEP - likely(word.text, word.freq)
        return guess(lower, emptyList(), 5.5f, Float.MAX_VALUE, likely).firstOrNull { it.first.lowercase() != lower }
            ?.takeIf { it.second < asIs - 1f }?.first
    }

    /** The words [letters] could be a slip for, with how unlikely each is (slip, rarity, and what comes before), likeliest first. */
    private fun guess(letters: String, own: Collection<String>, allowed: Float, unknown: Float, likely: ((String, Int) -> Float)?,
        /** The language's own letters that were typed: on purpose, as each has a key. */ extras: String = ""): List<Pair<String, Float>> {
        val row = Array(3) { FloatArray(MAX_LENGTH + 3) }
        val best = ArrayList<Pair<String, Float>>()
        fun consider(word: String, wordLetters: String, rarity: Float) {
            val worst = if (best.size < GUESSES) unknown else best.last().second
            if (rarity >= worst) return
            val lost = if (extras.isEmpty()) 0f else 5f * extras.count { it !in word.lowercase() }
            val slip = lost + slip(letters, wordLetters, min(allowed, worst - rarity), row)
            if (slip > allowed || slip + rarity >= worst || best.any { it.first.equals(word, ignoreCase = true) }) return
            best += word to slip + rarity
            best.sortBy { it.second }
            if (best.size > GUESSES) best.removeAt(GUESSES)
        }
        for (w in own) {
            val l = w.lowercase().filter { it != '\'' }
            if (l.all { it in 'a'..'z' } && abs(l.length - letters.length) <= 1) consider(w, l, OWN_RARITY)
        }
        for (n in (letters.length - 1).coerceIn(2, MAX_LENGTH + 1)..(letters.length + 1)) for (e in byLength[n]) {
            if (!e.word.offensive) consider(e.word.text, e.letters, (255 - e.word.freq) * LOG_STEP)
        }
        if (likely == null) return best
        return best.map { (word, cost) -> word to cost - CONTEXT_SAYS * likely(word, known[word.lowercase()]?.firstOrNull()?.freq ?: OWN_FREQ) }.sortedBy { it.second }
    }

    /** "Lastbilschaufför": two words that are common enough, joined as they are or with an S. */
    private fun isCompound(lower: String): Boolean = (3..lower.length - 3).any { i ->
        fun word(s: String) = s.length >= 3 && known[s]?.any { it.freq >= COMPOUND_FREQ } == true
        word(lower.substring(i)) && (word(lower.substring(0, i)) || lower[i - 1] == 's' && word(lower.substring(0, i - 1)))
    }

    /** How unlikely it is to type [t] for [w]: the cheapest way there in slips, or over [limit]. */
    internal fun slip(t: String, w: String, limit: Float, rows: Array<FloatArray> = Array(3) { FloatArray(MAX_LENGTH + 3) }): Float {
        var before = rows[0]; var last = rows[1]; var now = rows[2]
        last[0] = 0f
        for (j in 1..w.length) last[j] = last[j - 1] + missing(w, j - 1)
        for (i in 1..t.length) {
            now[0] = last[0] + extra(t, i - 1)
            var least = now[0]
            for (j in 1..w.length) {
                var c = last[j - 1] + if (t[i - 1] == w[j - 1]) 0f else swap(t[i - 1], w[j - 1], first = i == 1 && j == 1)
                c = min(c, last[j] + extra(t, i - 1))
                c = min(c, now[j - 1] + missing(w, j - 1))
                if (i > 1 && j > 1 && t[i - 1] == w[j - 2] && t[i - 2] == w[j - 1] && t[i - 1] != t[i - 2]) c = min(c, before[j - 2] + 3f)
                now[j] = c
                least = min(least, c)
            }
            if (least > limit) return Float.MAX_VALUE
            val spare = before; before = last; last = now; now = spare
        }
        return last[w.length]
    }

    /** Typed one letter for another: easy for neighboring keys, less so for vowels, unlikely otherwise. */
    private fun swap(a: Char, b: Char, first: Boolean): Float =
        (if (NEAR[(a - 'a') * 26 + (b - 'a')]) 5f else if (a in VOWELS && b in VOWELS) 5.5f else 10f) + if (first) 1.5f else 0f

    /** Left out letter [j] of the word: easiest when it's one of a pair. */
    private fun missing(w: String, j: Int) = if (j > 0 && w[j - 1] == w[j]) 3f else if (j == 0) 8f else 5.5f

    /** Typed letter [i] too many: easiest when it repeats the last, or is next to a letter that belongs. */
    private fun extra(t: String, i: Int) = when {
        i > 0 && t[i - 1] == t[i] -> 3f
        i > 0 && NEAR[(t[i] - 'a') * 26 + (t[i - 1] - 'a')] -> 5f
        i + 1 < t.length && NEAR[(t[i] - 'a') * 26 + (t[i + 1] - 'a')] -> 5f
        else -> 7f
    }

    companion object {
        private const val MAX_LENGTH = 24
        /** How many words are weighed against what comes before, and how many are offered. */
        private const val GUESSES = 6
        private const val OFFERED = 3
        /** What the words before are worth next to the slip itself. */
        private const val CONTEXT_SAYS = 0.7f
        private const val OWN_FREQ = 150
        /** How much commoner the accented word must be than the plain one: about 60 times (1.15 a step). */
        private const val ACCENT_FREQ = 30
        private const val LOG_STEP = 0.1398f
        /** Slip and rarity together must come in under this: how unlikely a word we don't know is on purpose. */
        private const val UNKNOWN = 28.5f
        private const val OWN_RARITY = 15f
        private const val PROPER_FREQ = 95
        private const val COMPOUND_FREQ = 75
        private const val VOWELS = "aeiou"

        /** Whether two letters' keys touch. */
        private val NEAR = BooleanArray(26 * 26).also { near ->
            val x = FloatArray(26); val y = FloatArray(26)
            listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f).forEachIndexed { r, (keys, start) ->
                keys.forEachIndexed { i, c -> x[c - 'a'] = start + i; y[c - 'a'] = r.toFloat() }
            }
            for (a in 0 until 26) for (b in 0 until 26) near[a * 26 + b] = a != b && hypot(x[a] - x[b], y[a] - y[b]) < 1.2f
        }

        /** Never words of their own without the apostrophe ("its", "well" and "were" are, so they aren't here). */
        private val CONTRACTIONS = listOf(
            "don't", "can't", "won't", "didn't", "doesn't", "isn't", "aren't", "wasn't", "weren't", "hasn't", "haven't", "hadn't",
            "couldn't", "wouldn't", "shouldn't", "I'm", "I've", "you're", "you've", "you'll", "they're", "they've", "they'll", "we've",
            "that's", "that'll", "what's", "there's", "here's", "where's", "who's", "how's", "he's", "she's", "it'll", "ain't", "y'all", "could've", "should've", "would've",
        ).associateBy { it.lowercase().replace("'", "") }

        /** Well-known misspellings that look just as close to another word. */
        private val CLASSICS = mapOf("wierd" to "weird", "helo" to "hello", "thier" to "their", "alot" to "a lot", "wich" to "which", "truely" to "truly",
            "untill" to "until", "freind" to "friend", "occured" to "occurred", "tounge" to "tongue", "definatly" to "definitely", "tommorrow" to "tomorrow")

        /** Texting shorthand: typed on purpose. */
        private val CASUAL = ("brb tbh lmk omw idc ngl smh wyd wtf imo imho hmu rn ttyl fr ong tysm ty np jk nvm pls plz thx tho thru wya gn gm hbu istg " +
            "ikr eta fyi afk irl dm dms bc cuz coz abt msg pic pics lol lmao rofl omg idk btw asap diy hr hrs min mins sec tmrw tmw tom ur u r k kk ok " +
            "yall gonna wanna gotta kinda sorta dunno lemme gimme haha hahaha hehe lil bro sis fam vid vids app apps wifi mon tue tues wed thu thur thurs fri sat sun").split(" ").toHashSet()
    }
}
