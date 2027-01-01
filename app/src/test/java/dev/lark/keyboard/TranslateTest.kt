package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateTest {
    private val pack = Lang.pack
    @After fun back() { Lang.use(pack) }

    @Test fun offersTheOtherLanguages() {
        for ((lang, others) in listOf(
            null to listOf("Spanish", "Portuguese", "French", "Swedish"), Spanish to listOf("Inglés", "Portugués", "Francés", "Sueco"),
            Portuguese to listOf("Inglês", "Espanhol", "Francês", "Sueco"), French to listOf("Anglais", "Espagnol", "Portugais", "Suédois"),
            Swedish to listOf("Engelska", "Spanska", "Portugisiska", "Franska"),
        )) {
            Lang.use(lang)
            assertEquals(others, Style.translations.map { it.label })
            assertTrue(Style.dialects.none { it.isTranslation })
        }
    }

    @Test fun oneInstructionForEveryKeyboardLanguage() {
        for (s in Style.entries.filter { it.isTranslation }) {
            Lang.use(null)
            val system = CleanupPrompt.system(s)
            assertFalse(system, Regex("LANGUAGE|FORMS|EXAMPLES").containsMatchIn(system))
            assertEquals(1 + 12 + 1, CleanupPrompt.chat(s, "hi").size)
            for (p in Lang.packs) {
                Lang.use(p)
                assertEquals(system, CleanupPrompt.system(s))
                assertEquals(s.name, p.cloudName(s))
            }
        }
    }
}
