package dev.lark.keyboard

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/**
 * Wraps Android's SpeechRecognizer. Must be used from the main thread.
 *
 * Speech is captured until the user stops it (or a long pause ends it); every
 * recognized segment is accumulated, so a long dictation that the recognizer splits
 * into several results still comes back as one transcript.
 */
class VoiceCapture(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    private val onFinished: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private var recognizer: SpeechRecognizer? = null
    private val segments = mutableListOf<String>()
    private var userStopped = false
    var isListening = false
        private set

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("No speech recognition service on this device.")
            return
        }
        segments.clear()
        userStopped = false
        isListening = true
        listenOnce()
    }

    /** Stop listening; the transcript so far is delivered through onFinished. */
    fun stop() {
        if (!isListening) return
        userStopped = true
        recognizer?.stopListening()
    }

    fun cancel() {
        isListening = false
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    private fun listenOnce() {
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            // Ask for longer silences before ending; not every recognizer honors these.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
        }
        r.startListening(intent)
    }

    private fun transcript(extra: String = "") =
        (segments + extra).filter { it.isNotBlank() }.joinToString(" ")

    private fun finish() {
        isListening = false
        recognizer?.destroy()
        recognizer = null
        val text = transcript()
        if (text.isBlank()) onError("Didn't catch anything. Tap the mic and try again.")
        else onFinished(text)
    }

    private val listener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.let { segments += it }
            // The recognizer ended on a pause: keep going until the user taps stop.
            if (userStopped) finish() else listenOnce()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull() ?: return
            onPartial(transcript(partial))
        }

        override fun onError(error: Int) {
            when (error) {
                // A pause with nothing new said: if we already have text, keep listening
                // unless the user stopped us.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    if (userStopped || segments.isEmpty()) finish() else listenOnce()
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    cancel()
                    onError("Microphone permission needed. Open Lark settings to grant it.")
                }
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER -> {
                    if (segments.isNotEmpty()) finish()
                    else { cancel(); onError("Speech service unavailable (network).") }
                }
                else -> {
                    if (segments.isNotEmpty()) finish()
                    else { cancel(); onError("Speech recognition error ($error).") }
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
