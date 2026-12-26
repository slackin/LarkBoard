package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class PortugueseTest {
    private val words = GlideLexicon.parse(File("src/main/assets/words_pt.txt").readLines().asSequence()).toList()
    private val auto = Autocorrect(words, Portuguese)
    private val suggester = Suggester(words, NextWords(File("src/main/assets/next_pt.bin").readBytes()), auto)

    private val pack = Lang.pack
    @Before fun language() { Lang.pack = Portuguese }
    @org.junit.After fun back() { Lang.pack = pack }

    @Test fun numbersTakenBack() {
        for ((said, meant) in listOf(
            "a gente se encontra às 3 não às 4 amanhã" to "a gente se encontra às 4 amanhã",
            "chego às 3 não 4" to "chego às 4",
            "é dia 5 quer dizer dia 6" to "é dia 6",
            "são dois não três caixas" to "são três caixas",
            "hã então hum chego às 8 horas ou melhor às 9" to "então chego às 9",
        )) assertEquals(meant, PortugueseFixes.apply(said))
        for (kept in listOf("não sei se às 4 dá", "são 3 mas não 4 pessoas", "é uma boa ideia", "ela é humana", "tenho 3 não tenho 4"))
            assertEquals(kept, PortugueseFixes.apply(kept))
    }

    @Test fun missingAccents() {
        for ((typed, word) in listOf("voce" to "você", "nao" to "não", "amanha" to "amanhã", "tambem" to "também", "reuniao" to "reunião", "obrgado" to "obrigado", "ola" to "olá", "Voce" to "Você"))
            assertEquals(word, auto.fix(typed, sentenceStart = true).firstOrNull())
    }

    @Test fun leavesAlone() {
        for (typed in listOf("vc", "tb", "kkkkk", "rsrsrs", "pra", "tá", "esta", "e", "a", "blz", "casa", "mano", "agente", "i"))
            assertEquals(typed, emptyList<String>(), auto.fix(typed))
    }

    @Test fun suggests() {
        fun suggest(typed: String, ahead: String) = suggester.suggest(typed, ahead, emptyList(), true, false, 5).map { it.text }
        assertTrue("${suggest("", "oi tudo ")}", "bem" in suggest("", "oi tudo "))
        assertTrue("${suggest("", "a gente se ")}", "vê" in suggest("", "a gente se "))
        assertTrue("${suggest("aman", "até ")}", "amanhã" in suggest("aman", "até "))
    }

    @Test fun findsEmoji() {
        val list = EmojiList.parse(File("src/main/assets/emoji_pt.txt").readLines().asSequence()) { true }
        for ((query, emoji) in listOf("coração" to "❤️", "praia" to "🏖️", "bolo" to "🎂", "café" to "☕"))
            assertTrue("$query: ${list.find(query, 12).map { it.text }}", list.find(query, 12).any { it.text == emoji })
    }

    @Test fun stylesInPortuguese() {
        for (s in listOf(Style.BASIC, Style.GRAMMAR, Style.PRO) + Style.dialects) {
            val chat = CleanupPrompt.chat(s, "x")
            assertTrue("$s", chat.size >= 4 && "português do Brasil" in chat[0].second && "Example" !in chat[0].second)
        }
    }
}
