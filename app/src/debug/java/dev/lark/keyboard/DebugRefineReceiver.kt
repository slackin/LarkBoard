package dev.lark.keyboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only. Test the cleanup prompt without a microphone:
 *   adb shell am broadcast -n dev.lark.keyboard/.DebugRefineReceiver --es text "um so like can we meet at 3 no 4"
 * then: adb logcat -s LarkRefine
 * Optional: --es engine GEMMA|CLAUDE|NANO (default: the engine picked in settings),
 *           --ei repeat N (runs the same text N times on one engine, to see cold vs warm times),
 *           --es claudeUrl http://10.0.2.2:8098 (a stand-in for Anthropic's API, to test the SDK in a shrunk build),
 *           --ez dry true (only logs which engine would run),
 *           --es style BASIC|GRAMMAR|PRO (default BASIC: what goes in right after dictation).
 */
class DebugRefineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: return
        val repeat = intent.getIntExtra("repeat", 1).coerceIn(1, 10)
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                // Swipe typing's speed on this phone: --ez glide true (made-up swipes of common words).
                if (intent.getBooleanExtra("glide", false)) {
                    kotlinx.coroutines.withContext(Dispatchers.Default) { timeGlide(context) }
                    return@launch
                }
                Log.i(TAG, "IN:  $text")
                val prefs = Prefs(context)
                val engine = intent.getStringExtra("engine")?.let { Engine.valueOf(it) } ?: prefs.engine
                val dictionary = Dictionary(context)
                val fixed = dictionary.applyTo(text)
                val refiners = Refiners(context, prefs)
                val refiner = when (engine) {
                    Engine.NANO -> refiners.current().takeIf { prefs.engine == Engine.NANO } ?: refiners.nano
                    Engine.GEMMA -> refiners.gemma
                    Engine.CLAUDE -> intent.getStringExtra("claudeUrl")?.let { ClaudeRefiner(prefs, it) } ?: refiners.claude
                    Engine.CLOUD -> refiners.cloud.also { it.refreshConfig() }
                    Engine.OLLAMA -> refiners.ollama
                    Engine.OPENAI -> refiners.openai
                }
                val style = intent.getStringExtra("style")?.let { Style.valueOf(it) } ?: Style.BASIC
                Log.i(TAG, "ENGINE: $engine, STYLE: $style")
                // Dry run: report the engine only. (A Nano run opens its foreground screen.)
                if (intent.getBooleanExtra("dry", false)) return@launch
                Log.i(TAG, "DICTIONARY: ${dictionary.words()} -> $fixed")
                // Several samples in one run: separate them with " || ".
                fixed.split(" || ").forEachIndexed { n, sample ->
                    repeat(repeat) { i ->
                        val started = SystemClock.elapsedRealtime()
                        val input = if (style == Style.BASIC) SpokenFixes.apply(sample) else sample // as the keyboard does
                        val out = dictionary.applyTo(refiner.refine(input, dictionary.words(), style))
                        Log.i(TAG, "OUT[${n + 1}.${i + 1}] ${SystemClock.elapsedRealtime() - started} ms: $out")
                    }
                }
                Log.i(TAG, "DONE")
                if (engine == Engine.GEMMA) refiners.gemma.close()
            } catch (e: Exception) {
                Log.e(TAG, "ERROR: ${e.message}", e.cause ?: e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object { private const val TAG = "LarkRefine" }

    private fun timeGlide(context: Context) {
        val x = FloatArray(26); val y = FloatArray(26)
        listOf("qwertyuiop" to 0.5f, "asdfghjkl" to 1f, "zxcvbnm" to 2f).forEachIndexed { r, (keys, first) ->
            keys.forEachIndexed { i, c -> x[c - 'a'] = first + i; y[c - 'a'] = (r + 0.5f) * 1.3f }
        }
        val layout = GlideLayout(x, y)
        var t = System.nanoTime()
        val decoder = context.assets.open("words_en.txt").bufferedReader().useLines { GlideDecoder(GlideLexicon(GlideLexicon.parse(it))) }
        Log.i(TAG, "GLIDE word list loaded in ${(System.nanoTime() - t) / 1_000_000} ms")
        decoder.warmUp()
        for (w in listOf("the", "thanks", "tomorrow", "something", "please", "sources", "and", "hello", "tests", "presentation")) {
            val px = w.flatMap { c -> listOf(x[c - 'a'], x[c - 'a']) }.toFloatArray()
            val py = w.flatMap { c -> listOf(y[c - 'a'], y[c - 'a'] + 0.05f) }.toFloatArray()
            var best: String? = null
            val times = List(6) { t = System.nanoTime(); best = decoder.decode(px, py, layout).firstOrNull()?.word?.text; (System.nanoTime() - t) / 1000 }
            Log.i(TAG, "GLIDE $w -> $best, µs: $times")
        }
    }
}
