package dev.lark.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Wraps Android's SpeechRecognizer. Must be used from the main thread.
 *
 * Listening never ends on its own; only [stop] (the user tapping ■) or [cancel] ends it.
 *
 * On Android 13+ Lark records the microphone itself and streams the audio to the
 * recognizer (a segmented session over EXTRA_AUDIO_SOURCE). The session then lasts
 * until Lark closes the stream, pauses only close a segment, and the recognizer never
 * opens or closes the mic, so it never plays its start/stop chimes.
 *
 * Older phones (or a recognizer that refuses streamed audio) fall back to letting the
 * recognizer use the mic itself, restarting it whenever a session ends.
 */
class VoiceCapture(
    private val context: Context,
    private val onPartial: (String) -> Unit,
    /** Voice loudness from 0 to 1, about ten times a second while listening. */
    private val onLevel: (Float) -> Unit = {},
    private val onFinished: (String) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private val segments = mutableListOf<String>()
    private var pending = ""       // words heard but not yet final
    private var stopping = false
    private var failuresInARow = 0

    // Streaming mode (Android 13+).
    private var streaming = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    private var recorder: AudioRecord? = null
    private var pump: Thread? = null
    @Volatile private var sink: OutputStream? = null
    private var source: ParcelFileDescriptor? = null  // read end handed to the recognizer
    private var heardAnything = false

    var isListening = false
        private set

    /** Words the recognizer should lean towards (the personal dictionary). Set before [start]. */
    var biasing: List<String> = emptyList()
    private var useBiasing = true

    /** Leave out people talking in the background (Android 13+, where Lark records the sound itself). Set before [start]. */
    var quietBackground = false
    private var suppressor: NoiseSuppressor? = null

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError(tr("No speech recognition service on this device."))
            return
        }
        segments.clear()
        pending = ""
        stopping = false
        failuresInARow = 0
        heardAnything = false
        useBiasing = true
        isListening = true
        // Every dictation tries streaming again: a fallback last time may have been a one-off.
        streaming = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && startRecorder()
        newRecognizer()
        listen()
    }

    /** The user is done: deliver everything heard so far. */
    fun stop() {
        if (!isListening || stopping) return
        stopping = true
        handler.removeCallbacksAndMessages(null)
        if (streaming) {
            // Ending the audio stream ends the session; the recognizer sends the last segment.
            stopRecorder()
        } else {
            recognizer?.stopListening()
        }
        // Don't wait forever if the recognizer never answers.
        handler.postDelayed({ finish() }, STOP_GRACE_MS)
    }

    fun cancel() {
        isListening = false
        stopping = false
        handler.removeCallbacksAndMessages(null)
        stopRecorder()
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    // ---- Microphone (streaming mode) ----------------------------------------------

    @SuppressLint("MissingPermission") // checked by the keyboard before start()
    private fun startRecorder(): Boolean {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            fun open(source: Int) = AudioRecord(
                source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, SAMPLE_RATE),
            ).let { if (it.state == AudioRecord.STATE_INITIALIZED) it else { it.release(); null } }
            // The phone's own processing for calls favours whoever is close to it.
            val rec = (if (quietBackground) open(MediaRecorder.AudioSource.VOICE_COMMUNICATION) else null)
                ?: open(MediaRecorder.AudioSource.VOICE_RECOGNITION) ?: return false
            if (quietBackground && NoiseSuppressor.isAvailable()) {
                suppressor = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
            }
            val gate = if (quietBackground) VoiceGate() else null
            rec.startRecording()
            recorder = rec
            pump = Thread({
                val buf = ByteArray(3200) // 100 ms of 16 kHz mono 16-bit audio
                while (!Thread.currentThread().isInterrupted) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n < 0) break
                    val sound = gate?.process(samples(buf, n))?.let(::bytes) ?: buf
                    val length = if (gate == null) n else sound.size
                    reportLevel(sound, length)
                    try {
                        sink?.write(sound, 0, length)
                    } catch (_: IOException) {
                        // The recognizer closed its end (session ended); a restart will swap in a new pipe.
                    }
                }
                gate?.let { runCatching { sink?.write(bytes(it.finish())) } }
            }, "lark-mic").apply { start() }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't start our own recording; letting the recognizer use the mic", e)
            false
        }
    }

    private fun samples(buf: ByteArray, n: Int) = ShortArray(n / 2).also {
        ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it)
    }

    private fun bytes(samples: ShortArray) = ByteArray(samples.size * 2).also {
        ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(samples)
    }

    private fun reportLevel(buf: ByteArray, n: Int) {
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val sample = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toDouble()
            sum += sample * sample
            i += 2
        }
        val rms = kotlin.math.sqrt(sum / maxOf(1, n / 2))
        // Map roughly -50 dBFS..-10 dBFS (quiet room to loud speech) onto 0..1.
        val db = 20 * kotlin.math.log10(maxOf(rms, 1.0) / 32768.0)
        val value = ((db + 50) / 40).toFloat().coerceIn(0f, 1f)
        handler.post { if (isListening) onLevel(value) }
    }

    private fun stopRecorder() {
        pump?.interrupt()
        recorder?.let { runCatching { it.stop() } }
        // Stopping the recording lets the thread finish right away; it hands over its last sound first.
        runCatching { pump?.join(150) }
        pump = null
        suppressor?.let { runCatching { it.release() } }
        suppressor = null
        recorder?.release()
        recorder = null
        closeSink()
    }

    private fun closeSink() {
        val s = sink
        sink = null
        runCatching { s?.close() }
        runCatching { source?.close() }
        source = null
    }

    // ---- Recognizer -----------------------------------------------------------------

    private fun newRecognizer() {
        recognizer?.destroy()
        // Streamed audio needs the on-device recognizer; the default service rejects it.
        val onDevice = streaming && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        Log.d(TAG, "new recognizer (onDevice=$onDevice)")
        recognizer = (if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)).also { it.setRecognitionListener(listener) }
    }

    private fun listen() {
        if (!isListening || stopping) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            Lang.pack?.speech?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            if (useBiasing && biasing.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(biasing))
            }
        }
        if (streaming && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val (readEnd, writeEnd) = ParcelFileDescriptor.createPipe()
            closeSink()
            sink = ParcelFileDescriptor.AutoCloseOutputStream(writeEnd)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readEnd)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
            intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            // The session lasts until our audio stream closes.
            intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            // startListening hands the descriptor over asynchronously, so keep our copy open
            // until the session is replaced or stopped.
            source = readEnd
            recognizer?.startListening(intent)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, MAX_SESSION_MS)
            }
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
            intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 10_000L)
            recognizer?.startListening(intent)
        }
    }

    /** A session ended without the user asking: start a new one right away. */
    private fun restart(delayMs: Long = 0, fresh: Boolean = false) {
        if (!isListening || stopping) return
        Log.d(TAG, "restarting session (streaming=$streaming, fresh=$fresh)")
        handler.postDelayed({
            if (!isListening || stopping) return@postDelayed
            if (fresh) newRecognizer() else recognizer?.cancel()
            listen()
        }, delayMs)
    }

    private fun addSegment(bundle: Bundle?) {
        val text = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
        if (!text.isNullOrBlank()) segments += text.trim()
        pending = ""
        failuresInARow = 0
        onPartial(transcript())
    }

    private fun transcript(): String =
        (segments + pending).filter { it.isNotBlank() }.joinToString(" ")

    private fun finish() {
        if (!isListening) return
        val text = transcript()
        cancel()
        if (text.isBlank()) onError(tr("Didn't catch anything. Tap the mic and try again."))
        else onFinished(text)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { Log.d(TAG, "ready (streaming=$streaming)") }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (partial.isNullOrBlank()) return
            pending = partial.trim()
            failuresInARow = 0
            heardAnything = true
            onPartial(transcript())
        }

        // Segmented session: a pause closes a segment, listening continues.
        override fun onSegmentResults(segmentResults: Bundle) {
            heardAnything = true
            addSegment(segmentResults)
        }

        override fun onEndOfSegmentedSession() {
            Log.d(TAG, "session ended (stopping=$stopping)")
            if (stopping) finish() else restart()
        }

        // Classic (non-segmented) session ended.
        override fun onResults(results: Bundle?) {
            Log.d(TAG, "results (stopping=$stopping)")
            addSegment(results)
            if (stopping) finish() else restart()
        }

        override fun onError(error: Int) {
            Log.d(TAG, "recognizer error $error (stopping=$stopping, streaming=$streaming)")
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                cancel()
                onError(tr("Microphone permission needed. Open LarkBoard settings to grant it."))
                return
            }
            if (stopping) { finish(); return }
            // A recognizer that rejects word hints: drop them before giving up on anything else.
            if (useBiasing && biasing.isNotEmpty() && !heardAnything &&
                error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            ) {
                Log.w(TAG, "Error $error with word hints; retrying without them")
                useBiasing = false
                restart(fresh = true)
                return
            }
            // The recognizer won't take our audio stream: let it use the mic itself instead.
            if (streaming && !heardAnything && failuresInARow >= 1) {
                Log.w(TAG, "Streamed audio not accepted (error $error); falling back to recognizer's mic")
                streaming = false
                stopRecorder()
                failuresInARow = 0
                restart(fresh = true)
                return
            }
            when (error) {
                // Silence or nothing recognized: just keep listening.
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restart()
                // The recognizer is wedged: give it a moment and start a fresh one.
                else -> {
                    failuresInARow++
                    if (failuresInARow > MAX_FAILURES) {
                        val text = transcript()
                        cancel()
                        if (text.isNotBlank()) onFinished(text)
                        else onError(tr("Speech recognition keeps failing (error {0}).", error))
                    } else {
                        restart(delayMs = 150L * failuresInARow, fresh = true)
                    }
                }
            }
        }

        override fun onBeginningOfSpeech() {}
        // Only used when the recognizer owns the mic (fallback mode); roughly -2..10 dB.
        override fun onRmsChanged(rmsdB: Float) {
            if (!streaming) onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f))
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    companion object {
        private const val TAG = "LarkVoice"
        private const val SAMPLE_RATE = 16_000
        private const val MAX_SESSION_MS = 60L * 60 * 1000
        private const val STOP_GRACE_MS = 2500L
        private const val MAX_FAILURES = 8
    }
}
