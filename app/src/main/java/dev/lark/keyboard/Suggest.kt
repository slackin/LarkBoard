package dev.lark.keyboard

/**
 * Which words tend to follow which, from counts of word pairs and triples in everyday English
 * (`assets/next_en.bin`, built and described by tools/make_nextwords.py). It offers the next word, and helps
 * swipe typing and autocorrect tell "from" from "form" by the words before. Nothing is learned
 * from, or kept of, what the user types.
 */
class NextWords(private val data: ByteArray) {

    /** The two words before the cursor, as ids; 0 for one it doesn't know. */
    class Context internal constructor(internal val before: Int, internal val last: Int)

    private val words: Array<String>
    private val ids: HashMap<String, Int>
    /** Contexts in order, "word before last" in the high half and "last word" in the low one, and where each is. */
    private val keys: IntArray
    private val places: IntArray

    private fun u8(at: Int) = data[at].toInt() and 0xff
    private fun u16(at: Int) = (u8(at) shl 8) or u8(at + 1)

    init {
        require(String(data, 0, 4, Charsets.US_ASCII) == "LNW1") { "Not a next-word file" }
        val n = u16(4)
        ids = HashMap(n * 2)
        var at = 6
        words = Array(n + 1) { id ->
            if (id == 0) "" else String(data, at + 1, u8(at), Charsets.UTF_8).also { at += 1 + u8(at); ids[it.lowercase()] = id }
        }
        val contexts = (u16(at) shl 16) or u16(at + 2)
        at += 4
        keys = IntArray(contexts)
        places = IntArray(contexts)
        for (i in 0 until contexts) {
            keys[i] = (u16(at) shl 16) or u16(at + 2)
            places[i] = at + 4
            at += 7 + 3 * u16(at + 5)
        }
    }

    /** What comes before the cursor ends with: a finished word, or the start of a sentence. */
    fun context(before: String): Context {
        val found = ArrayList<Int>()
        for (m in (if (Lang.pack?.elision != null) JOINED_TOKEN else TOKEN).findAll(before)) {
            val c = m.value[0]
            when {
                c in ".!?\n" -> found += START
                // What starts a question is counted apart, where the language marks it (make_nextwords.py).
                c in "¿¡" -> (if (m.value.last() == '¿') ids["¿"] ?: START else START).let { if (found.lastOrNull() != it) found += it }
                c.isLetter() -> found += id(m.value.lowercase().replace('’', '\''))
                c !in ",;:-–—\"“”" -> found += 0
            }
        }
        if (found.isEmpty()) return Context(0, START)
        return Context(if (found.size > 1) found[found.size - 2] else START, found.last())
    }

    /** French: "l'école" counts as "école", and "crois-moi" as "moi", unless the whole is common enough to be known ("c'est", "peut-être"). */
    private fun id(word: String): Int {
        ids[word]?.let { return it }
        val elision = Lang.pack?.elision ?: return 0
        val rest = word.substring(elision.find(word)?.value?.length ?: 0)
        return ids[rest] ?: ids[rest.substringAfterLast('-')] ?: 0
    }

    private fun place(before: Int, last: Int): Int = keys.binarySearch((before shl 16) or last).let { if (it < 0) -1 else places[it] }

    private fun listed(place: Int, word: Int): Int {
        val n = u16(place + 1)
        for (i in 0 until n) if (u16(place + 3 + 2 * i) == word) return u8(place + 3 + 2 * n + i)
        return -1
    }

    /**
     * How much likelier the words before make [word] (of frequency [freq]) than it is by itself, as a
     * logarithm: above zero for "way" after "on my", below for a word that doesn't belong. Zero when
     * there's nothing to go by.
     */
    fun bonus(context: Context, word: String, freq: Int): Float {
        if (context.last == 0) return 0f
        val id = ids[word.lowercase()] ?: -1
        val pair = place(0, context.last)
        if (pair < 0) return 0f
        val alone = aloneCost(freq)
        var left = 0f
        if (context.before != 0) {
            val triple = place(context.before, context.last)
            if (triple >= 0) {
                val c = listed(triple, id)
                if (c >= 0) return alone - c / 10f
                left = u8(triple) / 10f
            }
        }
        val c = listed(pair, id)
        return if (c >= 0) alone - left - c / 10f else -left - u8(pair) / 10f
    }

    /** The likeliest next words that start with [prefix] (in small letters), best first. */
    fun next(context: Context, count: Int, prefix: String = ""): List<String> {
        if (context.last == 0) return emptyList()
        val out = LinkedHashSet<String>()
        for (before in if (context.before != 0) intArrayOf(context.before, 0) else intArrayOf(0)) {
            val place = place(before, context.last)
            if (place < 0) continue
            for (i in 0 until u16(place + 1)) {
                if (out.size == count) return out.toList()
                val id = u16(place + 3 + 2 * i)
                val word = words[id]
                if (id != START && word.startsWith(prefix, ignoreCase = true) && (prefix.isNotEmpty() || word.lowercase().let { it !in UNASKED && it !in Lang.pack?.unasked.orEmpty() })) out += word
            }
        }
        return out.toList()
    }

    companion object {
        internal const val START = 1
        private val TOKEN = Regex("""\p{L}+(?:['’]\p{L}+)*|[.!?\n]+|[¿¡]+|[^\s\p{L}.!?¿¡]+""")
        private val JOINED_TOKEN = Regex("""\p{L}+(?:['’-]\p{L}+)*|[.!?\n]+|[¿¡]+|[^\s\p{L}.!?¿¡]+""")
        /** -ln of a word's own probability, from its frequency (0-255, a factor of 1.15 a step). */
        internal fun aloneCost(freq: Int) = (255 - freq) * 0.1398f - 1.6f
        /** Never offered out of the blue; typing them works like any other word. */
        private val UNASKED = ("die dies died dying dead death kill kills killed killing killer murder murdered suicide rape raped shoot shot " +
            "hang drunk drugs drug sex sexy naked fat ugly stupid idiot dumb cancer hate jail prison gun guns bomb pregnant divorce divorced hell damn").split(" ").toHashSet()
    }
}

/** The words offered above the keys while typing: how the one begun could end, or what could come next. */
class Suggester(words: List<GlideLexicon.Word>, private val next: NextWords, private val auto: Autocorrect) {

    /** [replaces]: what space will put in on its own (autocorrect). [keeps]: exactly what was typed, to be left alone. */
    data class Suggestion(val text: String, val replaces: Boolean = false, val keeps: Boolean = false)

    private class Entry(val lower: String, val word: GlideLexicon.Word)
    /** By spelling, to find those that start with something. */
    private val sorted: List<Entry> = words.filter { !it.offensive }.map { Entry(it.text.lowercase(), it) }.sortedBy { it.lower }
    private val common: List<GlideLexicon.Word> = words.filter { !it.offensive && it.freq >= COMMON && it.text.length > 4 }

    /** What the text before the word being typed says about which word it is. */
    fun likelihood(ahead: String): (String, Int) -> Float {
        val context = next.context(ahead)
        return { word, freq -> next.bonus(context, word, freq) }
    }

    /** Reorders what a swipe could have been by the words before it: "to" and "too" are the same swipe. */
    fun rank(matches: List<GlideDecoder.Match>, ahead: String): List<GlideDecoder.Match> {
        val likely = likelihood(ahead)
        return matches.sortedBy { it.cost - SWIPE_SAYS * likely(it.word.text, it.word.freq) }
    }

    /**
     * Up to [count] suggestions for [typed], the start of a word ("" before a new one), after the text [ahead].
     * [correct]: autocorrect will look at this word, so show what it would do.
     */
    fun suggest(typed: String, ahead: String, own: Collection<String>, correct: Boolean, sentenceStart: Boolean, count: Int): List<Suggestion> {
        // "l'éc": the word after the apostrophe, unless it's the start of a whole one ("aujourd'h").
        Lang.pack?.elision?.find(typed)?.takeIf { it.value.length < typed.length && !startsAWord(typed.lowercase()) }?.let { start ->
            return suggest(typed.substring(start.value.length), ahead, own, correct, false, count).map { it.copy(text = start.value + it.text) }
        }
        val context = next.context(ahead)
        if (typed.isEmpty()) return next.next(context, count).map { Suggestion(it) }
        val likely = { word: String, freq: Int -> next.bonus(context, word, freq) }
        fun cased(s: String) = when {
            typed.length > 1 && typed.none { it.isLowerCase() } -> s.uppercase()
            typed[0].isUpperCase() -> s.replaceFirstChar { it.uppercase() }
            else -> s
        }
        val out = ArrayList<Suggestion>()
        fun add(s: Suggestion) {
            if (out.size < count && out.none { it.text.equals(s.text, ignoreCase = true) }) out += s
        }
        val fixes = auto.fix(typed, own, sentenceStart, likely, ahead)
        val endings = endings(typed.lowercase(), context, own).map(::cased).filter { !it.equals(typed, ignoreCase = true) }
        if (fixes.isNotEmpty() && correct) {
            add(Suggestion(typed, keeps = true))
            // Not through add: "i" to "I" differs from the typed word in capitals only.
            out += Suggestion(fixes[0], replaces = true)
        } else if (fixes.isEmpty()) {
            // A real word, but another one fits far better here: "a message form you".
            auto.meant(typed, likely)?.let { add(Suggestion(cased(it))) }
        }
        endings.take(if (fixes.size > 1 && count > 3) count - out.size - 1 else count).forEach { add(Suggestion(it)) }
        fixes.forEach { add(Suggestion(it)) }
        return out
    }

    private fun startsAWord(prefix: String): Boolean =
        sorted.getOrNull(sorted.binarySearchBy(prefix) { it.lower }.let { if (it < 0) -it - 1 else it })?.lower?.startsWith(prefix) == true

    /** Words that start with [prefix], or nearly do, likeliest first. */
    private fun endings(prefix: String, context: NextWords.Context, own: Collection<String>): List<String> {
        val cost = HashMap<String, Float>()
        fun consider(text: String, freq: Int, slip: Float = 0f) {
            // Showing "their" or "there" costs nothing, unlike typing it: the words before get their full say.
            val c = NextWords.aloneCost(freq) - next.bonus(context, text, freq) + slip
            if (c < (cost[text] ?: Float.MAX_VALUE)) cost[text] = c
        }
        var from = sorted.binarySearchBy(prefix) { it.lower }.let { if (it < 0) -it - 1 else it }
        while (from > 0 && sorted[from - 1].lower == prefix) from--
        // The commonest, and those the words before call for.
        val best = java.util.PriorityQueue<Entry>(ENOUGH + 1, compareBy { it.word.freq })
        val expected = next.next(context, ENOUGH, prefix).mapTo(HashSet()) { it.lowercase() }
        while (from < sorted.size && sorted[from].lower.startsWith(prefix)) {
            val e = sorted[from++]
            if (e.lower in expected) consider(e.word.text, e.word.freq)
            best += e
            if (best.size > ENOUGH) best.poll()
        }
        best.forEach { consider(it.word.text, it.word.freq) }
        for (w in own) if (w.startsWith(prefix, ignoreCase = true)) consider(w, OWN_FREQ)
        if (cost.size < 3 && prefix.length >= 4 && prefix.all { it in 'a'..'z' }) {
            // Begun with a typo: "tommor" is on its way to "tomorrow".
            for (w in common) {
                if (w.text.length <= prefix.length || w.text[0] != prefix[0] || !w.text.all { it in 'a'..'z' }) continue
                var slip = Float.MAX_VALUE
                for (n in prefix.length - 1..prefix.length + 1) if (n <= w.text.length) slip = minOf(slip, auto.slip(prefix, w.text.substring(0, n), 6f))
                if (slip <= 6f) consider(w.text, w.freq, slip)
            }
        }
        val seen = HashSet<String>()
        return cost.entries.sortedBy { it.value }.map { it.key }.filter { seen.add(it.lowercase()) }
    }

    companion object {
        private const val ENOUGH = 12
        private const val COMMON = 90
        private const val OWN_FREQ = 150
        /** What the words before are worth next to the swipe: about what a word's own frequency is (GlideDecoder.Weights). */
        private const val SWIPE_SAYS = 0.5f
    }
}
