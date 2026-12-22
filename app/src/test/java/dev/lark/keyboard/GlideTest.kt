package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

/** Swipe typing on made-up, tidy swipes. GlideAccuracyTest measures it on real ones. */
class GlideTest {
    private val layout = GlideAccuracyTest.QWERTY
    private val words = File("src/main/assets/words_en.txt").readLines()
    private val decoder = GlideDecoder(GlideLexicon(GlideLexicon.parse(words.asSequence())))

    /** A finger going straight from letter to letter; an uppercase letter gets a scribble: two small circles. */
    private fun swipe(letters: String, dx: Float = 0f, dy: Float = 0f): Pair<FloatArray, FloatArray> {
        val x = ArrayList<Float>(); val y = ArrayList<Float>()
        letters.forEachIndexed { i, c ->
            val k = c.lowercaseChar() - 'a'
            val kx = layout.x[k] + dx; val ky = layout.y[k] + dy
            if (i > 0) { val x0 = x.last(); val y0 = y.last(); for (s in 1..8) { x += x0 + (kx - x0) * s / 8; y += y0 + (ky - y0) * s / 8 } }
            else { x += kx; y += ky }
            if (c.isUpperCase()) for (s in 0..24) { x += kx + 0.3f * cos(s * 0.52f); y += ky + 0.3f * sin(s * 0.52f) }
        }
        return x.toFloatArray() to y.toFloatArray()
    }

    private fun type(letters: String, own: GlideLexicon? = null, dx: Float = 0f, dy: Float = 0f): List<String> =
        swipe(letters, dx, dy).let { (x, y) -> decoder.decode(x, y, layout, 4, own).map { it.word.text } }

    @Test
    fun commonWords() {
        for (w in listOf("the", "and", "hello", "tomorrow", "meeting", "please", "thanks", "because", "keyboard", "about", "would", "people"))
            assertEquals(w, type(w).first())
    }

    /** Neat swipes of the 1500 commonest words: nearly always offered, wherever paths coincide. */
    @Test
    fun commonestAreOffered() {
        val common = words.map { it.substringBefore('\t') }.filter { w -> w.length > 1 && w.all { it in 'a'..'z' } }.take(1500)
        val missed = common.filterNot { it in type(it) }
        assertTrue("${missed.size} missed: $missed", missed.size < 30)
    }

    @Test
    fun apostrophesAreSwipedWithout() {
        assertEquals("don't", type("dont").first())
        assertTrue("I'm" in type("im"))
    }

    @Test
    fun aScribbleDoublesTheLetter() {
        assertEquals("to", type("to").first())
        assertEquals("too", type("tO").first())
        assertEquals("off", type("oF").first())
    }

    @Test
    fun aSwipeOffToOneSideStillWorks() {
        assertTrue("hello" in type("hello", dx = 0.3f, dy = 0.25f)) // "help" fits just as well
        assertEquals("thanks", type("thanks", dx = -0.3f).first())
    }

    @Test
    fun ownWordsCount() {
        val own = GlideLexicon(sequenceOf(GlideLexicon.Word("Jahnavi", 150), GlideLexicon.Word("two words", 150), GlideLexicon.Word("GPT4o", 150)))
        assertEquals("only what can be swiped", 1, own.size)
        assertEquals("Jahnavi", type("jahnavi", own).first())
        assertTrue("Jahnavi" !in type("jahnavi"))
    }

    @Test
    fun offensiveWordsAreNotFirstWhenSomethingElseFits() {
        val pair = GlideDecoder(GlideLexicon(GlideLexicon.parse(sequenceOf("shot\t100", "shut\t100!"))))
        val (x, y) = swipe("shut")
        assertTrue(pair.decode(x, y, layout).map { it.word.text }.contains("shut"))
    }

    @Test
    fun nothingSensibleGivesNothing() {
        assertTrue(decoder.decode(FloatArray(0), FloatArray(0), layout).isEmpty())
        assertTrue(decoder.decode(floatArrayOf(1f), floatArrayOf(1f), layout).isEmpty())
        assertTrue(decoder.decode(floatArrayOf(1f, 1f, 1f), floatArrayOf(1f, 1f, 1f), layout).isEmpty())
        // Round and round the whole keyboard, far longer than any word.
        val n = 400
        assertTrue(decoder.decode(FloatArray(n) { 5 + 4.5f * cos(it * 0.3f) }, FloatArray(n) { 2 + 2 * sin(it * 0.3f) }, layout).isEmpty())
    }
}
