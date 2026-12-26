package dev.lark.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PigLatinTest {
    private val pack = Lang.pack
    @org.junit.Before fun english() { Lang.pack = null }
    @org.junit.After fun back() { Lang.pack = pack }

    @Test
    fun followsTheRules() {
        for ((plain, pig) in listOf(
            "milk" to "ilkmay", "three" to "eethray", "on" to "onway", "Hello" to "Ellohay", "quick" to "ickquay", "square" to "aresquay",
            "yellow" to "ellowyay", "my" to "ymay", "style" to "ylestay", "can't" to "an'tcay", "NASA" to "ASANAY", "I" to "Iway", "hmm" to "hmmay",
        )) assertEquals(pig, PigLatin.of(plain))
        assertEquals("Ancay eway eetmay atway 4:30, Akejay?", PigLatin.of("Can we meet at 4:30, Jake?"))
        assertEquals("eesay https://halcyon.tel/x orway emailway me@halcyon.tel", PigLatin.of("see https://halcyon.tel/x or email me@halcyon.tel"))
    }

    @Test
    fun settingsShowRealPigLatin() {
        assertTrue(PigLatin.of(Style.SHARED_EXAMPLE).startsWith(Style.PIG_LATIN.example))
    }

    @Test
    fun everyOtherStyleHasInstructions() {
        for (s in Style.entries) if (!s.byRule) assertTrue(s.name, CleanupPrompt.system(s).isNotBlank())
        assertEquals(8, Style.dialects.count { it.standard })
    }
}
