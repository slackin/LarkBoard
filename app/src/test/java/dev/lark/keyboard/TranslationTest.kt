package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class TranslationTest {
    private val pack = Lang.pack
    @After fun back() { Lang.pack = pack }

    @Test fun everyTextIsTranslated() {
        val used = Regex("""(?<!\w)tr\("((?:[^"\\]|\\.)*)"""")
        val texts = File("src/main/java/dev/lark/keyboard").listFiles()!!.flatMap { f -> used.findAll(f.readText()).map { it.groupValues[1] } }
            .plus(Engine.entries.map { it.english }.filter { "(" in it }).toSet() - "English text {0}"
        for (p in listOf(Portuguese, Spanish)) {
            assertEquals(p.code, emptySet<String>(), texts.filter { it !in p.texts }.toSet())
            for ((english, own) in p.texts) for (n in 0..2) assertEquals(english, "{$n}" in english, "{$n}" in own)
        }
        Lang.pack = Spanish
        assertEquals("Descargando… 5 de 9 MB", tr("Downloading… {0} of {1} MB", 5, 9))
        Lang.pack = null
        assertEquals("Downloading… 5 of 9 MB", tr("Downloading… {0} of {1} MB", 5, 9))
    }
}
