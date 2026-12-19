package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class SpokenFixesTest {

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

    @Test fun numbersInsideWordsDontCount() {
        assertEquals("route66 no 7 is closed", SpokenFixes.apply("route66 no 7 is closed"))
    }
}
