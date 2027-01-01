package dev.lark.keyboard

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Swipe typing: finds the words whose path over the keys best fits a finger's. All on the phone.
 *
 * The idea is the published one for shape writing (Kristensson & Zhai, SHARK2, 2004): every word has
 * an ideal path, straight from letter to letter; compare it with the finger's by position and by
 * shape, and weigh that against how common the word is. The weights in [GlideDecoder.Weights] were
 * fitted on real people's swipes (see GlideAccuracyTest).
 */

/** The words swiping can type, grouped by first and last letter. Build it off the main thread. */
class GlideLexicon(
    words: Sequence<Word>,
    /** Letters beyond Z with a key of their own ([LanguagePack.extraKeys]), */ extras: String = "",
    /** and whether their words can be swiped over the plain letters too ("mañana" over N). */ plainToo: Boolean = true,
) {
    /** [freq] is on a 0-255 log scale. [offensive] words aren't put first when something else fits. */
    class Word(val text: String, val freq: Int, val offensive: Boolean = false)

    internal class Entry(val word: Word, /** Letters 0-25 (from 26 on, the language's extra keys) in order, doubled ones once: the path. */ val path: ByteArray, /** Which path letters are doubled. */ val doubled: Int)

    private val buckets = arrayOfNulls<ArrayList<Entry>>(KEYS * KEYS)
    var size = 0
        private set

    /** [words] come most frequent first; the decoder relies on it. */
    init {
        val seen = HashSet<String>()
        for (w in words) {
            if (!seen.add(w.text)) continue
            val own = extras.isNotEmpty() && w.text.lowercase().any { it in extras }
            val entries = listOfNotNull(if (!own || plainToo) entry(w) else null, if (own) entry(w, extras) else null)
            entries.forEach(::add)
            if (entries.isNotEmpty()) size++
        }
    }

    private fun add(entry: Entry) {
        val b = entry.path.first() * KEYS + entry.path.last()
        (buckets[b] ?: ArrayList<Entry>().also { buckets[b] = it }).add(entry)
    }

    internal fun bucket(first: Int, last: Int): List<Entry> = buckets[first * KEYS + last] ?: emptyList()

    companion object {
        /** A to Z, then room for the keys a language has besides: Ñ, É, or Å, Ö and Ä. */
        const val KEYS = 29
        private const val LAST = 'a' + KEYS - 1

        /** The letter a key stands for, as swiping counts them, with a language's [extras] after Z; null for other signs. */
        fun letter(c: Char, extras: String = Lang.pack?.extraKeys.orEmpty()): Char? =
            if (c in 'a'..'z') c else extras.indexOf(c).let { if (it < 0) null else 'a' + 26 + it }

        /** One word a line, "word<TAB>frequency", with "!" after the frequency of offensive ones. */
        fun parse(lines: Sequence<String>): Sequence<Word> = lines.mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab <= 0) null
            else line.substring(tab + 1).let { f -> Word(line.substring(0, tab), f.trimEnd('!').toIntOrNull() ?: 0, f.endsWith('!')) }
        }

        /** Null for words a swipe can't type: other characters in them, or all on one key ("I", "mm"). */
        internal fun entry(w: Word, extras: String = ""): Entry? {
            val lower = w.text.lowercase()
            val letters = fold(if (extras.isEmpty()) lower else String(CharArray(lower.length) { i -> if (lower[i] in extras) letter(lower[i], extras)!! else lower[i] }))
            val path = ByteArray(letters.length)
            var n = 0
            var doubled = 0
            for (c in letters) {
                if (c == '\'' || c == '’' || c == '-') continue // "don't" is swiped d-o-n-t
                if (c !in 'a'..LAST) return null
                val k = (c - 'a').toByte()
                if (n > 0 && path[n - 1] == k) doubled = doubled or (1 shl min(n - 1, 31)) else path[n++] = k
            }
            return if (n < 2) null else Entry(w, path.copyOf(n), doubled)
        }

        private fun fold(s: String): String {
            val lower = s.lowercase()
            return if (lower.all { it.code < 128 }) lower
            else Normalizer.normalize(lower.replace("œ", "oe").replace("æ", "ae"), Normalizer.Form.NFD).filterNot { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        }
    }
}

/** Where the letters are: centers of a to z, in key widths, so one unit is one key across. */
class GlideLayout(val x: FloatArray, val y: FloatArray)

class GlideDecoder(private val lexicon: GlideLexicon, private val weights: Weights = Weights()) {

    /**
     * What each clue is worth, in the order of the constants below. Costs add up; the lowest total
     * wins. Fitted by tools/fit_glide.py, except scribbles (the eighth): people in the data didn't use
     * that gesture on purpose, so its weight is set by hand, for a deliberate one to win.
     */
    class Weights(val w: FloatArray = DEFAULT) {
        companion object {
            val DEFAULT = floatArrayOf(8.423f, 8.388f, 0.527f, 1.879f, 3.204f, 1.534f, 2.430f, 8f, 0.621f, 3.448f, 1.363f, 3.444f, 2.586f)
        }
    }

    class Match(val word: GlideLexicon.Word, val cost: Float, internal val features: FloatArray)

    /**
     * The words that best fit the finger's path [xs],[ys] (in key widths, like [layout]), best first.
     * Empty when nothing plausible does.
     */
    fun decode(xs: FloatArray, ys: FloatArray, layout: GlideLayout, limit: Int = 4, extra: GlideLexicon? = null): List<Match> {
        val path = Path.of(xs, ys) ?: return emptyList()
        val firsts = near(layout, path.x[0], path.y[0])
        val lasts = near(layout, path.x[N - 1], path.y[N - 1])
        // The best so far, cheapest first: twice as many as asked for, as two may differ only in capitals.
        val keep = limit * 2
        val best = ArrayList<Match>(keep + 1)
        val f = FloatArray(FEATURES)
        val scratch = Scratch()
        val w = weights.w
        for (first in firsts) for (last in lasts) {
            val sx = path.x[0] - layout.x[first]; val sy = path.y[0] - layout.y[first]
            val ex = path.x[N - 1] - layout.x[last]; val ey = path.y[N - 1] - layout.y[last]
            f[START_X] = sx * sx; f[START_Y] = sy * sy; f[END_X] = ex * ex; f[END_Y] = ey * ey
            val ends = w[START_X] * f[START_X] + w[START_Y] * f[START_Y] + w[END_X] * f[END_X] + w[END_Y] * f[END_Y]
            for (lex in listOfNotNull(lexicon, extra)) for (e in lex.bucket(first, last)) {
                // Every clue only adds cost, so a word is out once the cheap ones alone lose to the
                // best found; most never get to the careful comparison.
                val worst = if (best.size < keep) Float.MAX_VALUE else best.last().cost
                f[RARITY] = (255 - e.word.freq) * LOG_STEP
                var cost = ends + w[RARITY] * f[RARITY] + if (e.word.offensive) OFFENSIVE else 0f
                if (cost >= worst) { if (e.word.offensive) continue else break } // commonest first: the rest are rarer still
                val length = templateLength(e.path, layout)
                val ratio = abs(ln((path.length + 0.5f) / (length + 0.5f)))
                if (ratio > MAX_LENGTH_RATIO) continue // far too long or short to be this word
                f[LENGTH] = ratio
                cost += w[LENGTH] * ratio
                if (cost >= worst) continue
                f[TURNS] = turns(path, e, layout); f[SCRIBBLES] = scribbles(path, e, layout)
                cost += w[TURNS] * f[TURNS] + w[SCRIBBLES] * f[SCRIBBLES]
                if (cost >= worst) continue
                f[LETTERS] = letters(path, e, layout, scratch.row)
                cost += w[LETTERS] * f[LETTERS]
                if (cost >= worst) continue
                // A long word gives more evidence for the same average misfit.
                val long = e.path.size / 5f
                resample(e.path, layout, length, scratch.x, scratch.y)
                f[SHAPE] = shape(path, scratch.x, scratch.y); f[SHAPE_LONG] = f[SHAPE] * long
                cost += w[SHAPE] * f[SHAPE] + w[SHAPE_LONG] * f[SHAPE_LONG]
                if (cost >= worst) continue
                f[POSITION] = warp(path.x, path.y, scratch.x, scratch.y, scratch.row); f[POSITION_LONG] = f[POSITION] * long
                cost += w[POSITION] * f[POSITION] + w[POSITION_LONG] * f[POSITION_LONG]
                if (cost >= worst) continue
                var at = best.size
                while (at > 0 && best[at - 1].cost > cost) at--
                best.add(at, Match(e.word, cost, f.copyOf()))
                if (best.size > keep) best.removeAt(keep)
            }
        }
        // One entry per word however it's capitalized ("may", "May"): the likelier one. Shift gives the other.
        val seen = HashSet<String>()
        return best.asSequence().filter { seen.add(it.word.text.lowercase()) }.take(limit).toList()
    }

    private class Scratch { val x = FloatArray(N); val y = FloatArray(N); val row = FloatArray(N + 1) }

    /** Runs a few made-up swipes, so the first real one isn't slow while Android compiles this code. */
    fun warmUp() {
        val layout = GlideLayout(FloatArray(GlideLexicon.KEYS) { (it % 9) + 0.5f }, FloatArray(GlideLexicon.KEYS) { (it / 9) * 1.3f })
        repeat(12) { n -> decode(FloatArray(20) { n % 9 + it * 0.2f }, FloatArray(20) { it % 3 * 0.8f }, layout) }
    }

    // ---- The clues, each zero for a perfect fit and growing with the misfit ----

    /** Shape: how far apart the paths run once both are moved and scaled to match, for swipes off to one side. */
    private fun shape(p: Path, tx: FloatArray, ty: FloatArray): Float {
        var cx = 0f; var cy = 0f
        for (i in 0 until N) { cx += tx[i]; cy += ty[i] }
        cx /= N; cy /= N
        var size = 0.3f
        for (i in 0 until N) size = max(size, max(abs(tx[i] - cx), abs(ty[i] - cy)))
        var sum = 0f
        for (i in 0 until N) {
            val dx = p.nx[i] - (tx[i] - cx) / size
            val dy = p.ny[i] - (ty[i] - cy) / size
            sum += sqrt(dx * dx + dy * dy)
        }
        return sum / N
    }

    /** Letters: the finger should pass each one, in order. The cheapest way through, in squared distances. */
    private fun letters(p: Path, e: GlideLexicon.Entry, layout: GlideLayout, row: FloatArray): Float {
        for (i in 0 until N) row[i] = 0f
        for (k in e.path) {
            val kx = layout.x[k.toInt()]; val ky = layout.y[k.toInt()]
            var reach = Float.MAX_VALUE
            for (i in 0 until N) {
                val dx = p.x[i] - kx; val dy = p.y[i] - ky
                val c = row[i] + dx * dx + dy * dy
                if (c < reach) reach = c
                row[i] = reach
            }
        }
        return row[N - 1]
    }

    /** Turns: where the finger turned, it was probably on a letter of the word. */
    private fun turns(p: Path, e: GlideLexicon.Entry, layout: GlideLayout): Float {
        var sum = 0f
        for (t in p.turns) {
            var d = 1.5f * 1.5f
            for (k in e.path) {
                val dx = p.x[t] - layout.x[k.toInt()]; val dy = p.y[t] - layout.y[k.toInt()]
                d = min(d, dx * dx + dy * dy)
            }
            sum += sqrt(d)
        }
        return sum
    }

    /** Scribbles: going round on a key asks for that letter twice, like Swype's. */
    private fun scribbles(p: Path, e: GlideLexicon.Entry, layout: GlideLayout): Float {
        var sum = 0f
        for (s in p.scribbles) {
            var d = 1.5f
            e.path.forEachIndexed { i, k ->
                if (i < 32 && e.doubled ushr i and 1 == 1) d = min(d, hypot(s.first - layout.x[k.toInt()], s.second - layout.y[k.toInt()]))
            }
            sum += d
        }
        return sum
    }

    /** Letters whose key is close enough to ([x], [y]) to have been meant, nearest first. */
    private fun near(layout: GlideLayout, x: Float, y: Float): List<Int> {
        val d = FloatArray(layout.x.size) { hypot(layout.x[it] - x, layout.y[it] - y) }
        val limit = max(REACH, d.min() + 0.6f)
        return layout.x.indices.filter { d[it] <= limit }.sortedBy { d[it] }
    }

    private fun templateLength(path: ByteArray, layout: GlideLayout): Float {
        var length = 0f
        for (i in 1 until path.size) length += hypot(layout.x[path[i].toInt()] - layout.x[path[i - 1].toInt()], layout.y[path[i].toInt()] - layout.y[path[i - 1].toInt()])
        return length
    }

    /** [path]'s ideal line as [N] evenly spaced points. */
    private fun resample(path: ByteArray, layout: GlideLayout, length: Float, tx: FloatArray, ty: FloatArray) {
        val step = length / (N - 1)
        var i = 0 // the segment from path[i] to path[i + 1]
        var start = 0f
        var x0 = layout.x[path[0].toInt()]; var y0 = layout.y[path[0].toInt()]
        var x1 = layout.x[path[1].toInt()]; var y1 = layout.y[path[1].toInt()]
        var seg = hypot(x1 - x0, y1 - y0)
        for (n in 0 until N) {
            val at = n * step
            while (at > start + seg && i < path.size - 2) {
                start += seg; i++
                x0 = x1; y0 = y1
                x1 = layout.x[path[i + 1].toInt()]; y1 = layout.y[path[i + 1].toInt()]
                seg = hypot(x1 - x0, y1 - y0)
            }
            val f = if (seg == 0f) 0f else ((at - start) / seg).coerceIn(0f, 1f)
            tx[n] = x0 + (x1 - x0) * f; ty[n] = y0 + (y1 - y0) * f
        }
    }

    /**
     * Position: how far apart the two paths run on average, letting either get a little ahead of the
     * other (dynamic time warping within a band).
     */
    private fun warp(ax: FloatArray, ay: FloatArray, bx: FloatArray, by: FloatArray, row: FloatArray): Float {
        row.fill(Float.MAX_VALUE)
        for (i in 0 until N) {
            var diagonal = if (i == 0) 0f else Float.MAX_VALUE
            var left = Float.MAX_VALUE
            val lo = max(0, i - BAND); val hi = min(N - 1, i + BAND)
            if (lo > 0) diagonal = row[lo]
            for (j in lo..hi) {
                val up = row[j + 1]
                val dx = ax[i] - bx[j]; val dy = ay[i] - by[j]
                val d = sqrt(dx * dx + dy * dy)
                // Moving diagonally is free; stretching costs a little, so paths stay in step.
                val c = d + min(diagonal, min(up, left) + STRETCH)
                diagonal = up
                row[j + 1] = c
                left = c
            }
            if (lo > 0) row[lo] = Float.MAX_VALUE
            if (lo == 0) row[0] = Float.MAX_VALUE
        }
        return row[N] / N
    }

    /** A finger's path, cleaned up: evenly spaced, with its turns and scribbles picked out. */
    internal class Path(
        val x: FloatArray, val y: FloatArray, val length: Float,
        val nx: FloatArray, val ny: FloatArray, val turns: IntArray, val scribbles: List<Pair<Float, Float>>,
    ) {
        companion object {
            fun of(xs: FloatArray, ys: FloatArray): Path? {
                val px = ArrayList<Float>(xs.size); val py = ArrayList<Float>(xs.size)
                for (i in xs.indices) {
                    if (px.isEmpty() || hypot(xs[i] - px.last(), ys[i] - py.last()) > 0.02f) { px += xs[i]; py += ys[i] }
                }
                if (px.size < 2) return null
                val scribbles = takeScribbles(px, py)
                var length = 0f
                for (i in 1 until px.size) length += hypot(px[i] - px[i - 1], py[i] - py[i - 1])
                if (length < 0.3f) return null
                val x = FloatArray(N); val y = FloatArray(N)
                var seg = 0; var start = 0f
                for (n in 0 until N) {
                    val at = n * length / (N - 1)
                    var d = hypot(px[seg + 1] - px[seg], py[seg + 1] - py[seg])
                    while (at > start + d && seg < px.size - 2) {
                        start += d; seg++
                        d = hypot(px[seg + 1] - px[seg], py[seg + 1] - py[seg])
                    }
                    val f = if (d == 0f) 0f else ((at - start) / d).coerceIn(0f, 1f)
                    x[n] = px[seg] + (px[seg + 1] - px[seg]) * f; y[n] = py[seg] + (py[seg + 1] - py[seg]) * f
                }
                val cx = x.average().toFloat(); val cy = y.average().toFloat()
                var size = 0.3f
                for (i in 0 until N) size = max(size, max(abs(x[i] - cx), abs(y[i] - cy)))
                return Path(x, y, length, FloatArray(N) { (x[it] - cx) / size }, FloatArray(N) { (y[it] - cy) / size }, turns(x, y, length), scribbles)
            }

            /** Points where the path bends sharply: the sharpest within about half a key each way. */
            private fun turns(x: FloatArray, y: FloatArray, length: Float): IntArray {
                val reach = (0.5f / (length / (N - 1))).toInt().coerceIn(1, 6)
                val bend = FloatArray(N)
                for (i in reach until N - reach) {
                    val ax = x[i] - x[i - reach]; val ay = y[i] - y[i - reach]
                    val bx = x[i + reach] - x[i]; val by = y[i + reach] - y[i]
                    val m = hypot(ax, ay) * hypot(bx, by)
                    bend[i] = if (m < 1e-6f) 0f else 1f - (ax * bx + ay * by) / m // 0 straight on, 2 straight back
                }
                return (1 until N - 1).filter { i ->
                    bend[i] > 0.35f && (max(0, i - reach)..min(N - 1, i + reach)).all { bend[it] < bend[i] || (bend[it] == bend[i] && it >= i) }
                }.toIntArray()
            }

            /**
             * Finds stretches where the finger went round and round on one key, returns their centers,
             * and shortens each to a point, so the rest compares as if it had passed straight over.
             */
            private fun takeScribbles(px: ArrayList<Float>, py: ArrayList<Float>): List<Pair<Float, Float>> {
                val found = ArrayList<Pair<Float, Float>>()
                var i = 0
                while (i < px.size - 3) {
                    var minX = px[i]; var maxX = minX; var minY = py[i]; var maxY = minY
                    var travelled = 0f; var end = -1
                    for (j in i + 1 until px.size) {
                        minX = min(minX, px[j]); maxX = max(maxX, px[j]); minY = min(minY, py[j]); maxY = max(maxY, py[j])
                        if (maxX - minX > SCRIBBLE_SIZE || maxY - minY > SCRIBBLE_SIZE) break
                        travelled += hypot(px[j] - px[j - 1], py[j] - py[j - 1])
                        if (travelled > SCRIBBLE_TRAVEL) end = j
                    }
                    if (end > 0) {
                        val cx = (i..end).map { px[it] }.average().toFloat(); val cy = (i..end).map { py[it] }.average().toFloat()
                        found += cx to cy
                        for (j in end downTo i + 1) { px.removeAt(j); py.removeAt(j) }
                        px[i] = cx; py[i] = cy
                    }
                    i++
                }
                if (px.size < 2) { px += px[0] + 0.01f; py += py[0] }
                return found
            }
        }
    }

    companion object {
        /** Points each path is compared at. */
        internal const val N = 40
        private const val BAND = 6
        private const val STRETCH = 0.1f
        /** How far, in keys, a swipe may start or end from the letter it means. */
        private const val REACH = 1.3f
        private const val MAX_LENGTH_RATIO = 0.8f
        /** One frequency step is a factor of 1.15. */
        private const val LOG_STEP = 0.1398f
        private const val OFFENSIVE = 3f
        private const val SCRIBBLE_SIZE = 0.85f
        private const val SCRIBBLE_TRAVEL = 2.2f
        // The clues, by place in Weights and Match.features.
        private const val POSITION = 0
        private const val SHAPE = 1
        private const val LETTERS = 2
        private const val TURNS = 3
        private const val START_X = 4
        private const val END_X = 5
        private const val LENGTH = 6
        private const val SCRIBBLES = 7
        private const val RARITY = 8
        private const val POSITION_LONG = 9
        private const val SHAPE_LONG = 10
        private const val START_Y = 11
        private const val END_Y = 12
        private const val FEATURES = 13
    }
}
