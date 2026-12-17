package dev.lark.keyboard

import dev.lark.keyboard.Dictionary.Companion.applyEntries
import dev.lark.keyboard.Dictionary.Entry
import org.junit.Assert.assertEquals
import org.junit.Test

class DictionaryTest {

    @Test fun namesThatAreCommonWordsDontCapitalizeEverything() {
        val entries = listOf(Entry("Will", emptySet()), Entry("Mark", emptySet()), Entry("May", emptySet()))
        val text = "I will mark it and we may go"
        assertEquals(text, applyEntries(entries, text))
    }

    @Test fun distinctiveCasingIsFixedEverywhere() {
        val entries = listOf(Entry("iPhone", emptySet()), Entry("LiteRT", emptySet()), Entry("GPT4o", emptySet()))
        assertEquals("My iPhone runs LiteRT and GPT4o", applyEntries(entries, "My iphone runs litert and gpt4O"))
    }

    @Test fun allCapsShortWordsAreLeftAlone() {
        assertEquals("tell us about it", applyEntries(listOf(Entry("US", emptySet()), Entry("IT", emptySet())), "tell us about it"))
    }

    @Test fun savedMishearingsStillApply() {
        val entries = listOf(Entry("Qwen", setOf("quen", "qwen")), Entry("Will", setOf("wil")))
        assertEquals("Ask Qwen and Will, they will know", applyEntries(entries, "Ask quen and wil, they will know"))
    }

    @Test fun mishearingsMatchWholeWordsOnly() {
        val entries = listOf(Entry("Qwen", setOf("quen")))
        assertEquals("queneau Qwen", applyEntries(entries, "queneau quen"))
    }

    @Test fun replacementTextIsLiteral() {
        val entries = listOf(Entry("C\$harp", setOf("see sharp")))
        assertEquals("I like C\$harp", applyEntries(entries, "I like see sharp"))
    }
}
