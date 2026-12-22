package dev.lark.keyboard

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Measures swipe typing on real people's swipes: the public FUTO dataset (MIT license),
 * https://huggingface.co/datasets/futo-org/swipe.futo.org. It isn't in the repo; this runs only with
 * GLIDE_DATA set to one of its .jsonl files (or the start of one):
 *
 *     GLIDE_DATA=/path/test.jsonl ./gradlew testDebugUnitTest --rerun --tests '*GlideAccuracyTest' -i | grep GLIDE
 *
 * GLIDE_DUMP=file also writes each candidate's clues, to refit GlideDecoder.Weights (tools/fit_glide.py).
 */
class GlideAccuracyTest {
    class Swipe(val word: String, val x: FloatArray, val y: FloatArray)

    @Test
    fun accuracy() {
        val data = System.getenv("GLIDE_DATA").orEmpty()
        assumeTrue(data.isNotEmpty())
        val limit = System.getenv("GLIDE_LIMIT")?.toInt() ?: 5000
        val lexicon = GlideLexicon(GlideLexicon.parse(File("src/main/assets/words_en.txt").readLines().asSequence()))
        val known = HashSet<String>().apply { File("src/main/assets/words_en.txt").forEachLine { l -> l.substringBefore('\t').lowercase().let { add(it); add(it.replace("'", "")) } } }
        val decoder = GlideDecoder(lexicon)
        val dump = System.getenv("GLIDE_DUMP")?.takeIf { it.isNotEmpty() }?.let { File(it).bufferedWriter() }
        var n = 0; var unknown = 0; var top1 = 0; var top4 = 0; var nanos = 0L
        val byLength = sortedMapOf<Int, IntArray>()
        val misses = ArrayList<String>()
        val confused = HashMap<String, Int>()
        for (s in swipes(File(data)).take(limit)) {
            // The test sentences leave punctuation on, and some leave apostrophes out ("dont").
            val word = s.word.lowercase().replace('’', '\'').trim { !it.isLetter() }
            if (word.count { it.isLetter() } < 2) continue
            if (word !in known) { unknown++; continue }
            val t = System.nanoTime()
            val found = decoder.decode(s.x, s.y, QWERTY, if (dump != null) 40 else 4)
            nanos += System.nanoTime() - t
            n++
            val rank = found.indexOfFirst { it.word.text.lowercase().let { t -> t == word || t.replace("'", "") == word } }
            val len = byLength.getOrPut(word.length.coerceAtMost(9)) { IntArray(3) }
            len[0]++
            if (rank == 0) { top1++; len[1]++ } else if (rank > 0) confused.merge("$word as ${found[0].word.text}", 1, Int::plus)
            if (rank in 0..3) { top4++; len[2]++ } else if (misses.size < 40) misses += "$word -> ${found.take(4).joinToString("/") { it.word.text }}"
            dump?.apply {
                if (rank >= 0) found.forEachIndexed { i, m -> write("$n ${if (i == rank) 1 else 0} ${if (m.word.offensive) 1 else 0} ${m.features.joinToString(" ")}\n") }
            }
        }
        dump?.close()
        println("GLIDE $n swipes (${unknown} not in the list), first choice %.1f%%, top four %.1f%%, %.1f ms each, ${lexicon.size} words".format(100.0 * top1 / n, 100.0 * top4 / n, nanos / 1e6 / n))
        byLength.forEach { (l, c) -> println("GLIDE   $l letters: ${c[0]} swipes, first %.0f%%, top four %.0f%%".format(100.0 * c[1] / c[0], 100.0 * c[2] / c[0])) }
        println("GLIDE   confused: " + confused.entries.sortedByDescending { it.value }.take(70).joinToString { "${it.key} ${it.value}" })
        misses.forEach { println("GLIDE   miss $it") }
    }

    companion object {
        /** The recorded keyboard: keys a tenth of the width, three rows; heights in key widths. */
        private const val ROW = 56.77f / 42.2f
        val QWERTY = GlideLayout(FloatArray(26), FloatArray(26)).also { l ->
            listOf("qwertyuiop" to 0.5f, "asdfghjkl" to 1f, "zxcvbnm" to 2f).forEachIndexed { r, (keys, first) ->
                keys.forEachIndexed { i, c -> l.x[c - 'a'] = first + i; l.y[c - 'a'] = (r + 0.5f) * ROW }
            }
        }

        private val POINT = Regex(""""x":([-\d.eE]+),"y":([-\d.eE]+)""")
        private val DISTANCE = Regex(""""distance":([\d.eE+-]+)""")
        /** GLIDE_MAX_DISTANCE drops recordings the dataset itself finds far from their word (sets 2 to 5 are unfiltered). */
        private val maxDistance = System.getenv("GLIDE_MAX_DISTANCE")?.toFloatOrNull() ?: Float.MAX_VALUE
        fun swipes(file: File): Sequence<Swipe> = file.bufferedReader().lineSequence().filter { it.endsWith("}") }.mapNotNull { line ->
            if ((DISTANCE.find(line)?.groupValues?.get(1)?.toFloat() ?: 0f) > maxDistance) return@mapNotNull null
            val word = Regex(""""word":"([^"]*)"""").find(line)?.groupValues?.get(1) ?: return@mapNotNull null
            val points = POINT.findAll(line).map { it.groupValues[1].toFloat() to it.groupValues[2].toFloat() }.toList()
            if (points.size < 3) null
            else Swipe(word, FloatArray(points.size) { points[it].first * 10f }, FloatArray(points.size) { points[it].second * 3 * ROW })
        }
    }
}
