package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class SwedishTest {
    private val words = GlideLexicon.parse(File("src/main/assets/words_sv.txt").readLines().asSequence()).toList()
    private val auto = Autocorrect(words, Swedish)
    private val suggester = Suggester(words, NextWords(File("src/main/assets/next_sv.bin").readBytes()), auto)
    private val pack = Lang.pack

    @Before fun language() { Lang.use(Swedish) }
    @After fun back() { Lang.use(pack) }

    private fun suggest(typed: String, ahead: String) = suggester.suggest(typed, ahead, emptyList(), true, false, 5).map { it.text }

    @Test fun numbersTakenBack() {
        for ((said, meant) in listOf(
            "vi ses klockan 3 nej klockan 4 i morgon" to "vi ses klockan 4 i morgon",
            "jag kommer klockan 3 nej 4" to "jag kommer klockan 4",
            "det är den 5 nej förlåt den 6" to "det är den 6",
            "eh alltså öh vid åtta jag menar nio" to "alltså vid nio",
            "halv 3 nej halv 4" to "halv 4",
        )) assertEquals(meant, SwedishFixes.apply(said))
        for (kept in listOf("nej på fredag", "den ena eller den andra", "jag har 3 inte 4", "hemma hos mig", "ehuru"))
            assertEquals(kept, SwedishFixes.apply(kept))
    }

    @Test fun fixesTypos() {
        for ((typed, word) in listOf("mycekt" to "mycket", "tackk" to "tack", "hemmma" to "hemma", "iallafall" to "i alla fall", "tyvär" to "tyvärr", "imorgin" to "imorgon", "fredga" to "fredag", "nogrann" to "noggrann"))
            assertEquals(typed, word, auto.fix(typed).firstOrNull())
    }

    @Test fun leavesAlone() {
        for (typed in listOf("dom", "nån", "asså", "typ", "haha", "får", "far", "här", "har", "för", "å", "ö", "är", "lastbilschaufför", "mormorskaka", "kaffemaskinen", "jobbmötet", "okej", "fika"))
            assertEquals(typed, emptyList<String>(), auto.fix(typed))
    }

    @Test fun suggests() {
        assertTrue("${suggest("", "tack så ")}", "mycket" in suggest("", "tack så "))
        assertTrue("${suggest("", "jag är på väg ")}", "hem" in suggest("", "jag är på väg "))
        assertTrue("${suggest("fred", "på ")}", "fredag" in suggest("fred", "på "))
    }

    @Test fun ownKeysForSwiping() {
        assertEquals("åöä", Swedish.extraKeys)
        val decoder = GlideDecoder(GlideLexicon(words.asSequence(), Swedish.extraKeys, plainToo = false))
        for ((keys, word) in listOf("får" to "får", "far" to "far", "här" to "här", "har" to "har", "mycket" to "mycket", "också" to "också", "för" to "för", "tack" to "tack", "hjälp" to "hjälp"))
            assertEquals(keys, word, swipe(keys, Swedish.rows, decoder).firstOrNull())
    }

    private fun swipe(keys: String, rows: List<String>, decoder: GlideDecoder): List<String> {
        val x = FloatArray(GlideLexicon.KEYS) { 1000f }; val y = FloatArray(GlideLexicon.KEYS) { 1000f }
        rows.forEachIndexed { r, row -> row.forEachIndexed { i, c -> val k = GlideLexicon.letter(c)!! - 'a'; x[k] = (if (r == 2) 2f else 0.5f) + i; y[k] = (r + 0.5f) * 1.3f } }
        val at = keys.map { GlideLexicon.letter(it)!! - 'a' }
        val px = ArrayList<Float>(); val py = ArrayList<Float>()
        at.zipWithNext { a, b -> for (n in 0 until 12) { px += x[a] + (x[b] - x[a]) * n / 12; py += y[a] + (y[b] - y[a]) * n / 12 } }
        px += x[at.last()]; py += y[at.last()]
        return decoder.decode(px.toFloatArray(), py.toFloatArray(), GlideLayout(x, y)).map { it.word.text }
    }

    @Test fun findsEmoji() {
        val list = EmojiList.parse(File("src/main/assets/emoji_sv.txt").readLines().asSequence()) { true }
        for ((query, emoji) in listOf("hjärta" to "💔", "strand" to "🏖️", "kaffe" to "☕", "tårta" to "🎂"))
            assertTrue("$query: ${list.find(query, 12).map { it.text }}", list.find(query, 20).any { it.text == emoji })
    }

    @Test fun stylesInSwedish() {
        for (s in listOf(Style.BASIC, Style.GRAMMAR, Style.PRO) + Style.dialects) {
            val chat = CleanupPrompt.chat(s, "x")
            assertTrue("$s", chat.size >= 4 && "Skriv på svenska" in chat[0].second && "Example" !in chat[0].second)
        }
    }
}
