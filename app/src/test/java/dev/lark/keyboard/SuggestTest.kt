package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SuggestTest {
    private val words = GlideLexicon.parse(File("src/main/assets/words_en.txt").readLines().asSequence()).toList()
    private val next = NextWords(File("src/main/assets/next_en.bin").readBytes())
    private val auto = Autocorrect(words)
    private val suggester = Suggester(words, next, auto)

    private fun suggest(text: String, n: Int = 3): List<String> {
        val typed = text.takeLastWhile { it.isLetter() || it == '\'' }
        return suggester.suggest(typed, text.removeSuffix(typed), emptyList(), true, false, n).map { it.text }
    }

    @Test
    fun offersTheNextWord() {
        for ((text, word) in listOf("I'm on my " to "way", "see you " to "tomorrow", "let me " to "know", "Thank you so " to "much", "ok. sounds " to "good"))
            assertTrue("$text: ${suggest(text, 5)}", word in suggest(text, 5))
        assertTrue(suggest("I want to ", 5).none { it == "die" || it == "kill" })
        assertTrue(suggest("Kaelyn ").isEmpty())
    }

    @Test
    fun finishesWords() {
        for ((text, word) in listOf("see you tom" to "tomorrow", "happy birt" to "birthday", "tommor" to "tomorrow", "good mor" to "morning", "the appoin" to "appointment"))
            assertTrue("$text: ${suggest(text)}", word in suggest(text))
        assertTrue(suggester.suggest("Tomo", "", emptyList(), true, true, 3).any { it.text == "Tomorrow" })
        assertTrue(suggester.suggest("kae", "ask ", listOf("Kaelyn"), true, false, 3).any { it.text == "Kaelyn" })
    }

    @Test
    fun showsWhatAutocorrectWillDo() {
        val s = suggester.suggest("teh", "on ", emptyList(), true, false, 3)
        assertEquals("teh", s[0].text); assertTrue(s[0].keeps)
        assertEquals("the", s[1].text); assertTrue(s[1].replaces)
    }

    @Test
    fun usesTheWordsBefore() {
        val likely = suggester.likelihood("I got a message ")
        assertEquals("from", auto.meant("form", likely))
        assertNull(auto.meant("form", suggester.likelihood("fill out the ")))
        fun likes(ahead: String, a: String, b: String): Boolean {
            val l = suggester.likelihood(ahead)
            fun says(w: String) = l(w, words.first { it.text == w }.freq)
            return says(a) > says(b)
        }
        assertTrue(likes("me ", "too", "to")); assertTrue(likes("want ", "to", "too"))
    }
}
