package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictatedSpanTest {

    private fun span(full: String, before: String, after: String): String {
        val (s, e) = DictatedSpan.locate(full, before, after)
        return full.substring(s, e)
    }

    @Test fun findsTheInsertUnchanged() {
        assertEquals(" Can we meet at 4?", span("Hi. Can we meet at 4? Thanks", "Hi.", " Thanks"))
    }

    @Test fun findsTheInsertAfterEditsInsideIt() {
        assertEquals(" Can we meet Friday at noon instead?", span("Hi. Can we meet Friday at noon instead? Thanks", "Hi.", " Thanks"))
        assertEquals("", span("Hi. Thanks", "Hi.", " Thanks")) // the user deleted all of it
    }

    @Test fun anEmptyFieldMeansTheWholeText() {
        assertEquals("Totally rewritten by hand", span("Totally rewritten by hand", "", ""))
    }

    @Test fun textTypedRightAfterTheInsertCountsAsPartOfIt() {
        assertEquals("Can we meet at 4? Also bring snacks", span("Can we meet at 4? Also bring snacks", "", ""))
    }

    @Test fun anEditToTheTextBeforeItIsIncluded() {
        // "Hi." became "Hey." while editing: the span starts where the text first differs.
        assertEquals("ey. Can we meet?", span("Hey. Can we meet?", "Hi.", ""))
    }

    @Test fun repeatedCharactersAtTheEdgesDontOverlap() {
        assertEquals("", span("aa", "aa", "aa"))
        assertEquals("x", span("aaxaa", "aa", "aa"))
    }

    @Test fun aDifferentFieldIsNotPlausible() {
        assertFalse(DictatedSpan.plausible("Some other field", "Hi.", " Thanks"))
        assertTrue(DictatedSpan.plausible("Hi. edited Thanks", "Hi.", " Thanks"))
        assertTrue(DictatedSpan.plausible("anything", "", ""))
    }
}
