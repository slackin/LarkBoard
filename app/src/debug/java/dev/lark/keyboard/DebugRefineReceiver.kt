package dev.lark.keyboard

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Debug-only. Test the cleanup prompt without a microphone:
 *   adb shell am broadcast -n dev.lark.keyboard/.DebugRefineReceiver --es text "um so like can we meet at 3 no 4"
 * then: adb logcat -s LarkRefine
 */
class DebugRefineReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("text") ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                Log.i(TAG, "IN:  $text")
                val prefs = Prefs(context)
                val dictionary = Dictionary(context)
                val fixed = dictionary.applyTo(text)
                Log.i(TAG, "ENGINE: ${prefs.engine}")
                Log.i(TAG, "DICTIONARY: ${dictionary.words()} -> $fixed")
                Log.i(TAG, "OUT: ${dictionary.applyTo(Refiners(context, prefs).current().refine(fixed, dictionary.words()))}")
            } catch (e: Exception) {
                Log.e(TAG, "ERROR: ${e.message}", e.cause ?: e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object { private const val TAG = "LarkRefine" }
}
