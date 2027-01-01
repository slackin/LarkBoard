package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class SpanishTest {
    private val words = GlideLexicon.parse(File("src/main/assets/words_es.txt").readLines().asSequence()).toList()
    private val auto = Autocorrect(words, Spanish)
    private val suggester = Suggester(words, NextWords(File("src/main/assets/next_es.bin").readBytes()), auto)
    private val pack = Lang.pack

    @Before fun language() { Lang.use(Spanish) }
    @After fun back() { Lang.use(pack) }

    @Test fun numbersTakenBack() {
        for ((said, meant) in listOf(
            "nos vemos a las 3 no a las 4 mañana" to "nos vemos a las 4 mañana",
            "llego a las 3 no 4" to "llego a las 4",
            "es el 5 digo el 6" to "es el 6",
            "son dos perdón tres cajas" to "son tres cajas",
            "eh entonces mmm llego a las 8 mejor dicho a las 9" to "entonces llego a las 9",
        )) assertEquals(meant, SpanishFixes.apply(said))
        for (kept in listOf("no sé si a las 4 se puede", "qué bueno eh", "este libro es mío", "tengo 3 no tengo 4", "él me dijo"))
            assertEquals(kept, SpanishFixes.apply(kept))
    }

    @Test fun missingAccents() {
        for ((typed, word) in listOf("tambien" to "también", "ano" to "año", "manana" to "mañana", "adios" to "adiós", "telefono" to "teléfono", "reunion" to "reunión",
            "mas" to "más", "asi" to "así", "aver" to "a ver", "graciad" to "gracias", "mañanaa" to "mañana", "nino" to "niño"))
            assertEquals(typed, word, auto.fix(typed).firstOrNull())
    }

    @Test fun questionsTakeAccents() {
        assertEquals("Qué", auto.fix("Que", sentenceStart = true, ahead = "¿").first())
        assertEquals("qué", auto.fix("que", ahead = "¿por ").first())
        assertEquals("cómo", auto.fix("como", ahead = "Hola, ¿").first())
        assertEquals("estás", auto.fix("estas", ahead = "¿Cómo ").first())
        assertEquals(emptyList<String>(), auto.fix("estas", ahead = "todas "))
        assertEquals(emptyList<String>(), auto.fix("que", ahead = "creo "))
    }

    @Test fun leavesAlone() {
        for (typed in listOf("q", "xq", "jajaja", "jajajaj", "jejeje", "xd", "pa", "tenés", "vos", "esta", "si", "el", "tu", "como", "bro", "niño", "español", "ustedes", "i", "dale"))
            assertEquals(typed, emptyList<String>(), auto.fix(typed))
    }

    @Test fun suggests() {
        fun suggest(typed: String, ahead: String) = suggester.suggest(typed, ahead, emptyList(), true, false, 5).map { it.text }
        assertTrue("${suggest("", "muchas ")}", "gracias" in suggest("", "muchas "))
        assertTrue("${suggest("", "hola, ¿")}", suggest("", "hola, ¿").any { it.lowercase() in setOf("cómo", "qué", "dónde") })
        assertTrue("${suggest("maña", "hasta ")}", "mañana" in suggest("maña", "hasta "))
    }

    @Test fun enyeHasItsOwnKeyForSwiping() {
        val x = FloatArray(GlideLexicon.KEYS); val y = FloatArray(GlideLexicon.KEYS)
        listOf("qwertyuiop" to 0.5f, "asdfghjklñ" to 0.5f, "zxcvbnm" to 2f).forEachIndexed { r, (keys, first) ->
            keys.forEachIndexed { i, c -> val k = GlideLexicon.letter(c)!! - 'a'; x[k] = first + i; y[k] = (r + 0.5f) * 1.3f }
        }
        val decoder = GlideDecoder(GlideLexicon(words.asSequence(), Spanish.extraKeys))
        fun swipe(keys: String): List<String> {
            val at = keys.map { GlideLexicon.letter(it)!! - 'a' }
            val px = ArrayList<Float>(); val py = ArrayList<Float>()
            at.zipWithNext { a, b -> for (n in 0 until 12) { px += x[a] + (x[b] - x[a]) * n / 12; py += y[a] + (y[b] - y[a]) * n / 12 } }
            px += x[at.last()]; py += y[at.last()]
            return decoder.decode(px.toFloatArray(), py.toFloatArray(), GlideLayout(x, y)).map { it.word.text }
        }
        for ((keys, word) in listOf("mañana" to "mañana", "manana" to "mañana", "español" to "español", "gracias" to "gracias", "niño" to "niño"))
            assertEquals(keys, word, swipe(keys).firstOrNull())
    }

    @Test fun findsEmoji() {
        val list = EmojiList.parse(File("src/main/assets/emoji_es.txt").readLines().asSequence()) { true }
        for ((query, emoji) in listOf("corazón" to "💔", "playa" to "🏖️", "pastel" to "🎂", "café" to "☕"))
            assertTrue("$query: ${list.find(query, 12).map { it.text }}", list.find(query, 12).any { it.text == emoji })
    }

    @Test fun stylesInSpanish() {
        for (s in listOf(Style.BASIC, Style.GRAMMAR, Style.PRO) + Style.dialects) {
            val chat = CleanupPrompt.chat(s, "x")
            assertTrue("$s", chat.size >= 4 && "español de Latinoamérica" in chat[0].second && "Example" !in chat[0].second)
        }
    }
}
