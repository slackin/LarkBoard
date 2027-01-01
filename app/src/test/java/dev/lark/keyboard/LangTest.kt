package dev.lark.keyboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LangTest {
    @After fun back() { Lang.choose(LanguageChoice.PHONE, Locale.US) }

    @Test fun followsThePhone() {
        for ((tag, pack) in listOf("en-US" to null, "en-GB" to null, "de-DE" to null, "fr-CA" to French, "fr-FR" to French, "sv-SE" to Swedish, "pt-BR" to Portuguese, "pt-PT" to Portuguese, "es-MX" to Spanish, "es-419" to Spanish, "es-ES" to Spanish)) {
            Lang.choose(LanguageChoice.PHONE, Locale.forLanguageTag(tag))
            assertSame(tag, pack, Lang.pack)
        }
    }

    @Test fun theUsersChoiceWins() {
        Lang.choose(LanguageChoice.PHONE, Locale.US)
        assertTrue(Lang.choose(LanguageChoice.SPANISH, Locale.US))
        assertFalse(Lang.choose(LanguageChoice.SPANISH, Locale.US))
        assertEquals("words_es.txt", Lang.words)
        Lang.choose(LanguageChoice.ENGLISH, Locale.forLanguageTag("pt-BR"))
        assertNull(Lang.pack)
    }

    @Test fun asksTheRecognizerForTheRightLanguage() {
        Lang.choose(LanguageChoice.PHONE, Locale.UK)
        assertNull("an English phone keeps its own English", Lang.speech)
        Lang.choose(LanguageChoice.ENGLISH, Locale.forLanguageTag("es-MX"))
        assertEquals("en-US", Lang.speech)
        Lang.choose(LanguageChoice.PORTUGUESE, Locale.US)
        assertEquals("pt-BR", Lang.speech)
    }
}
