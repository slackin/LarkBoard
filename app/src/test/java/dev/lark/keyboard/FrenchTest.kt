package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class FrenchTest {
    private val words = GlideLexicon.parse(File("src/main/assets/words_fr.txt").readLines().asSequence()).toList()
    private val auto = Autocorrect(words, French)
    private val suggester = Suggester(words, NextWords(File("src/main/assets/next_fr.bin").readBytes()), auto)
    private val pack = Lang.pack

    @Before fun language() { Lang.use(French) }
    @After fun back() { Lang.use(pack) }

    private fun suggest(typed: String, ahead: String) = suggester.suggest(typed, ahead, emptyList(), true, false, 5).map { it.text }

    @Test fun numbersTakenBack() {
        for ((said, meant) in listOf(
            "on se voit à 3 heures non à 4 heures demain" to "on se voit à 4 heures demain",
            "j'arrive à 3 heures non 4 heures" to "j'arrive à 4 heures",
            "c'est le 5 non pardon le 6" to "c'est le 6",
            "euh donc hum j'arrive vers 8h non vers 9h" to "donc j'arrive vers 9h",
            "il y en a deux je veux dire trois" to "il y en a trois",
        )) assertEquals(meant, FrenchFixes.apply(said))
        for (kept in listOf("heureux de te voir", "non à demain", "j'en ai 3 pas 4", "l'heure"))
            assertEquals(kept, FrenchFixes.apply(kept))
    }

    @Test fun accentsAndApostrophes() {
        for ((typed, word) in listOf("tres" to "très", "deja" to "déjà", "ca" to "ça", "jai" to "j'ai", "cest" to "c'est", "aujourdhui" to "aujourd'hui", "ecole" to "école",
            "coeur" to "cœur", "probleme" to "problème", "l'ecole" to "l'école", "d'abrod" to "d'abord", "merxi" to "merci", "demian" to "demain", "quil" to "qu'il"))
            assertEquals(typed, word, auto.fix(typed).firstOrNull())
    }

    @Test fun leavesAlone() {
        for (typed in listOf("pcq", "tsé", "chu", "faque", "pis", "lol", "mdr", "haha", "a", "ou", "la", "du", "sur", "c'est", "aujourd'hui", "l'école", "d'accord", "j'ai", "qu'il", "stp", "été", "manger", "mangé"))
            assertEquals(typed, emptyList<String>(), auto.fix(typed))
    }

    @Test fun suggests() {
        assertTrue("${suggest("", "merci ")}", suggest("", "merci ").any { it in setOf("beaucoup", "pour") })
        assertTrue("${suggest("éco", "à l'")}", "école" in suggest("éco", "à l'"))
        assertTrue("${suggest("l'éco", "à ")}", "l'école" in suggest("l'éco", "à "))
        assertTrue("${suggest("aujourd", "")}", "aujourd'hui" in suggest("aujourd", ""))
        assertTrue("${suggest("", "qu'est-ce ")}", "que" in suggest("", "qu'est-ce "))
        assertTrue("${suggest("", "bonne fin de ")}", "semaine" in suggest("", "bonne fin de "))
    }

    @Test fun swipesWithTheEKeyOrWithout() {
        val decoder = GlideDecoder(GlideLexicon(words.asSequence(), French.extraKeys))
        for ((keys, word) in listOf("école" to "école", "ecole" to "école", "merci" to "merci", "cest" to "c'est", "coeur" to "cœur", "peutetre" to "peut-être", "demain" to "demain"))
            assertEquals(keys, word, swipe(keys, French.rows, decoder).firstOrNull())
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
        val list = EmojiList.parse(File("src/main/assets/emoji_fr.txt").readLines().asSequence()) { true }
        for ((query, emoji) in listOf("cœur" to "💔", "plage" to "🏖️", "café" to "☕", "gâteau" to "🎂"))
            assertTrue("$query: ${list.find(query, 12).map { it.text }}", list.find(query, 20).any { it.text == emoji })
    }

    @Test fun stylesInFrench() {
        for (s in listOf(Style.BASIC, Style.GRAMMAR, Style.PRO) + Style.dialects) {
            val chat = CleanupPrompt.chat(s, "x")
            assertTrue("$s", chat.size >= 4 && "français du Canada" in chat[0].second && "Example" !in chat[0].second)
            assertTrue("$s: no space before ? and ! in Canada", chat.drop(1).none { " ?" in it.second || " !" in it.second })
        }
    }
}
