package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutocorrectTest {
    private val auto = Autocorrect(GlideLexicon.parse(File("src/main/assets/words_en.txt").readLines().asSequence()).toList())

    @Test
    fun fixesTypos() {
        val wrong = mapOf(
            "teh" to "the", "adn" to "and", "taht" to "that", "recieve" to "receive", "definately" to "definitely", "tommorow" to "tomorrow",
            "wnat" to "want", "becuase" to "because", "thabks" to "thanks", "helo" to "hello", "seperate" to "separate", "untill" to "until",
            "wierd" to "weird", "freind" to "friend", "beleive" to "believe", "tonigjt" to "tonight", "goign" to "going", "whst" to "what",
            "thsnk" to "thank", "peoole" to "people", "mornimg" to "morning", "abiut" to "about", "woth" to "with", "realy" to "really",
            "dont" to "don't", "im" to "I'm", "thats" to "that's", "i" to "I", "monday" to "Monday", "shoukd" to "should", "keybaord" to "keyboard",
            "messsage" to "message", "meetting" to "meeting", "appoinment" to "appointment", "remembr" to "remember", "probaly" to "probably",
        )
        val bad = wrong.filter { (typed, right) -> auto.fix(typed).firstOrNull() != right }.map { "${it.key} -> ${auto.fix(it.key)}" }
        assertTrue("wrong: $bad", bad.isEmpty())
        assertEquals("The", auto.fix("Teh", sentenceStart = true).first())
    }

    @Test
    fun leavesTheRestAlone() {
        val fine = ("the its well were ill id shell lol tbh brb lmk hmu ngl omw hmm ugh la pm us may will mark hello going gonna " +
            "Jahnavi Kaelyn iPhone NASA GPT TV colonialpool halcyon xkcd asdfgh hjkl zzz").split(" ")
        val changed = fine.filter { auto.fix(it).isNotEmpty() }.map { "$it -> ${auto.fix(it)}" }
        assertTrue("changed: $changed", changed.isEmpty())
        assertTrue(auto.fix("kaelyn", own = listOf("Kaelyn")).isEmpty())
        assertEquals("Jahnavi", auto.fix("jahnvai", own = listOf("Jahnavi")).first())
    }
}
