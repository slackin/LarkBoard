package dev.lark.keyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.math.sqrt

class VoiceGateTest {
    private fun tone(level: Int) = ShortArray(1600) { (level * sin(it * 0.1)).toInt().toShort() }
    private fun loudness(b: ShortArray) = sqrt(b.sumOf { it.toDouble() * it } / b.size)

    @Test
    fun mutesTheBackgroundButNotTheSpeaker() {
        val gate = VoiceGate()
        repeat(10) { gate.process(tone(6000)) }
        assertTrue("speaker kept", loudness(gate.process(tone(6000))) > 4000)
        assertTrue("softer syllables kept", (1..5).map { gate.process(tone(2000)) }.drop(1).all { loudness(it) > 1000 })
        // Someone across the room, 20 dB quieter, for ten seconds of the speaker's silence.
        val background = (1..100).map { loudness(gate.process(tone(600))) }.drop(8)
        assertTrue("background muted: ${background.max()}", background.all { it < 5 })
        gate.process(tone(6000))
        assertTrue("the first word back isn't clipped", loudness(gate.process(tone(6000))) > 3500)
        assertTrue("nor the last one", loudness(gate.finish()) > 3500)
    }
}
