package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenFixesTest {
    private val pack = Lang.pack
    @org.junit.Before fun english() { Lang.pack = null }
    @org.junit.After fun back() { Lang.pack = pack }


    @Test fun aNumberTakenBackKeepsOnlyTheReplacement() {
        assertEquals("can we meet at 4 tomorrow", SpokenFixes.apply("can we meet at 3 no 4 tomorrow"))
        assertEquals("the meeting is at 2 30 in the big room", SpokenFixes.apply("the meeting is at 3 no wait 2 30 in the big room"))
        assertEquals("pick me up at 6:15", SpokenFixes.apply("pick me up at 6:30 I mean 6:15"))
        assertEquals("we need five chairs", SpokenFixes.apply("we need four sorry five chairs"))
        assertEquals("at 8 tonight", SpokenFixes.apply("at 7 o'clock, actually, 8 tonight"))
    }

    @Test fun ordinarySentencesAreUntouched() {
        for (text in listOf(
            "no I can't make it at 3",
            "I have 3 kids no pets",
            "3 or 4 people is fine",
            "call me no later than 5",
        )) assertEquals(text, SpokenFixes.apply(text))
    }

    @Test fun umsAndUhsGo() {
        assertEquals("so can we bring the report", SpokenFixes.apply("um so can we uh bring the umm report"))
        assertEquals("so, at 4", SpokenFixes.apply("Um, so, at 3 no uh 4"))
        for (text in listOf("uh huh", "uh oh that's bad", "uh-huh sure", "the umbrella", "she went to UM", "um"))
            assertEquals(text, SpokenFixes.apply(text))
    }

    @Test fun aLeftoverYouKnowGoes() {
        assertEquals("Bring the report, the one from last week.", SpokenFixes.after("Bring the report, you know, the one from last week."))
        assertEquals("Bring the report? The one from last week.", SpokenFixes.after("Bring the report? You know, the one from last week."))
        for (text in listOf("You know the owner.", "Do you know, by any chance?", "I know you know, and that's fine."))
            assertEquals(text, SpokenFixes.after(text))
    }

    @Test fun numbersInsideWordsDontCount() {
        assertEquals("route66 no 7 is closed", SpokenFixes.apply("route66 no 7 is closed"))
    }
}
