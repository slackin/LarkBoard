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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * The keyboard. A strip at the top runs the voice flow:
 * mic -> speech-to-text -> AI cleanup -> text inserted into the field for review.
 * Below it is a QWERTY layout for manual edits, colored to match the phone's theme.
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

    /** The field Lark is connected to right now, keyboard shown or not; null between fields. */
    private var activeField: String? = null
    /** The field the current dictation started in; its text goes there and nowhere else. */
    private var listenField: String? = null

    /** Text that finished after the user left its field, kept until they put it somewhere. */
    private class PendingInsert(
        val text: String, val raw: String, val field: String?, val status: String, val offerOriginal: Boolean,
    )
    private var pendingInsert: PendingInsert? = null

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
    private lateinit var micButton: ImageView
    private lateinit var keysContainer: LinearLayout
    private var symbols = false
    private lateinit var palette: KeyboardPalette

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        refiners = Refiners(this, prefs)
        dictionary = Dictionary(this)
        voice = VoiceCapture(
            this,
            onPartial = { setStatus(it, italic = true) },
            onLevel = ::showLevel,
            onFinished = { onTranscript(it, listenField) },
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
        palette = KeyboardPalette(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(3), dp(6), dp(3), dp(6))
        }
        root.addView(buildStrip())
        keysContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(keysContainer)
        renderKeys()
        return root
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        activeField = fieldKey(attribute)
        passwordField = isPassword(attribute)
        // Back in the field a finished dictation belongs to (e.g. after Nano's foreground screen).
        // Apps often re-bind a field right after it comes back, dropping text sent to the first
        // connection, so wait until the connection has settled.
        handler.removeCallbacks(deliverOnReturn)
        val pending = pendingInsert
        if (pending != null && pending.field == activeField) handler.postDelayed(deliverOnReturn, SETTLE_MS)
    }

    private val deliverOnReturn = Runnable {
        val p = pendingInsert
        if (p != null && p.field == activeField) deliverPending()
    }

    override fun onFinishInput() {
        handler.removeCallbacks(deliverOnReturn)
        activeField = null
        super.onFinishInput()
    }

    /**
     * True in a password field. There the mic is off (nothing is recorded, recognized or sent to
     * a cleanup engine, which may be in the cloud), and selections aren't offered to the dictionary.
     */
    private var passwordField = false
    /** Whether the strip's hint was last set for a password field. */
    private var hintForPassword = false

    private fun isPassword(info: EditorInfo?): Boolean {
        val type = info?.inputType ?: return false
        val variation = type and android.text.InputType.TYPE_MASK_VARIATION
        return when (type and android.text.InputType.TYPE_MASK_CLASS) {
            android.text.InputType.TYPE_CLASS_TEXT -> variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            android.text.InputType.TYPE_CLASS_NUMBER -> variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    /** Identifies a text field; null when nothing editable has focus (TYPE_NULL, e.g. the home screen). */
    private fun fieldKey(info: EditorInfo?) =
        info?.takeIf { it.inputType != android.text.InputType.TYPE_NULL }?.let { "${it.packageName}/${it.fieldId}/${it.inputType}" }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // The same field coming back (e.g. after Nano's brief foreground screen) keeps its state.
        val field = fieldKey(info)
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
        // Held text isn't offered in a password field; it waits for an ordinary one.
        if (pendingInsert != null && !passwordField) showPending()
        // Moving into or out of a password field changes the hint, even when the app restarts
        // input on the same view (Chrome does this between fields on one page).
        if (passwordField != hintForPassword && state == State.IDLE && wordEdit == null) {
            if (passwordField) hideActions()
            setStatus(idleHint())
        }
        hintForPassword = passwordField
        updateMic()
        renderKeys()
    }

    /** Offers "Add to dictionary" whenever the user selects a word or short phrase. */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // In a password field the selection is part of the password: never offer it to the dictionary.
        if (passwordField || wordEdit != null || pendingInsert != null || state != State.IDLE || !::actionButton.isInitialized) return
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
        // The keyboard closing (shade pulled down, app switched, rotation) ends the dictation
        // but keeps what was heard. It's delivered to the field it started in, or held if that's gone.
        if (state == State.LISTENING) {
            setStatus("Finishing…")
            voice.stop()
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
        if (passwordField) {
            setStatus("Voice is off in password fields. Type it instead.")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus("Microphone permission needed — opening Lark settings.")
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        hideActions()
        pendingInsert = null // the user moved on from text they didn't place
        listenField = activeField
        state = State.LISTENING
        updateMic()
        setStatus("Listening… tap ■ when you're done.")
        voice.biasing = dictionary.words()
        voice.start()
    }

    /** [field] is where the dictation started; the text goes nowhere else. */
    private fun onTranscript(heard: String, field: String?) {
        // Known mishearings are fixed before (and after) the AI sees the text.
        val raw = dictionary.applyTo(heard)
        if (!prefs.refineEnabled) {
            state = State.IDLE
            updateMic()
            deliver(PendingInsert(raw, raw, field, "Inserted (AI cleanup is off).", offerOriginal = false))
            return
        }
        state = State.REFINING
        updateMic()
        setStatus("Cleaning up: “$raw”", italic = true)
        refineJob = scope.launch {
            // Whatever goes wrong, the user's words are never lost: the raw transcript goes in instead.
            val result = try {
                val started = android.os.SystemClock.elapsedRealtime()
                val refined = dictionary.applyTo(refiners.current().refine(raw, dictionary.words()))
                // Never log what the user said: only the built-in sample's output is shown.
                val ms = android.os.SystemClock.elapsedRealtime() - started
                android.util.Log.i("LarkIme", "${prefs.engine} cleanup took $ms ms (${raw.length} → ${refined.length} chars)" +
                    if (heard == SAMPLE_TRANSCRIPT) ": $refined" else "")
                PendingInsert(refined, raw, field, "Inserted. Review it, then send.", offerOriginal = true)
            } catch (e: CancellationException) {
                // Only the user's cancel cancels this job; a timeout inside the engine is just a failure.
                if (!isActive) throw e
                android.util.Log.w("LarkIme", "Cleanup timed out", e)
                PendingInsert(raw, raw, field, "Cleanup timed out. Inserted the raw transcript.", offerOriginal = false)
            } catch (e: RefineException) {
                android.util.Log.w("LarkIme", "Cleanup failed", e)
                PendingInsert(raw, raw, field, "${e.message} Inserted the raw transcript.", offerOriginal = false)
            } catch (e: Throwable) {
                // An engine bug (ML Kit, LiteRT native code) must not take the keyboard down with it.
                android.util.Log.e("LarkIme", "Cleanup crashed", e)
                PendingInsert(raw, raw, field, "Cleanup failed (${e.javaClass.simpleName}). Inserted the raw transcript.", offerOriginal = false)
            } finally {
                state = State.IDLE
                updateMic()
            }
            deliver(result)
        }
    }

    /** Inserts [p] if the user is still in the field it belongs to; otherwise holds it for them. */
    private fun deliver(p: PendingInsert) {
        val here = p.field == activeField && currentInputConnection != null
        android.util.Log.d("LarkIme", "deliver: ${if (here) "insert" else "hold"} (field match=${p.field == activeField}, ic=${currentInputConnection != null})")
        // A connection the app no longer serves refuses the text; hold it rather than lose it.
        val inserted = here && insert(p.text, p.raw)
        if (here && !inserted) android.util.Log.w("LarkIme", "deliver: the field refused the text; holding it")
        // Apps hide the keyboard when they lose focus (e.g. to Nano's foreground screen); bring it
        // back so the user sees the result and its actions.
        if (!isInputViewShown && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) requestShowSelf(0)
        if (!inserted) {
            pendingInsert = p
            showPending()
            return
        }
        pendingInsert = null
        hideActions()
        setStatus(p.status)
        if (p.offerOriginal) showAction("Use original") { swapToOriginal() }
    }

    /** Puts held text into the field the user is in now, whichever it is: they asked for it. */
    private fun deliverPending() {
        val p = pendingInsert ?: return
        deliver(PendingInsert(p.text, p.raw, activeField, p.status, p.offerOriginal))
    }

    private fun showPending() {
        if (pendingInsert == null || !::actionButton.isInitialized) return
        // Short: with both chips showing, the strip has room for about two dozen characters.
        setStatus("Held: you left the field.")
        showAction("Insert") { deliverPending() }
        secondaryButton.text = "Discard"
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.setOnClickListener { haptic(it); pendingInsert = null; hideActions(); setStatus(idleHint()) }
        secondaryButton.isFocusable = false
    }

    /** Returns false when the field refused the text (its connection is no longer live). */
    private fun insert(text: String, raw: String): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(1, 0)
        val needsSpace = !before.isNullOrEmpty() && !before.last().isWhitespace()
        val toInsert = if (needsSpace) " $text" else text
        if (!ic.commitText(toInsert, 1)) return false
        lastInserted = toInsert
        lastRaw = if (needsSpace) " $raw" else raw
        return true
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
            setPadding(dp(2), dp(2), dp(4), dp(8))
        }

        // Settings, always one tap away.
        strip.addView(iconButton(R.drawable.ic_settings, "Lark settings") {
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }, LinearLayout.LayoutParams(dp(40), dp(40)))

        statusView = TextView(this).apply {
            setTextColor(palette.textDim)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.05f)
            text = idleHint()
        }
        // A fixed two-line window that follows the newest words as the transcript grows.
        statusScroll = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            addView(statusView)
        }
        strip.addView(statusScroll, LinearLayout.LayoutParams(0, (statusView.lineHeight * 2.1f).toInt(), 1f).apply {
            marginStart = dp(4)
            marginEnd = dp(6)
        })

        actionButton = chip(primary = true)
        strip.addView(actionButton, chipParams())
        secondaryButton = chip(primary = false)
        strip.addView(secondaryButton, chipParams())

        micButton = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = "Dictate"
            elevation = dp(2).toFloat()
            setOnClickListener { haptic(this); onMicTapped() }
            isFocusable = false
            // Test builds only: long-press runs a sample transcript, to test engines without speaking.
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                setOnLongClickListener {
                    if (state == State.IDLE && !passwordField) onTranscript(SAMPLE_TRANSCRIPT, activeField)
                    true
                }
            }
        }
        strip.addView(micButton, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(4) })
        updateMic()
        return strip
    }

    /** A pill-shaped button for the strip's actions ("Use original", "Add to dictionary", Save/Cancel). */
    private fun chip(primary: Boolean) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(typeface, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = (resources.displayMetrics.widthPixels * 0.42f).toInt()
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        setTextColor(if (primary) palette.onAccentContainer else palette.text)
        background = pressable(if (primary) palette.accentContainer else palette.keySpecial, dp(18).toFloat())
        visibility = View.GONE
    }

    private fun chipParams() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(4) }

    private fun iconButton(@androidx.annotation.DrawableRes icon: Int, description: String, onClick: () -> Unit) =
        ImageView(this).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(palette.textDim)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = description
            background = pressable(Color.TRANSPARENT, dp(20).toFloat())
            setOnClickListener { haptic(this); onClick() }
            isFocusable = false
        }

    private fun idleHint() = when {
        passwordField -> "Password field: voice is off."
        !prefs.refineEnabled -> "Tap the mic and speak. (AI cleanup is off.)"
        prefs.engine == Engine.CLAUDE && prefs.apiKey.isBlank() -> "Add your API key in Lark settings to use Claude."
        else -> "Tap the mic and speak."
    }

    private fun setStatus(text: String, italic: Boolean = false) {
        if (!::statusView.isInitialized) return
        statusView.text = text
        statusView.setTypeface(null, if (italic) Typeface.ITALIC else Typeface.NORMAL)
        statusView.setTextColor(if (italic) palette.text else palette.textDim)
        // Show the end of the text: live transcripts grow at the bottom.
        statusScroll.post { statusScroll.smoothScrollTo(0, statusView.height - statusScroll.height) }
    }

    private fun showAction(label: String, onClick: () -> Unit) {
        actionIsAddWord = false
        actionButton.text = label
        actionButton.visibility = View.VISIBLE
        actionButton.setOnClickListener { haptic(it); onClick() }
        actionButton.isFocusable = false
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
        secondaryButton.setOnClickListener { haptic(it); cancelWordEdit() }
        secondaryButton.isFocusable = false
        refreshWordEdit()
        renderKeys()
    }

    private fun refreshWordEdit() {
        val edit = wordEdit ?: return
        setStatus("Spell it your way: ${edit.text}▏")
    }

    private fun cancelWordEdit() {
        wordEdit = null
        renderKeys()
        hideActions()
        setStatus(idleHint())
    }

    private fun saveWordEdit() {
        val edit = wordEdit ?: return
        val word = edit.text.toString().trim()
        wordEdit = null
        renderKeys()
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
        val scale = 1f + 0.18f * level
        micButton.animate().scaleX(scale).scaleY(scale).setDuration(90).start()
    }

    private fun updateMic() {
        if (!::micButton.isInitialized) return
        if (state != State.LISTENING) {
            level = 0f
            micButton.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }
        val (icon, bg, fg, description) = when (state) {
            State.IDLE ->
                if (passwordField) Quad(R.drawable.ic_mic, palette.keySpecial, palette.textDim, "Voice is off in password fields")
                else Quad(R.drawable.ic_mic, palette.accent, palette.onAccent, "Dictate")
            State.LISTENING -> Quad(R.drawable.ic_stop, palette.recording, Color.WHITE, "Stop and insert")
            State.REFINING -> Quad(R.drawable.ic_close, palette.keySpecial, palette.text, "Cancel cleanup")
        }
        micButton.setImageResource(icon)
        micButton.imageTintList = android.content.res.ColorStateList.valueOf(fg)
        micButton.background = pressable(bg, dp(26).toFloat())
        micButton.contentDescription = description
        micButton.alpha = if (state == State.IDLE && passwordField) 0.5f else 1f
    }

    private data class Quad(val icon: Int, val bg: Int, val fg: Int, val description: String)

    private fun renderKeys() {
        if (!::keysContainer.isInitialized) return
        keysContainer.removeAllViews()
        val rows = if (symbols) SYMBOL_ROWS else LETTER_ROWS
        rows.forEachIndexed { i, row ->
            val line = newRow()
            if (i == 1 && !symbols) line.setPadding(dp(18), 0, dp(18), 0)
            if (i == 2) {
                if (symbols) line.addView(spacer(1.5f))
                else line.addView(iconKey(shiftIcon(), 1.5f, if (shift != Shift.OFF) palette.accentContainer else palette.keySpecial, "Shift") { onShift() })
            }
            row.forEach { ch ->
                val label = if (shift != Shift.OFF && !symbols) ch.uppercase() else ch
                line.addView(charKey(label))
            }
            if (i == 2) line.addView(repeatingKey(R.drawable.ic_backspace, 1.5f, "Delete") { backspace() })
            keysContainer.addView(line)
        }
        val bottom = newRow()
        bottom.addView(textKey(if (symbols) "ABC" else "?123", 1.5f, palette.keySpecial, small = true) { symbols = !symbols; renderKeys() })
        bottom.addView(iconKey(R.drawable.ic_globe, 1f, palette.keySpecial, "Switch keyboard") { switchKeyboard() })
        bottom.addView(charKey(",", 1f))
        bottom.addView(textKey("Lark", 4f, palette.key, small = true, dim = true) { commit(" ") })
        bottom.addView(charKey(".", 1f))
        bottom.addView(enterKey())
        keysContainer.addView(bottom)
    }

    private enum class Shift { OFF, ONCE, LOCKED }
    private var shift = Shift.OFF
    private var lastShiftTap = 0L

    /** Tap: capitalize the next letter. Double-tap: caps lock. Tap again: off. */
    private fun onShift() {
        val now = android.os.SystemClock.uptimeMillis()
        shift = when {
            shift == Shift.ONCE && now - lastShiftTap < 350 -> Shift.LOCKED
            shift == Shift.OFF -> Shift.ONCE
            else -> Shift.OFF
        }
        lastShiftTap = now
        renderKeys()
    }

    private fun shiftIcon() = when (shift) {
        Shift.OFF -> R.drawable.ic_shift
        Shift.ONCE -> R.drawable.ic_shift_on
        Shift.LOCKED -> R.drawable.ic_caps_lock
    }

    private fun enterKey(): View {
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val actionKey = !noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        val bg = if (actionKey || wordEdit != null) palette.accent else palette.keySpecial
        val fg = if (actionKey || wordEdit != null) palette.onAccent else palette.text
        return when {
            !actionKey -> iconKey(R.drawable.ic_return, 1.5f, bg, "Enter", fg) { enter() }
            action == EditorInfo.IME_ACTION_SEND -> iconKey(R.drawable.ic_send, 1.5f, bg, "Send", fg) { enter() }
            action == EditorInfo.IME_ACTION_SEARCH -> iconKey(R.drawable.ic_search, 1.5f, bg, "Search", fg) { enter() }
            action == EditorInfo.IME_ACTION_DONE -> iconKey(R.drawable.ic_check, 1.5f, bg, "Done", fg) { enter() }
            action == EditorInfo.IME_ACTION_GO -> textKey("Go", 1.5f, bg, small = true, color = fg) { enter() }
            action == EditorInfo.IME_ACTION_NEXT -> textKey("Next", 1.5f, bg, small = true, color = fg) { enter() }
            else -> iconKey(R.drawable.ic_return, 1.5f, bg, "Enter", fg) { enter() }
        }
    }

    private fun newRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54))
    }

    private fun spacer(weight: Float) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
    }

    private fun charKey(label: String, weight: Float = 1f) = textKey(label, weight, palette.key) {
        commit(label)
        if (shift == Shift.ONCE) { shift = Shift.OFF; renderKeys() }
    }

    private fun textKey(
        label: String, weight: Float, bg: Int,
        small: Boolean = false, dim: Boolean = false, color: Int = palette.text,
        onClick: () -> Unit,
    ) = TextView(this).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(if (dim) palette.textDim else color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, if (small) 14f else 21f)
        if (small) setTypeface(typeface, Typeface.BOLD)
        styleKey(this, weight, bg, onClick)
    }

    private fun iconKey(
        @androidx.annotation.DrawableRes icon: Int, weight: Float, bg: Int, description: String,
        tint: Int = palette.text, onClick: () -> Unit,
    ) = ImageView(this).apply {
        setImageResource(icon)
        imageTintList = android.content.res.ColorStateList.valueOf(tint)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        styleKey(this, weight, bg, onClick)
    }

    private fun styleKey(view: View, weight: Float, bg: Int, onClick: () -> Unit) {
        view.background = pressable(bg, dp(10).toFloat())
        view.elevation = dp(1).toFloat()
        view.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight)
            .apply { setMargins(dp(3), dp(4), dp(3), dp(4)) }
        view.setOnClickListener { haptic(it); onClick() }
        view.isFocusable = false // a keyboard's own keys never take focus
    }

    /** A key that repeats while held, for backspace. */
    private fun repeatingKey(@androidx.annotation.DrawableRes icon: Int, weight: Float, description: String, action: () -> Unit): View {
        val view = iconKey(icon, weight, palette.keySpecial, description) {}
        val repeater = object : Runnable {
            override fun run() { action(); handler.postDelayed(this, 60) }
        }
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { haptic(v); action(); handler.postDelayed(repeater, 400); v.isPressed = true }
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

    /** A rounded background with the standard Android ripple when pressed. */
    private fun pressable(color: Int, radius: Float) = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(palette.ripple),
        if (Color.alpha(color) == 0) null else rounded(color, radius),
        rounded(Color.WHITE, radius),
    )

    private fun haptic(view: View) {
        view.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
    }

    companion object {
        private const val MAX_WORD = 40
        /** How long a returning field's connection must stay put before held text goes in. */
        private const val SETTLE_MS = 300L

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
