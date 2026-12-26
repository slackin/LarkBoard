package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerEnginesTest {
    private val pack = Lang.pack
    @org.junit.Before fun english() { Lang.pack = null }
    @org.junit.After fun back() { Lang.pack = pack }

    @Test
    fun examplesBecomeChatTurns() {
        val chat = CleanupPrompt.chat(Style.BASIC, "um hi", listOf("Jahnavi"))
        assertEquals("system", chat.first().first)
        assertFalse("examples left in the system prompt", "Examples:" in chat.first().second)
        assertTrue("the instructions stay", "Make only these changes" in chat.first().second)
        // Eight examples, as user/assistant pairs, then the request.
        val turns = chat.drop(1).dropLast(1)
        assertEquals(16, turns.size)
        assertEquals(listOf("user", "assistant"), turns.take(2).map { it.first })
        assertEquals("<text>\num so can we meet at 3 no 4 tomorrow\n</text>", turns[0].second)
        assertEquals("Can we meet at 4 tomorrow?", turns[1].second)
        assertEquals("user" to CleanupPrompt.wrap("um hi", listOf("Jahnavi")), chat.last())
    }

    @Test
    fun everyStyleHasExampleTurns() {
        for (style in Style.entries.filter { !it.byRule }) {
            val chat = CleanupPrompt.chat(style, "x")
            assertTrue("$style has no example turns", chat.size >= 4)
            assertTrue(chat.drop(1).dropLast(1).chunked(2).all { it[0].first == "user" && it[1].first == "assistant" })
        }
    }

    @Test
    fun thinkingIsStripped() {
        assertEquals("Hi there.", CleanupPrompt.tidy("<think>The user wants…</think>\nHi there."))
    }

    @Test
    fun ollamaAddresses() {
        assertEquals("http://192.168.1.20:11434", ServerAddress.ollama("192.168.1.20"))
        assertEquals("http://myserver:8080", ServerAddress.ollama("myserver:8080/"))
        assertEquals("https://ollama.example.com", ServerAddress.ollama("https://ollama.example.com/api/tags"))
    }

    @Test
    fun openAiAddresses() {
        assertEquals("https://api.openai.com/v1", ServerAddress.openai("api.openai.com/v1"))
        assertEquals("http://192.168.1.20:1234", ServerAddress.openai("192.168.1.20:1234"))
        assertEquals("http://box.lan:8000/v1", ServerAddress.openai("box.lan:8000/v1/chat/completions"))
    }

    @Test
    fun plainHttpWarning() {
        assertFalse(ServerAddress.isPlainHttpOutside("http://192.168.1.20:11434"))
        assertFalse(ServerAddress.isPlainHttpOutside("https://example.com"))
        assertTrue(ServerAddress.isPlainHttpOutside("http://example.com:11434"))
    }
}
