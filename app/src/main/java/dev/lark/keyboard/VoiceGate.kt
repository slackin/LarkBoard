package dev.lark.keyboard

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Silences voices in the background while dictating. The person dictating is close to the phone and
 * so much louder than anyone else: this follows how loud their voice is, and mutes the sound
 * whenever it is far below that. (Ordinary noise suppression keeps every voice, near or far.)
 *
 * The sound comes out one block late, so that a word's quiet beginning is let through too.
 */
class VoiceGate {
    private var voice = START_DB
    private var openFor = 0
    private var gain = 1f
    private var held = ShortArray(0)

    /** Takes the next block (about 100 ms of 16 kHz sound) and returns the one before it, gated. */
    fun process(block: ShortArray): ShortArray {
        // How loud is the loudest part of this block?
        var loudest = SILENCE_DB
        for (start in block.indices step SLICE) {
            val end = minOf(start + SLICE, block.size)
            var sum = 0.0
            for (i in start until end) sum += block[i].toDouble() * block[i]
            loudest = max(loudest, (20 * log10(max(sqrt(sum / (end - start)), 1.0) / 32768)).toFloat())
        }
        // Rise to a louder voice quickly; forget it only slowly, so a pause doesn't promote the background.
        voice = if (loudest > voice) voice + (loudest - voice) * 0.6f else max(voice - FORGET_DB, START_DB)
        if (loudest > voice - BELOW_DB) openFor = HOLD_BLOCKS else if (openFor > 0) openFor--
        return release(block)
    }

    /** The last block, still held when the sound ends. */
    fun finish(): ShortArray = release(ShortArray(0))

    private fun release(next: ShortArray): ShortArray {
        val target = if (openFor > 0) 1f else 0f
        val out = held
        held = next
        // Fade over the first few milliseconds rather than click.
        for (i in out.indices) {
            if (abs(target - gain) > 0.001f) gain += (target - gain) * 0.02f else gain = target
            out[i] = (out[i] * gain).toInt().toShort()
        }
        return out
    }

    private companion object {
        const val SLICE = 320 // 20 ms
        const val SILENCE_DB = -90f
        /** Assumed until someone speaks up: anything above a murmur counts. */
        const val START_DB = -42f
        /** How far under the speaker's voice counts as background. */
        const val BELOW_DB = 14f
        /** Forgotten per block: 3 dB in ten seconds. */
        const val FORGET_DB = 0.03f
        /** Stays open this long after the voice, so soft syllables and word endings get through. */
        const val HOLD_BLOCKS = 5
    }
}
