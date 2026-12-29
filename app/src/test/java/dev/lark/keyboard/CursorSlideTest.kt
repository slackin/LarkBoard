package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CursorSlideTest {
    @Test fun movesByCharactersAndStopsAtTheEnds() {
        val s = CursorSlide("hello world", 100, 5)
        assertTrue(s.move(3)); assertEquals(108, s.at); assertEquals("hello wo", s.before); assertEquals("rld", s.after)
        assertTrue(s.move(-20)); assertEquals(100, s.at)
        assertFalse(s.move(-1))
        assertTrue(s.move(50)); assertEquals(111, s.at)
        assertFalse(s.move(1))
    }

    @Test fun neverStopsInsideACharacter() {
        val s = CursorSlide("a\uD83D\uDE00e\u0301b", 0, 0)
        s.move(1); assertEquals(1, s.at)
        s.move(1); assertEquals(3, s.at) // the emoji
        s.move(1); assertEquals(5, s.at) // e with its accent
        s.move(-1); assertEquals(3, s.at)
        s.move(-1); assertEquals(1, s.at)
    }

    @Test fun emptyTextGoesNowhere() {
        val s = CursorSlide("", 0, 0)
        assertFalse(s.move(1)); assertFalse(s.move(-1))
    }
}
