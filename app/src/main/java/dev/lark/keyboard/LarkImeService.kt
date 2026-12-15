package dev.lark.keyboard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The keyboard. A strip at the top runs the voice flow:
 * mic -> speech-to-text -> Claude cleanup -> text inserted into the field for review.
 * Below it is a plain QWERTY layout for manual edits.
 */
class LarkImeService : InputMethodService() {

    private enum class State { IDLE, LISTENING, REFINING }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var refiners: Refiners
    private lateinit var dictionary: Dictionary
    private lateinit var voice: VoiceCapture

    private var state = State.IDLE
    private var refineJob: Job? = null
    private var currentField: String? = null

    // What the last voice insert put into the field, so "Use original" can swap it.
    private var lastInserted: String? = null
    private var lastRaw: String? = null

    private lateinit var statusView: TextView
    private lateinit var statusScroll: android.widget.ScrollView
    private var level = 0f
    private lateinit var actionButton: TextView
    private lateinit var secondaryButton: TextView
    private var actionIsAddWord = false

    /** While set, the keys type into this word instead of the app's field. */
    private class WordEdit(val heard: String, val text: StringBuilder)
    private var wordEdit: WordEdit? = null
    private lateinit var micButton: TextView
    private lateinit var keysContainer: LinearLayout
    private var shifted = false
    private var symbols = false

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        refiners = Refiners(this, prefs)
        dictionary = Dictionary(this)
        voice = VoiceCapture(
            this,
            onPartial = { setStatus(it, italic = true) },
            onLevel = ::showLevel,
            onFinished = ::onTranscript,
            onError = { msg -> state = State.IDLE; updateMic(); setStatus(msg) },
        )
    }

    override fun onDestroy() {
        voice.cancel()
        scope.cancel()
        refiners.release()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        root.addView(buildStrip())
        keysContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(keysContainer)
        renderKeys()
        return root
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // The same field coming back (e.g. after Nano's brief foreground screen) keeps its state.
        val field = info?.let { "${it.packageName}/${it.fieldId}/${it.inputType}" }
        val sameField = field != null && field == currentField
        currentField = field
        if (!restarting && !sameField) {
            lastInserted = null
            lastRaw = null
            wordEdit = null
            if (state == State.IDLE) setStatus(idleHint())
            hideActions()
            // Load the on-device model while the user gets ready to speak.
            scope.launch { refiners.warmUp() }
        }
        renderKeys()
    }

    /** Offers "Add to dictionary" whenever the user selects a word or short phrase. */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (wordEdit != null || state != State.IDLE || !::actionButton.isInitialized) return
        // A selection made leftwards reports its start after its end.
        val selected = if (newSelEnd != newSelStart) currentInputConnection?.getSelectedText(0)?.toString()?.trim() else null
        if (!selected.isNullOrEmpty() && selected.length <= MAX_WORD && '\n' !in selected) {
            showAction("Add “$selected” to dictionary") { startWordEdit(selected) }
            actionIsAddWord = true
        } else if (actionIsAddWord) {
            hideActions()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (state == State.LISTENING) {
            voice.cancel()
            state = State.IDLE
            updateMic()
        }
        super.onFinishInputView(finishingInput)
    }

    // ---- Voice flow -------------------------------------------------------------

    private fun onMicTapped() {
        if (wordEdit != null) { cancelWordEdit(); return }
        when (state) {
            State.IDLE -> startListening()
            State.LISTENING -> { setStatus("Finishing…"); voice.stop() }
            State.REFINING -> {
                refineJob?.cancel()
                state = State.IDLE
                updateMic()
                setStatus("Cancelled.")
            }
        }
    }

    private fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Microphone permission needed — opening Lark settings.")
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        hideActions()
        state = State.LISTENING
        updateMic()
        setStatus("Listening… tap ■ when you're done.")
        voice.biasing = dictionary.words()
        voice.start()
    }

    private fun onTranscript(heard: String) {
        // Known mishearings are fixed before (and after) the AI sees the text.
        val raw = dictionary.applyTo(heard)
        if (!prefs.refineEnabled) {
            state = State.IDLE
            updateMic()
            insert(raw, raw)
            setStatus("Inserted (AI cleanup is off).")
            return
        }
        state = State.REFINING
        updateMic()
        setStatus("Cleaning up: “$raw”", italic = true)
        refineJob = scope.launch {
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                val refined = dictionary.applyTo(refiners.current().refine(raw, dictionary.words()))
                android.util.Log.i("LarkIme", "${prefs.engine} cleanup took ${android.os.SystemClock.elapsedRealtime() - started} ms: $refined")
                insert(refined, raw)
                setStatus("Inserted. Review it, then send.")
                showAction("Use original") { swapToOriginal() }
            } catch (e: RefineException) {
                android.util.Log.w("LarkIme", "Cleanup failed", e)
                insert(raw, raw)
                setStatus("${e.message} Inserted the raw transcript.")
            } finally {
                state = State.IDLE
                updateMic()
            }
        }
    }

    private fun insert(text: String, raw: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)
        val needsSpace = !before.isNullOrEmpty() && !before.last().isWhitespace()
        val toInsert = if (needsSpace) " $text" else text
        ic.commitText(toInsert, 1)
        lastInserted = toInsert
        lastRaw = if (needsSpace) " $raw" else raw
    }

    private fun swapToOriginal() {
        val ic = currentInputConnection ?: return
        val inserted = lastInserted ?: return
        val raw = lastRaw ?: return
        val before = ic.getTextBeforeCursor(inserted.length, 0)?.toString()
        if (before != inserted) {
            setStatus("Text changed since insert; can't swap.")
            hideActions()
            return
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(inserted.length, 0)
        ic.commitText(raw, 1)
        ic.endBatchEdit()
        lastInserted = raw
        lastRaw = inserted
        setStatus("Swapped to the raw transcript.")
        showAction("Use cleaned up") { swapToOriginal() }
    }

    // ---- Views ------------------------------------------------------------------

    private fun buildStrip(): View {
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), 0, dp(2), dp(6))
        }
        statusView = TextView(this).apply {
            setTextColor(TEXT_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            text = idleHint()
        }
        // A fixed two-line window that follows the newest words as the transcript grows.
        statusScroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            addView(statusView)
        }
        strip.addView(statusScroll, LinearLayout.LayoutParams(0, statusView.lineHeight * 2 + dp(2), 1f))

        actionButton = TextView(this).apply {
            setTextColor(ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }
        strip.addView(actionButton)

        secondaryButton = TextView(this).apply {
            setTextColor(TEXT_DIM)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            visibility = View.GONE
        }
        strip.addView(secondaryButton)

        micButton = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(Color.WHITE)
            setOnClickListener { onMicTapped() }
            // Test builds only: long-press runs a sample transcript, to test engines without speaking.
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                setOnLongClickListener {
                    if (state == State.IDLE) onTranscript(SAMPLE_TRANSCRIPT)
                    true
                }
            }
        }
        strip.addView(micButton, LinearLayout.LayoutParams(dp(56), dp(48)).apply { marginStart = dp(6) })
        updateMic()
        return strip
    }

    private fun idleHint() = when {
        !prefs.refineEnabled -> "Tap the mic and speak. (AI cleanup is off.)"
        prefs.engine == Engine.CLAUDE && prefs.apiKey.isBlank() -> "Add your API key in Lark settings to use Claude."
        else -> "Tap the mic and speak."
    }

    private fun setStatus(text: String, italic: Boolean = false) {
        if (!::statusView.isInitialized) return
        statusView.text = text
        statusView.setTypeface(null, if (italic) Typeface.ITALIC else Typeface.NORMAL)
        statusView.setTextColor(if (italic) TEXT else TEXT_DIM)
        // Show the end of the text: live transcripts grow at the bottom.
        statusScroll.post { statusScroll.smoothScrollTo(0, statusView.height - statusScroll.height) }
    }

    private fun showAction(label: String, onClick: () -> Unit) {
        actionIsAddWord = false
        actionButton.text = label
        actionButton.visibility = View.VISIBLE
        actionButton.setOnClickListener { onClick() }
    }

    private fun hideActions() {
        actionIsAddWord = false
        if (!::actionButton.isInitialized) return
        actionButton.visibility = View.GONE
        secondaryButton.visibility = View.GONE
    }

    // ---- Personal dictionary ----------------------------------------------------

    private fun startWordEdit(heard: String) {
        wordEdit = WordEdit(heard, StringBuilder(heard))
        showAction("Save") { saveWordEdit() }
        secondaryButton.text = "Cancel"
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.setOnClickListener { cancelWordEdit() }
        refreshWordEdit()
    }

    private fun refreshWordEdit() {
        val edit = wordEdit ?: return
        setStatus("Spell it your way: ${edit.text}▏")
    }

    private fun cancelWordEdit() {
        wordEdit = null
        hideActions()
        setStatus(idleHint())
    }

    private fun saveWordEdit() {
        val edit = wordEdit ?: return
        val word = edit.text.toString().trim()
        wordEdit = null
        hideActions()
        if (word.isEmpty()) { setStatus(idleHint()); return }
        dictionary.add(word, edit.heard)
        // Fix the selected word in the field too, if it's still selected.
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()
        if (ic != null && word != edit.heard && selected != null && selected.trim() == edit.heard) {
            ic.commitText(selected.replace(edit.heard, word), 1)
        }
        setStatus(
            if (word.equals(edit.heard, ignoreCase = false)) "Added “$word” to your dictionary."
            else "Added “$word” to your dictionary. “${edit.heard}” will become “$word”.",
        )
    }

    /** Pulses the stop button with the voice level, so it's clear Lark is still hearing you. */
    private fun showLevel(value: Float) {
        if (state != State.LISTENING || !::micButton.isInitialized) return
        level = maxOf(value, level * 0.6f) // rise fast, fall gently
        val scale = 1f + 0.22f * level
        micButton.animate().scaleX(scale).scaleY(scale).setDuration(90).start()
    }

    private fun updateMic() {
        if (!::micButton.isInitialized) return
        if (state != State.LISTENING) {
            level = 0f
            micButton.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }
        val (label, color) = when (state) {
            State.IDLE -> "🎤" to ACCENT
            State.LISTENING -> "■" to RECORDING
            State.REFINING -> "✕" to KEY_SPECIAL
        }
        micButton.text = label
        micButton.background = rounded(color, dp(24).toFloat())
    }

    private fun renderKeys() {
        if (!::keysContainer.isInitialized) return
        keysContainer.removeAllViews()
        val rows = if (symbols) SYMBOL_ROWS else LETTER_ROWS
        rows.forEachIndexed { i, row ->
            val line = newRow()
            if (i == 1 && !symbols) line.setPadding(dp(16), 0, dp(16), 0)
            if (i == 2) line.addView(specialKey(if (symbols) "" else if (shifted) "⬆" else "⇧", 1.5f) {
                if (!symbols) { shifted = !shifted; renderKeys() }
            })
            row.forEach { ch ->
                val label = if (shifted && !symbols) ch.uppercase() else ch
                line.addView(charKey(label))
            }
            if (i == 2) line.addView(repeatingKey("⌫", 1.5f) { backspace() })
            keysContainer.addView(line)
        }
        val bottom = newRow()
        bottom.addView(specialKey(if (symbols) "ABC" else "?123", 1.5f) { symbols = !symbols; renderKeys() })
        bottom.addView(specialKey("🌐", 1f) { switchKeyboard() })
        bottom.addView(charKey(",", 1f))
        bottom.addView(key("space", 4f, KEY) { commit(" ") })
        bottom.addView(charKey(".", 1f))
        bottom.addView(specialKey(enterLabel(), 1.5f) { enter() })
        keysContainer.addView(bottom)
    }

    private fun newRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50))
    }

    private fun charKey(label: String, weight: Float = 1f) = key(label, weight, KEY) {
        commit(label)
        if (shifted) { shifted = false; renderKeys() }
    }

    private fun specialKey(label: String, weight: Float, onClick: () -> Unit) =
        key(label, weight, KEY_SPECIAL, onClick)

    private fun key(label: String, weight: Float, color: Int, onClick: () -> Unit) =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (label.length > 1) 14f else 20f)
            background = rounded(color, dp(6).toFloat())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
                .apply { setMargins(dp(2), dp(3), dp(2), dp(3)) }
            setOnClickListener { onClick() }
        }

    /** A key that repeats while held, for backspace. */
    private fun repeatingKey(label: String, weight: Float, action: () -> Unit): View {
        val view = specialKey(label, weight) {}
        val repeater = object : Runnable {
            override fun run() { action(); handler.postDelayed(this, 60) }
        }
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { action(); handler.postDelayed(repeater, 400); v.isPressed = true }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(repeater); v.isPressed = false
                }
            }
            true
        }
        return view
    }

    // ---- Editing ----------------------------------------------------------------

    private fun commit(text: String) {
        wordEdit?.let { it.text.append(text); refreshWordEdit(); return }
        currentInputConnection?.commitText(text, 1)
    }

    private fun backspace() {
        wordEdit?.let { e ->
            if (e.text.isNotEmpty()) e.text.deleteCharAt(e.text.length - 1)
            refreshWordEdit()
            return
        }
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) ic.commitText("", 1)
        else ic.deleteSurroundingTextInCodePoints(1, 0)
    }

    private fun enterLabel(): String {
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        return when (action) {
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_SEARCH -> "🔍"
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "⏎"
        }
    }

    private fun enter() {
        if (wordEdit != null) { saveWordEdit(); return }
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        if (!noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(action)
        } else {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
    }

    private fun switchKeyboard() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (!switchToNextInputMethod(false)) {
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.showInputMethodPicker()
            }
        } else {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.showInputMethodPicker()
        }
    }

    // ---- Helpers ----------------------------------------------------------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
    }

    companion object {
        private val BG = Color.parseColor("#1B1D23")
        private val KEY = Color.parseColor("#2E313A")
        private val KEY_SPECIAL = Color.parseColor("#41454F")
        private val TEXT = Color.parseColor("#ECEEF2")
        private val TEXT_DIM = Color.parseColor("#9AA0AB")
        private val ACCENT = Color.parseColor("#4F7BE8")
        private val RECORDING = Color.parseColor("#D9483B")

        private const val MAX_WORD = 40

        private const val SAMPLE_TRANSCRIPT =
            "um so like can we meet at 3 no 4 oclock tomorrow and uh bring the the report you know the one from last week"

        private val LETTER_ROWS = listOf(
            "qwertyuiop".map { it.toString() },
            "asdfghjkl".map { it.toString() },
            "zxcvbnm".map { it.toString() },
        )
        private val SYMBOL_ROWS = listOf(
            "1234567890".map { it.toString() },
            listOf("@", "#", "$", "&", "-", "+", "(", ")", "/", "*"),
            listOf("!", "?", "'", "\"", ":", ";", "%"),
        )
    }
}
