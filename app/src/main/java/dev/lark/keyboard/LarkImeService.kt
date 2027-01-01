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
import android.view.WindowInsets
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
import kotlinx.coroutines.withContext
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
        /** The cleanup failed and [text] is the raw transcript: show [status] before the buttons. */
        val failed: Boolean = false,
        /** The version [text] is, and the basic cleanup it was made from. */
        val version: Version = Version.BASIC, val basic: String = text,
    )
    private var pendingInsert: PendingInsert? = null

    /** The versions of a dictation the strip's buttons switch between. [Prefs.cleanupLevel] says which goes in first. */
    private class Version private constructor(val style: Style?) {
        val label: String get() = style?.label ?: "Original"
        val isTranslation: Boolean get() = style?.isTranslation == true
        /** One of those under "⋯". */
        val isMore: Boolean get() = isTranslation || style?.isDialect == true

        companion object {
            private val made = Style.entries.associateWith { Version(it) }
            fun of(style: Style) = made.getValue(style)
            val ORIGINAL = Version(null)
            val BASIC = of(Style.BASIC)
            val GRAMMAR = of(Style.GRAMMAR)
            val PRO = of(Style.PRO)
        }
    }

    /**
     * The last voice insert, so the Original / Grammar / Pro buttons can replace it however it
     * was edited since: the field's text on each side of it ([before], [after]; see DictatedSpan),
     * the space Lark put in front of it, and each version made so far.
     */
    private class Inserted(
        val field: String?, var before: String, var after: String, val space: String,
        val versions: MutableMap<Version, String>, var showing: Version,
        /** Text the user typed rather than dictated: its "basic" version is simply what they wrote. */
        val typed: Boolean = false,
    ) {
        /** What Grammar and Pro start from: the basic cleanup, or the user's own edit of the text. */
        var source: String = versions.getValue(Version.BASIC)
        /** The version the translations are of. */
        var translated = Version.BASIC
    }
    private var inserted: Inserted? = null
    private var versionJob: Job? = null
    /** The version being made right now, shown on its button as "Grammar…". */
    private var making: Version? = null
    /** The selection's start in the field, as the app last reported it. */
    private var selStart = -1

    private lateinit var statusView: TextView
    private lateinit var statusScroll: android.widget.ScrollView
    /** Shown in the strip while the space bar moves the cursor. */
    private lateinit var lens: CursorLens
    private var level = 0f
    private lateinit var actionButton: TextView
    private lateinit var secondaryButton: TextView
    private var actionIsAddWord = false
    /** The strip shows the Original / Grammar / Pro buttons. */
    private var actionIsSwap = false
    private lateinit var versionBar: LinearLayout
    private val versionChips = HashMap<Version, TextView>()
    /** The "⋯" button's row of translations and fun dialects, shown in place of [versionBar]. */
    private lateinit var dialectBar: android.widget.HorizontalScrollView
    private lateinit var moreChip: TextView
    private var showingDialects = false
    /** The ones the user has on in settings. */
    private var moreStyles: Set<Style> = emptySet()

    /** While set, the keys type into this word instead of the app's field. */
    private class WordEdit(val heard: String, val text: StringBuilder)
    private var wordEdit: WordEdit? = null
    /** While set, the keys type into this search for an emoji. */
    private var emojiSearch: StringBuilder? = null
    /** The keys are typing into the strip, not the app's field. */
    private val spelling get() = wordEdit != null || emojiSearch != null
    private lateinit var emojiPanel: EmojiPanel
    private lateinit var emojiBar: LinearLayout
    private lateinit var emojiScroll: android.widget.HorizontalScrollView
    private lateinit var emojiMemory: EmojiMemory
    private var emojiList: EmojiList? = null
    /** The language the keys and words are in. */
    private var language: LanguagePack? = null

    /** A low screen (a phone held sideways): shorter keys and strip, to leave the app some room. */
    private var low = false
    /** The screen is wide enough to do something with: unfolded, sideways, a tablet. */
    private var wide = false
    /** The keys are split between its edges ([Prefs.splitWide]). */
    private var split = false
    private lateinit var micButton: ImageView
    private lateinit var keyboard: KeyboardView
    private var symbols = false
    /** The second page of them. */
    private var moreSymbols = false
    /** The page of terminal keys, if it's switched on ([Prefs.toolKeys]). */
    private var tools = false
    private var toolsOn = false
    /** Ctrl and Alt, held for the next key (KeyEvent meta state). */
    private var held = 0

    /** The pad a number-only field gets in place of the letters. */
    private enum class Pad { NUMBER, PHONE, DATE, PIN, /** Opened by the user, in a field for any text. */ ASKED }
    /** The user asked for letters in a number field (some forms are mislabeled); until the next field. */
    private var padOff = false
    /** The user held ?123: the number pad, whatever the field, until ABC or another field. */
    private var padAsked = false
    private lateinit var palette: KeyboardPalette

    /** Swipe typing's word finder; null until its word list has loaded (or with swiping off). */
    private var glide: GlideDecoder? = null
    private var autocorrect: Autocorrect? = null
    private var correcting = false
    /** The words offered while typing; it also helps swiping and autocorrect tell similar words apart. */
    private var suggester: Suggester? = null
    private var suggestions = false
    /** The user is typing by hand, so the strip shows suggestions; until a dictation, or the ✦ button. */
    private var typing = false
    private var suggestJob: Job? = null
    /** What the suggestions in the strip are for, so they aren't worked out twice. */
    private var suggestedFor: String? = null
    private var wordsLoading = false
    /** The word being tapped out, letter by letter: only a word typed here and now is ever corrected. */
    private val tapped = StringBuilder()
    /** Words the user put back after a correction: not touched again while the keyboard runs. Never stored. */
    private val leaveAlone = HashSet<String>()
    /** The personal dictionary, for swiping. */
    private var glideOwnWords: GlideLexicon? = null
    private var ownWords: List<String> = emptyList()
    /**
     * The word just swiped, still right before the cursor, and the other words it could have been.
     * Also a word just corrected: then [typed] is what the user tapped, and [tail] what ended it.
     */
    private class Swiped(
        val text: String, val choices: List<String>, val typed: String? = null, val tail: String = "",
        /** Nothing to choose from (a suggestion they picked): the strip moves on to the next word. */
        val settled: Boolean = false,
    ) {
        val inField get() = text + tail
    }
    private var swiped: Swiped? = null
    private lateinit var choiceBar: LinearLayout

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        Lang.choose(this, prefs)
        language = Lang.pack
        refiners = Refiners(this, prefs)
        dictionary = Dictionary(this)
        emojiMemory = EmojiMemory(this)
        voice = VoiceCapture(
            this,
            onPartial = { setStatus(it, italic = true); stayAwake() },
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
        palette = KeyboardPalette(this, prefs.theme)
        // New views (first time, turned sideways, unfolded, another theme): the strip starts over.
        actionIsSwap = false
        actionIsAddWord = false
        showingDialects = false
        wordEdit = null
        emojiSearch = null
        suggestedFor = null
        val screen = resources.configuration
        low = screen.screenHeightDp < LOW_DP
        wide = screen.screenWidthDp >= WIDE_DP
        split = wide && prefs.splitWide
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(3), dp(6), dp(3), dp(6))
            // A held key's alternates can reach up over the strip.
            clipChildren = false
            clipToPadding = false
            // Since Android 15 (for apps targeting it) the keyboard's window reaches under the
            // navigation bar: keep the keys clear of it, with our background showing behind it.
            setOnApplyWindowInsetsListener { v, insets -> padForNavBar(v, insets); insets }
        }
        root.addView(buildStrip())
        keyboard = KeyboardView(this, palette, rowDp = if (low) 40 else 54, split = split).apply { contentDescription = tr("Keyboard") }
        root.addView(keyboard)
        emojiPanel = EmojiPanel(this, palette, emojiMemory, ::typeEmoji, onLetters = ::closeEmoji, onSearch = ::searchEmoji, onDelete = ::backspace)
        emojiPanel.visibility = View.GONE
        root.addView(emojiPanel)
        renderKeys()
        return root
    }

    /** Never the full-screen text box Android would put over the app sideways: the keyboard is low enough there. */
    override fun onEvaluateFullscreenMode() = false

    /**
     * Pads [v] by the navigation bar. Its size is taken whether or not it counts as visible: as
     * the keyboard first slides in, Android can report the bar hidden (zero), and the bottom row
     * then sat under the phone's buttons until something laid the keyboard out again.
     *
     * With gesture navigation the bar itself is thin (15dp on Samsung), but Android draws its
     * "hide keyboard" and "switch keyboard" buttons in a taller strip (48dp) over the bottom of this
     * window. It reports that strip as the window's caption bar; see also [navButtonsHeight].
     */
    private fun padForNavBar(v: View, insets: WindowInsets) {
        val nav = if (Build.VERSION.SDK_INT >= 30) {
            val buttons = maxOf(insets.getInsets(WindowInsets.Type.captionBar()).bottom, navButtonsHeight())
            insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).let {
                // Sideways, the camera can be at either end.
                val camera = insets.getInsets(WindowInsets.Type.displayCutout())
                intArrayOf(maxOf(it.left, camera.left), maxOf(it.right, camera.right), maxOf(it.bottom, buttons))
            }
        } else {
            @Suppress("DEPRECATION")
            intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
        }
        val (l, t, r, b) = listOf(dp(3) + nav[0], dp(6), dp(3) + nav[1], dp(6) + nav[2])
        if (v.paddingLeft != l || v.paddingTop != t || v.paddingRight != r || v.paddingBottom != b) v.setPadding(l, t, r, b)
    }

    /**
     * The height of the strip of buttons Android itself adds to this window with gesture navigation,
     * or 0 without one. Measured, because not every Android version reports it as an inset.
     */
    private fun navButtonsHeight(): Int {
        val decor = window?.window?.decorView as? ViewGroup ?: return 0
        for (i in 0 until decor.childCount) {
            val child = decor.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.javaClass.name.startsWith("android.inputmethodservice.navigationbar.")) {
                // Until it's laid out, the height it asks for; never a whole-window one.
                val height = if (child.height > 0) child.height else child.layoutParams?.height ?: 0
                return height.coerceIn(0, dp(64))
            }
        }
        return 0
    }

    override fun onWindowShown() {
        super.onWindowShown()
        if (!::keyboard.isInitialized) return
        // Read the insets again each time the keyboard opens, rather than trusting the last ones,
        // and once more when it has been laid out, buttons included.
        val root = keyboard.parent as? View ?: return
        root.rootWindowInsets?.let { padForNavBar(root, it) }
        root.requestApplyInsets()
        root.post { root.rootWindowInsets?.let { padForNavBar(root, it) } }
        // The phone's buttons sit on our background: dark ones on the light keyboard, light on the dark.
        if (Build.VERSION.SDK_INT >= 30) {
            val light = android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window?.window?.insetsController?.setSystemBarsAppearance(if (palette.dark) 0 else light, light)
        }
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        activeField = fieldKey(attribute)
        passwordField = isPassword(attribute)
        selStart = attribute?.initialSelStart ?: -1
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
        // Light/dark changed in settings since the keys were built: build them again. (A change of
        // the phone's own mode recreates the view by itself.)
        // So did the language, here or in the phone's settings: its words and keys go with it.
        // (Settings may have switched it already: they share the process, so compare with what this was built for.)
        if (state == State.IDLE && !spelling) Lang.choose(this, prefs)
        val otherLanguage = state == State.IDLE && !spelling && language !== Lang.pack
        if (otherLanguage) forgetLanguage()
        if (state == State.IDLE && !spelling &&
            (otherLanguage || KeyboardPalette(this, prefs.theme).dark != palette.dark || split != (wide && prefs.splitWide))
        ) {
            setInputView(onCreateInputView())
            setStatus(idleHint())
        }
        // The same field coming back (e.g. after Nano's brief foreground screen) keeps its state.
        val field = fieldKey(info)
        val sameField = field != null && field == currentField
        suggestions = prefs.suggestions
        moreStyles = prefs.moreStyles
        prepareGlide()
        toolsOn = prefs.toolKeys
        if (!restarting && !sameField) { typing = false; suggestJob?.cancel(); endSwiped(); tapped.clear(); padOff = false; padAsked = false }
        currentField = field
        if (!restarting && !sameField) {
            forgetInsert()
            wordEdit = null
            closeEmoji()
            if (state == State.IDLE) setStatus(idleHint())
            hideActions()
            // Load the on-device model while the user gets ready to speak.
            scope.launch { refiners.warmUp() }
        }
        // Emptied while the keyboard wasn't connected to it (e.g. by an app's own Clear button):
        // the last insert is gone, and so are its buttons.
        if (inserted != null && fieldIsEmpty()) {
            forgetInsert()
            if (actionIsSwap) { hideActions(); if (state == State.IDLE) setStatus(idleHint()) }
        }
        // Held text isn't offered in a password field; it waits for an ordinary one.
        if (pendingInsert != null && !passwordField) showPending()
        else if (state == State.IDLE && !spelling && !actionIsSwap) showSwapAction()
        // Moving into or out of a password field changes the hint, even when the app restarts
        // input on the same view (Chrome does this between fields on one page).
        if (passwordField != hintForPassword && state == State.IDLE && !spelling) {
            if (passwordField) hideActions()
            setStatus(idleHint())
        }
        hintForPassword = passwordField
        updateMic()
        autoShiftOff = false
        renderKeys()
        updateAutoShift()
    }

    /** Offers "Add to dictionary" whenever the user selects a word or short phrase. */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // A selection made leftwards reports its start after its end.
        selStart = minOf(newSelStart, newSelEnd)
        if (cursorSlider.active) { cursorSlider.arrived(); return } // the rest when it's done
        updateAutoShift()
        // An emptied field (message sent, or cleared): the last insert is gone, and so is its swap.
        if (inserted != null && newSelStart == 0 && newSelEnd == 0 && fieldIsEmpty()) {
            forgetInsert()
            if (actionIsSwap) { hideActions(); setStatus(idleHint()) }
        } else if (inserted == null && actionIsSwap && newSelStart == 0 && newSelEnd == 0 && fieldIsEmpty()) {
            hideActions(); setStatus(idleHint())
        }
        // The cursor left the swiped word (moved, or the message was sent): its other choices no longer apply.
        if (swiped != null && !swipedStillThere()) endSwiped()
        // In a password field the selection is part of the password: never offer it to the dictionary.
        if (passwordField || spelling || pendingInsert != null || state != State.IDLE || !::actionButton.isInitialized) return
        val selected = if (newSelEnd != newSelStart) currentInputConnection?.getSelectedText(0)?.toString()?.trim() else null
        // A word or name can go in the dictionary; more than that is text to clean up.
        if (!selected.isNullOrEmpty() && selected.length <= MAX_WORD && '\n' !in selected && selected.count { it == ' ' } < 3) {
            showAction(tr("Add “{0}” to dictionary", selected)) { startWordEdit(selected) }
            actionIsAddWord = true
        } else if (actionIsAddWord) {
            hideActions()
            showSwapAction() // the selection's offer gives way to "Use original" again
        } else if (!actionIsSwap && swiped == null && android.os.SystemClock.uptimeMillis() > noticeUntil) {
            showSwapAction() // a few words typed: offer to clean them up
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // Next time it opens on the letters (or the field's number pad), whatever page it was left on.
        symbols = false
        moreSymbols = false
        tools = false
        held = 0
        padOff = false
        padAsked = false
        if (::emojiPanel.isInitialized) closeEmoji()
        // The keyboard closing (shade pulled down, app switched, rotation) ends the dictation
        // but keeps what was heard. It's delivered to the field it started in, or held if that's gone.
        if (state == State.LISTENING) {
            setStatus(tr("Finishing…"))
            voice.stop()
        }
        super.onFinishInputView(finishingInput)
    }

    // ---- Voice flow -------------------------------------------------------------

    private fun onMicTapped() {
        if (wordEdit != null) { cancelWordEdit(); return }
        if (emojiSearch != null) closeEmoji()
        when (state) {
            State.IDLE -> startListening()
            State.LISTENING -> { setStatus(tr("Finishing…")); voice.stop() }
            State.REFINING -> {
                refineJob?.cancel()
                state = State.IDLE
                updateMic()
                setStatus(tr("Cancelled."))
            }
        }
    }

    private fun startListening() {
        if (passwordField) {
            setStatus(tr("Voice is off in password fields. Type it instead."))
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setStatus(tr("Microphone permission needed — opening LarkBoard settings."))
            startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        typing = false
        suggestJob?.cancel()
        endSwiped()
        hideActions()
        pendingInsert = null // the user moved on from text they didn't place
        forgetInsert()
        listenField = activeField
        state = State.LISTENING
        updateMic()
        setStatus(tr("Listening… tap ■ when you're done."))
        voice.biasing = dictionary.words()
        voice.quietBackground = prefs.quietBackground
        if (prefs.refineEnabled) {
            // The basic cleanup comes first, so it's read last, freshest in the server's memory.
            scope.launch { runCatching { refiners.current().prepare(listOfNotNull(prefs.cleanupLevel.style, Style.BASIC)) } }
        }
        voice.start()
    }

    /** [field] is where the dictation started; the text goes nowhere else. */
    private fun onTranscript(heard: String, field: String?) {
        // Known mishearings are fixed before (and after) the AI sees the text.
        val raw = dictionary.applyTo(heard)
        if (!prefs.refineEnabled) {
            state = State.IDLE
            updateMic()
            deliver(PendingInsert(raw, raw, field, tr("Inserted (AI cleanup is off)."), offerOriginal = false))
            return
        }
        state = State.REFINING
        updateMic()
        setStatus(tr("Cleaning up: “{0}”", raw), italic = true)
        refineJob = scope.launch {
            // Whatever goes wrong, the user's words are never lost: the raw transcript goes in instead.
            val result = try {
                val started = android.os.SystemClock.elapsedRealtime()
                // Number self-corrections ("at 3 no 4") are fixed by rule first; the model fumbles them.
                val refined = dictionary.applyTo(SpokenFixes.after(refiners.current().refine(SpokenFixes.apply(raw), dictionary.words())))
                // Never log what the user said: only the built-in sample's output is shown.
                val ms = android.os.SystemClock.elapsedRealtime() - started
                android.util.Log.i("LarkIme", "${prefs.engine} cleanup took $ms ms (${raw.length} → ${refined.length} chars)" +
                    if (heard == SAMPLE_TRANSCRIPT) ": $refined" else "")
                furtherCleaned(refined, raw, field).let { p ->
                    // The phone's own engine had to step in: say so, once.
                    val note = refiners.takeNote() ?: return@let p
                    PendingInsert(p.text, p.raw, p.field, note, p.offerOriginal, failed = true, p.version, p.basic)
                }
            } catch (e: CancellationException) {
                // Only the user's cancel cancels this job; a timeout inside the engine is just a failure.
                if (!isActive) throw e
                android.util.Log.w("LarkIme", "Cleanup timed out", e)
                PendingInsert(raw, raw, field, tr("Cleanup timed out. Inserted the raw transcript."), offerOriginal = true, failed = true)
            } catch (e: RefineException) {
                android.util.Log.w("LarkIme", "Cleanup failed", e)
                PendingInsert(raw, raw, field, tr("{0} Inserted the raw transcript.", e.message), offerOriginal = true, failed = true)
            } catch (e: Throwable) {
                // An engine bug (ML Kit, LiteRT native code) must not take the keyboard down with it.
                android.util.Log.e("LarkIme", "Cleanup crashed", e)
                PendingInsert(raw, raw, field, tr("Cleanup failed ({0}). Inserted the raw transcript.", e.javaClass.simpleName), offerOriginal = true, failed = true)
            } finally {
                state = State.IDLE
                updateMic()
            }
            deliver(result)
        }
    }

    /**
     * Takes a basic cleanup on to the level the user wants inserted. If that step fails, the basic
     * cleanup goes in, with a note.
     */
    private suspend fun furtherCleaned(basic: String, raw: String, field: String?): PendingInsert {
        val version = Version.of(prefs.cleanupLevel.style ?: Style.BASIC)
        if (version == Version.BASIC) return PendingInsert(basic, raw, field, tr("Inserted. Review it, then send."), offerOriginal = true)
        return try {
            val started = android.os.SystemClock.elapsedRealtime()
            val text = dictionary.applyTo(SpokenFixes.after(refiners.current().refine(basic, dictionary.words(), version.style!!)))
            android.util.Log.i("LarkIme", "${prefs.engine} ${version.style} took ${android.os.SystemClock.elapsedRealtime() - started} ms before inserting")
            PendingInsert(text, raw, field, tr("Inserted. Review it, then send."), offerOriginal = true, version = version, basic = basic)
        } catch (e: Exception) {
            // The user's own cancel stops everything; anything else still leaves a good basic cleanup.
            if (e is CancellationException && !kotlin.coroutines.coroutineContext.isActive) throw e
            android.util.Log.w("LarkIme", "${version.style} before inserting failed", e)
            PendingInsert(basic, raw, field, tr("Couldn't do {0}. Inserted the basic cleanup.", version.label), offerOriginal = true, failed = true)
        }
    }

    /** Inserts [p] if the user is still in the field it belongs to; otherwise holds it for them. */
    private fun deliver(p: PendingInsert) {
        val here = p.field == activeField && currentInputConnection != null
        android.util.Log.d("LarkIme", "deliver: ${if (here) "insert" else "hold"} (field match=${p.field == activeField}, ic=${currentInputConnection != null})")
        // A connection the app no longer serves refuses the text; hold it rather than lose it.
        val done = if (here) insert(p) else null
        if (here && done == null) android.util.Log.w("LarkIme", "deliver: the field refused the text; holding it")
        // Apps hide the keyboard when they lose focus (e.g. to Nano's foreground screen); bring it
        // back so the user sees the result and its actions.
        if (!isInputViewShown && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) requestShowSelf(0)
        if (done == null) {
            pendingInsert = p
            showPending()
            return
        }
        pendingInsert = null
        typing = false
        suggestJob?.cancel()
        inserted = done.takeIf { p.offerOriginal }
        hideActions()
        setStatus(p.status)
        // A failure's message stays up a moment before the buttons take the strip.
        if (p.failed) noticeUntil = android.os.SystemClock.uptimeMillis() + NOTICE_MS
        if (p.failed) handler.postDelayed({ if (inserted === done && state == State.IDLE && !actionIsSwap) showSwapAction() }, NOTICE_MS)
        else showSwapAction()
    }

    /** Puts held text into the field the user is in now, whichever it is: they asked for it. */
    private fun deliverPending() {
        val p = pendingInsert ?: return
        deliver(PendingInsert(p.text, p.raw, activeField, p.status, p.offerOriginal, p.failed, p.version, p.basic))
    }

    private fun showPending() {
        if (pendingInsert == null || !::actionButton.isInitialized) return
        // Short: with both chips showing, the strip has room for about two dozen characters.
        setStatus(tr("Held: you left the field."))
        showAction(tr("Insert")) { deliverPending() }
        secondaryButton.text = tr("Discard")
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.setOnClickListener { haptic(it); pendingInsert = null; hideActions(); setStatus(idleHint()) }
        secondaryButton.isFocusable = false
    }

    /**
     * Types [p]'s text at the cursor. Returns what's needed to swap it later, or null when the field
     * refused it (its connection is no longer live).
     */
    private fun insert(p: PendingInsert): Inserted? {
        val ic = currentInputConnection ?: return null
        val before = ic.getTextBeforeCursor(FIELD_CHARS, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(FIELD_CHARS, 0)?.toString().orEmpty()
        val needsSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val space = if (needsSpace) " " else ""
        if (!ic.commitText(space + p.text, 1)) return null
        val versions = mutableMapOf(Version.ORIGINAL to p.raw, Version.BASIC to p.basic, p.version to p.text)
        return Inserted(activeField, before, after, space, versions, showing = p.version)
    }

    /** The field's whole text, or null when it can't be read in full (very long, or the app won't say). */
    private fun fieldText(): String? {
        val ic = currentInputConnection ?: return null
        val before = ic.getTextBeforeCursor(FIELD_CHARS, 0)?.toString()
        val after = ic.getTextAfterCursor(FIELD_CHARS, 0)?.toString()
        // Fewer characters than asked for means we got everything on that side, from the very start.
        if (before != null && after != null && before.length < FIELD_CHARS && after.length < FIELD_CHARS &&
            (selStart < 0 || before.length == selStart)
        ) return before + ic.getSelectedText(0)?.toString().orEmpty() + after
        // Some apps cap those reads; ask for the whole text instead.
        val extracted = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
        return extracted?.text?.takeIf { extracted.startOffset == 0 && it.length < FIELD_CHARS }?.toString()
    }

    private fun fieldIsEmpty(): Boolean {
        val ic = currentInputConnection ?: return false
        return ic.getTextBeforeCursor(1, 0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0).isNullOrEmpty()
    }

    /** A message is in the strip until then: don't cover it with the buttons. */
    private var noticeUntil = 0L

    /**
     * Whether this field holds typed text worth offering Grammar, Pro and the styles for: a couple
     * of words, in a field for prose. Nothing is read further, or sent, until a button is tapped.
     */
    private fun typedTextHere(): Boolean {
        val info = currentInputEditorInfo ?: return false
        if (state != State.IDLE || passwordField || spelling || pendingInsert != null || !prefs.refineEnabled) return false
        if (info.inputType and android.text.InputType.TYPE_MASK_CLASS != android.text.InputType.TYPE_CLASS_TEXT) return false
        when (info.inputType and android.text.InputType.TYPE_MASK_VARIATION) {
            android.text.InputType.TYPE_TEXT_VARIATION_URI, android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER -> return false
        }
        when (info.imeOptions and EditorInfo.IME_MASK_ACTION) { EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_GO -> return false }
        val ic = currentInputConnection ?: return false
        val near = ic.getTextBeforeCursor(80, 0)?.toString().orEmpty() + ic.getSelectedText(0)?.toString().orEmpty() + ic.getTextAfterCursor(80, 0)?.toString().orEmpty()
        return near.trim().any { it.isWhitespace() }
    }

    /**
     * The typed text a button was tapped for: what's selected, or else the whole field; in a long
     * document, only the paragraph the cursor is in. Null when it can't be read.
     */
    private fun typedText(): Inserted? {
        val ic = currentInputConnection ?: return null
        val full = fieldText() ?: return null
        val selected = ic.getSelectedText(0)?.length ?: 0
        val cursor = selStart.coerceIn(0, full.length)
        var (start, end) = when {
            selected > 0 && cursor + selected <= full.length -> cursor to cursor + selected
            full.length <= WHOLE_FIELD -> 0 to full.length
            else -> (full.lastIndexOf('\n', cursor - 1) + 1) to full.indexOf('\n', cursor).let { if (it < 0) full.length else it }
        }
        while (start < end && full[start].isWhitespace()) start++
        while (end > start && full[end - 1].isWhitespace()) end--
        if (start == end) return null
        val text = full.substring(start, end)
        return Inserted(activeField, full.substring(0, start), full.substring(end), "",
            mutableMapOf(Version.ORIGINAL to text, Version.BASIC to text), Version.BASIC, typed = true)
    }

    /** Shows the Original / Grammar / Pro buttons for the last insert, if it's in this field, or for typed text. */
    private fun showSwapAction() {
        val ins = inserted
        if (suggesting()) { refreshSuggestions(); return } // ✦ among them brings these buttons
        if (!::versionBar.isInitialized || swiped != null || emojiSearch != null) return
        if (if (ins != null) ins.field != activeField else !typedTextHere()) return
        // Typed text is the original, until something has been made of it.
        versionChips[Version.ORIGINAL]?.visibility = if (ins == null || ins.typed && ins.versions.size <= 2) View.GONE else View.VISIBLE
        choiceBar.visibility = View.GONE
        actionButton.visibility = View.GONE
        secondaryButton.visibility = View.GONE
        statusScroll.visibility = View.GONE
        if (moreStyles.isEmpty()) showingDialects = false
        moreChip.visibility = if (moreStyles.isEmpty()) View.GONE else View.VISIBLE
        versionBar.visibility = if (showingDialects) View.GONE else View.VISIBLE
        dialectBar.visibility = if (showingDialects) View.VISIBLE else View.GONE
        actionIsSwap = true
        for ((version, chip) in versionChips) {
            chip.text = if (version == making) "${version.label}…" else version.label
            styleChip(chip, selected = version == ins?.showing)
            if (version.isMore) chip.visibility = if (version.style in moreStyles) View.VISIBLE else View.GONE
        }
        // "⋯" is lit while one of its versions is showing (or being made), so it's clear where it came from.
        styleChip(moreChip, selected = ins?.showing?.isMore == true || making?.isMore == true)
    }

    private fun styleChip(chip: TextView, selected: Boolean) {
        chip.setTextColor(if (selected) palette.onAccentContainer else palette.text)
        chip.background = pressable(if (selected) palette.accentContainer else palette.keySpecial, dp(18).toFloat())
        chip.isSelected = selected
    }

    /**
     * A button was tapped. Its version replaces the dictated text, made first if need be;
     * tapping the version already showing goes back to the basic cleanup.
     */
    private fun pickVersion(tapped: Version) {
        typing = false
        // Typed text has no insert yet; and a selection says exactly what to work on.
        if (inserted == null || !currentInputConnection?.getSelectedText(0).isNullOrEmpty()) {
            versionJob?.cancel()
            making = null
            inserted = typedText()
            if (inserted == null) { flashStatus(tr("Can't read the text in this field.")); return }
        }
        val ins = inserted ?: return
        val version = if (tapped == ins.showing && tapped != Version.BASIC) Version.BASIC else tapped
        val current = currentSpan(ins) ?: return
        // An edit of their own is what Grammar and Pro work from next; the versions made from the
        // old text no longer apply.
        if (current !in ins.versions.values) {
            ins.source = current
            ins.versions.keys.removeAll { it != Version.ORIGINAL && it != Version.BASIC }
            if (ins.typed) { ins.versions[Version.ORIGINAL] = current; ins.versions[Version.BASIC] = current }
        }
        if (version.isTranslation) {
            // Grammar or Pro, if that's what they are looking at; the basic cleanup otherwise.
            val of = when {
                current == ins.source -> Version.BASIC
                ins.showing.isTranslation -> ins.translated
                ins.showing == Version.GRAMMAR || ins.showing == Version.PRO -> ins.showing
                else -> Version.BASIC
            }
            if (of != ins.translated) { ins.versions.keys.removeAll { it.isTranslation }; ins.translated = of }
        }
        versionJob?.cancel()
        making = null
        val ready = ins.versions[version]
        if (ready != null) {
            replaceSpan(ins, ready, version)
            return
        }
        val style = version.style ?: return
        making = version
        showSwapAction()
        val source = if (version.isTranslation) ins.versions[ins.translated] ?: ins.source else ins.source
        if (style.byRule) {
            making = null
            val made = PigLatin.of(source)
            ins.versions[version] = made
            replaceSpan(ins, made, version)
            return
        }
        versionJob = scope.launch {
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                val answer = refiners.current().refine(source, dictionary.words(), style)
                // What the user's words are misheard as can be a good word in another language.
                val made = if (version.isTranslation) answer else dictionary.applyTo(answer)
                android.util.Log.i("LarkIme", "${prefs.engine} $style took ${android.os.SystemClock.elapsedRealtime() - started} ms " +
                    "(${source.length} → ${made.length} chars)")
                if (inserted !== ins) return@launch
                ins.versions[version] = made
                making = null
                // Typed on in the meantime: replacing the text now would lose that.
                if (currentSpan(ins) != current) { flashStatus(tr("The text changed. Tap {0} again.", version.label)); return@launch }
                replaceSpan(ins, made, version)
                refiners.takeNote()?.let { flashStatus(it) }
            } catch (e: CancellationException) {
                if (!isActive) throw e
                versionFailed(ins, tr("That took too long. Try again."))
            } catch (e: RefineException) {
                versionFailed(ins, e.message ?: tr("Couldn't make that version."))
            } catch (e: Throwable) {
                android.util.Log.e("LarkIme", "$style failed", e)
                versionFailed(ins, tr("Couldn't make that version ({0}).", e.javaClass.simpleName))
            }
        }
    }

    /** The last insert is no longer swappable (new dictation, field emptied or left). */
    private fun forgetInsert() {
        inserted = null
        versionJob?.cancel()
        making = null
        showingDialects = false
    }

    private fun versionFailed(ins: Inserted, message: String) {
        making = null
        if (inserted !== ins) return
        flashStatus(message)
    }

    /** Shows [message] in place of the buttons for a moment, then brings them back. */
    private fun flashStatus(message: String) {
        val ins = inserted
        hideActions()
        setStatus(message)
        noticeUntil = android.os.SystemClock.uptimeMillis() + NOTICE_MS
        handler.postDelayed({ if (inserted === ins && state == State.IDLE && !actionIsSwap && !spelling) showSwapAction() }, NOTICE_MS)
    }

    /** The dictated text as it is in the field now (without Lark's leading space), or null if it can't be found. */
    private fun currentSpan(ins: Inserted): String? {
        val full = fieldText()
        if (ins.field != activeField || full == null || !DictatedSpan.plausible(full, ins.before, ins.after)) {
            flashStatus(tr("Couldn't find that text in this field."))
            return null
        }
        val (start, end) = DictatedSpan.locate(full, ins.before, ins.after)
        return full.substring(start, end).removePrefix(ins.space)
    }

    /** Puts [text] where the dictated text is now, however it was edited (see DictatedSpan). */
    private fun replaceSpan(ins: Inserted, text: String, version: Version) {
        val ic = currentInputConnection ?: return
        val full = fieldText()
        if (ins.field != activeField || full == null || !DictatedSpan.plausible(full, ins.before, ins.after)) {
            flashStatus(tr("Couldn't find that text in this field."))
            return
        }
        val (start, end) = DictatedSpan.locate(full, ins.before, ins.after)
        ic.beginBatchEdit()
        ic.setSelection(start, end)
        ic.commitText(ins.space + text, 1)
        ic.endBatchEdit()
        ins.before = full.substring(0, start)
        ins.after = full.substring(end)
        ins.showing = version
        typing = false
        showSwapAction()
    }

    // ---- Views ------------------------------------------------------------------

    private fun buildStrip(): View {
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(if (low) 0 else 2), dp(4), dp(if (low) 2 else 8))
            clipToPadding = false
        }

        // Settings, always one tap away.
        strip.addView(iconButton(R.drawable.ic_settings, tr("LarkBoard settings")) {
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

        lens = CursorLens(this, palette).apply { visibility = View.GONE }
        strip.addView(lens, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(4); marginEnd = dp(6) })

        // After a dictation: Original / Grammar / Pro, in place of the status text.
        versionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        fun versionChip(version: Version, description: String) = chip(primary = false).apply {
            visibility = View.VISIBLE
            maxWidth = Int.MAX_VALUE
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { haptic(it); pickVersion(version) }
            contentDescription = description
        }.also { versionChips[version] = it }
        for ((version, description) in listOf(
            Version.ORIGINAL to tr("Original: exactly what you said"),
            Version.GRAMMAR to tr("Grammar: fix grammar mistakes"),
            Version.PRO to tr("Pro: reword to sound friendly and professional"),
        )) versionBar.addView(versionChip(version, description).apply {
            setPadding(dp(6), 0, dp(6), 0)
            // With large text set on the phone, smaller rather than cut off.
            setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, TypedValue.COMPLEX_UNIT_SP)
        }, LinearLayout.LayoutParams(0, dp(36), version.label.length + 3f).apply { marginStart = dp(4) }) // room by the word's length
        // "⋯" opens the translations and dialects.
        moreChip = chip(primary = false).apply {
            visibility = View.VISIBLE
            text = "⋯"
            setPadding(0, 0, 0, 0)
            contentDescription = tr("More: translations and fun styles")
            setOnClickListener { haptic(it); showingDialects = true; showSwapAction() }
        }
        versionBar.addView(moreChip, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(4) })
        strip.addView(versionBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2) })

        // The translations and dialects, scrolling sideways when they don't fit; "‹" goes back.
        val dialectRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dialectRow.addView(chip(primary = false).apply {
            visibility = View.VISIBLE
            text = "‹"
            setPadding(0, 0, 0, 0)
            contentDescription = tr("Back to Original, Grammar and Pro")
            setOnClickListener { haptic(it); showingDialects = false; showSwapAction() }
        }, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(4) })
        for (version in (Style.translations + Style.dialects).map { Version.of(it) }) {
            dialectRow.addView(
                versionChip(version, if (version.isTranslation) tr("Translate into {0}", version.label) else tr("{0}: reword it in that voice, for fun", version.label)),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)).apply { marginStart = dp(4) },
            )
        }
        dialectBar = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            visibility = View.GONE
            addView(dialectRow)
        }
        strip.addView(dialectBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2) })

        // After a swiped word: that word and the others it could have been.
        choiceBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        strip.addView(choiceBar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2) })

        // Searching for an emoji: what's typed, and what fits.
        emojiBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        emojiScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            visibility = View.GONE
            addView(emojiBar)
        }
        strip.addView(emojiScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(2) })

        actionButton = chip(primary = true)
        strip.addView(actionButton, chipParams())
        secondaryButton = chip(primary = false)
        strip.addView(secondaryButton, chipParams())

        micButton = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = tr("Dictate")
            elevation = dp(2).toFloat()
            setOnClickListener { haptic(this); onMicTapped() }
            isFocusable = false
            // Test builds only: long-press runs a sample transcript, to test engines without speaking.
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                setOnLongClickListener {
                    if (state == State.IDLE && !passwordField && !spelling) {
                        typing = false
                        // Starts over like a real dictation: the last insert's buttons go.
                        hideActions()
                        pendingInsert = null
                        forgetInsert()
                        playSample()
                    }
                    true
                }
            }
        }
        strip.addView(micButton, LinearLayout.LayoutParams(dp(if (low) 44 else 52), dp(if (low) 44 else 52)).apply { marginStart = dp(4) })
        updateMic()
        return strip
    }

    /** Test builds only: shows the sample arriving word by word, as a real dictation does, then cleans it up. */
    private fun playSample() {
        val field = activeField
        val words = SAMPLE_TRANSCRIPT.split(" ")
        state = State.LISTENING
        updateMic()
        scope.launch {
            for (i in words.indices) {
                kotlinx.coroutines.delay(if (words[i] == "um" || words[i] == "uh") 320 else 170)
                if (state != State.LISTENING) return@launch
                setStatus(words.take(i + 1).joinToString(" "), italic = true)
                showLevel(0.3f + 0.6f * ((i * 7) % 5) / 5f)
            }
            kotlinx.coroutines.delay(500)
            if (state == State.LISTENING) onTranscript(SAMPLE_TRANSCRIPT, field)
        }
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
        passwordField -> tr("Password field: voice is off.")
        !prefs.refineEnabled -> tr("Tap the mic and speak. (AI cleanup is off.)")
        prefs.engine == Engine.CLAUDE && prefs.apiKey.isBlank() -> tr("Add your API key in LarkBoard settings to use Claude.")
        prefs.engine == Engine.OLLAMA && prefs.ollamaModel.isBlank() -> tr("Set up your Ollama server in LarkBoard settings.")
        prefs.engine == Engine.OPENAI && prefs.openaiModel.isBlank() -> tr("Set up your server in LarkBoard settings.")
        else -> tr("Tap the mic and speak.")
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
        swiped = null
        suggestJob?.cancel()
        suggestedFor = null
        actionIsAddWord = false
        actionIsSwap = false
        hideVersionBar()
        actionButton.text = label
        actionButton.visibility = View.VISIBLE
        actionButton.setOnClickListener { haptic(it); onClick() }
        actionButton.isFocusable = false
    }

    private fun hideActions() {
        actionIsAddWord = false
        actionIsSwap = false
        if (!::actionButton.isInitialized) return
        actionButton.visibility = View.GONE
        secondaryButton.visibility = View.GONE
        hideVersionBar()
    }

    private fun hideVersionBar() {
        if (!::versionBar.isInitialized) return
        versionBar.visibility = View.GONE
        dialectBar.visibility = View.GONE
        choiceBar.visibility = View.GONE
        emojiScroll.visibility = View.GONE
        statusScroll.visibility = View.VISIBLE
    }

    // ---- Personal dictionary ----------------------------------------------------

    private fun startWordEdit(heard: String) {
        wordEdit = WordEdit(heard, StringBuilder(heard))
        showAction(tr("Save")) { saveWordEdit() }
        secondaryButton.text = tr("Cancel")
        secondaryButton.visibility = View.VISIBLE
        secondaryButton.setOnClickListener { haptic(it); cancelWordEdit() }
        secondaryButton.isFocusable = false
        refreshWordEdit()
        renderKeys()
    }

    private fun refreshWordEdit() {
        val edit = wordEdit ?: return
        setStatus(tr("Spell it your way: {0}▏", edit.text))
    }

    private fun cancelWordEdit() {
        wordEdit = null
        renderKeys()
        hideActions()
        setStatus(idleHint())
        showSwapAction()
    }

    private fun saveWordEdit() {
        val edit = wordEdit ?: return
        val word = edit.text.toString().trim()
        wordEdit = null
        renderKeys()
        hideActions()
        if (word.isEmpty()) { setStatus(idleHint()); return }
        dictionary.add(word, edit.heard)
        glideOwnWords = null
        prepareGlide()
        // Fix the selected word in the field too, if it's still selected.
        val ic = currentInputConnection
        val selected = ic?.getSelectedText(0)?.toString()
        if (ic != null && word != edit.heard && selected != null && selected.trim() == edit.heard) {
            ic.commitText(selected.replace(edit.heard, word), 1)
        }
        setStatus(
            if (word.equals(edit.heard, ignoreCase = false)) tr("Added “{0}” to your dictionary.", word)
            else tr("Added “{0}” to your dictionary. “{1}” will become “{2}”.", word, edit.heard, word),
        )
        showSwapAction()
    }

    /** Pulses the stop button with the voice level, so it's clear Lark is still hearing you. */
    private fun showLevel(value: Float) {
        if (state != State.LISTENING || !::micButton.isInitialized) return
        level = maxOf(value, level * 0.6f) // rise fast, fall gently
        val scale = 1f + 0.18f * level
        micButton.animate().scaleX(scale).scaleY(scale).setDuration(90).start()
    }

    /**
     * Keeps the screen on while dictating: nobody touches the phone while talking, and when the
     * screen goes off the keyboard closes and the dictation ends mid-sentence. It lets go after
     * [QUIET_MS] without a new word, so a forgotten mic doesn't keep the phone awake, and when the
     * text is in; Android's own timeout starts over from then.
     */
    private fun stayAwake() {
        handler.removeCallbacks(letSleep)
        micButton.keepScreenOn = state != State.IDLE
        if (state == State.LISTENING) handler.postDelayed(letSleep, QUIET_MS)
    }

    private val letSleep = Runnable { if (::micButton.isInitialized) micButton.keepScreenOn = false }

    private fun updateMic() {
        if (!::micButton.isInitialized) return
        stayAwake()
        if (state != State.LISTENING) {
            level = 0f
            micButton.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }
        val (icon, bg, fg, description) = when (state) {
            State.IDLE ->
                if (passwordField) Quad(R.drawable.ic_mic, palette.keySpecial, palette.textDim, tr("Voice is off in password fields"))
                else Quad(R.drawable.ic_mic, palette.accent, palette.onAccent, tr("Dictate"))
            State.LISTENING -> Quad(R.drawable.ic_stop, palette.recording, Color.WHITE, tr("Stop and insert"))
            State.REFINING -> Quad(R.drawable.ic_close, palette.keySpecial, palette.text, tr("Cancel cleanup"))
        }
        micButton.setImageResource(icon)
        micButton.imageTintList = android.content.res.ColorStateList.valueOf(fg)
        micButton.background = pressable(bg, dp(26).toFloat())
        micButton.contentDescription = description
        micButton.alpha = if (state == State.IDLE && passwordField) 0.5f else 1f
    }

    private data class Quad(val icon: Int, val bg: Int, val fg: Int, val description: String)

    /** The number pad for the current field, or null for an ordinary one. */
    private fun padHere(): Pad? {
        val type = currentInputEditorInfo?.inputType ?: return null
        if (spelling) return null
        return when (type and android.text.InputType.TYPE_MASK_CLASS) {
            android.text.InputType.TYPE_CLASS_NUMBER ->
                if (type and android.text.InputType.TYPE_MASK_VARIATION == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD) Pad.PIN else Pad.NUMBER
            android.text.InputType.TYPE_CLASS_PHONE -> Pad.PHONE
            android.text.InputType.TYPE_CLASS_DATETIME -> Pad.DATE
            else -> null
        }
    }

    /** As many rows as the letters have, so switching doesn't move the app about. */
    private fun padRows(pad: Pad): List<KeyboardView.Row> {
        fun digit(n: Int) = KeyboardView.Key(
            label = "$n", big = true, background = palette.key, foreground = palette.text,
            sub = if (pad == Pad.PHONE) PHONE_LETTERS[n] else null,
            alternates = if (pad == Pad.PHONE && n == 0) listOf("+") else emptyList(), onAlternate = ::commit,
        ) { commit("$n") }
        fun sign(s: String, weight: Float, held: String? = null) = KeyboardView.Key(
            label = s, weight = weight, background = palette.keySpecial, foreground = palette.text,
            alternates = listOfNotNull(held), onAlternate = ::commit, hint = held,
        ) { commit(s) }
        val delete = KeyboardView.Key(icon = R.drawable.ic_backspace, description = tr("Delete"),
            background = palette.keySpecial, foreground = palette.text, repeats = true, onPress = ::backspace)
        val letters = KeyboardView.Key(label = "ABC", small = true, description = tr("Letters"),
            background = palette.keySpecial, foreground = palette.text) { padOff = true; padAsked = false; symbols = false; renderKeys() }
        val enter = enterKey().let { k -> KeyboardView.Key(k.label, k.icon, 1f, k.background, k.foreground, k.small, k.description, onPress = k.onPress) }
        fun row(from: Int, vararg side: KeyboardView.Key) = KeyboardView.Row((from..from + 2).map { digit(it) } + side, compact = true)
        if (pad == Pad.PIN) return listOf(row(1), row(4), row(7), KeyboardView.Row(listOf(delete, digit(0), enter), compact = true))
        val space = KeyboardView.Key(label = tr("space"), small = true, description = tr("Space"),
            background = palette.keySpecial, foreground = palette.textDim) { commit(" ") }
        return when (pad) {
            Pad.PHONE -> listOf(row(1, delete), row(4, sign("+", 0.5f), sign("-", 0.5f)), row(7, sign("*", 0.5f), sign("#", 0.5f)),
                KeyboardView.Row(listOf(letters, digit(0), space, enter), compact = true))
            Pad.ASKED -> listOf(row(1, delete), row(4, sign("+", 0.5f, "*"), sign("-", 0.5f, "/")), row(7, sign(",", 0.5f, "$"), sign(".", 0.5f, "=")),
                KeyboardView.Row(listOf(letters, digit(0), KeyboardView.Key(label = tr("space"), small = true, description = tr("Space; hold and slide to move the cursor"),
                    background = palette.keySpecial, foreground = palette.textDim, slider = cursorSlider) { space() }, enter), compact = true))
            Pad.DATE -> listOf(row(1, delete), row(4, sign("/", 0.5f), sign("-", 0.5f)), row(7, sign(":", 0.5f), sign(".", 0.5f)),
                KeyboardView.Row(listOf(letters, digit(0), space, enter), compact = true))
            else -> listOf(row(1, delete), row(4, sign("-", 1f)), row(7, sign(",", 1f)),
                KeyboardView.Row(listOf(letters, digit(0), sign(".", 1f), enter), compact = true))
        }
    }

    /** Lays out the keys for the current mode (letters, symbols or a number pad, shift, enter action). Only redraws. */
    private fun renderKeys() {
        if (!::keyboard.isInitialized) return
        val pad = if (padAsked) Pad.ASKED else padHere()?.takeIf { !padOff }
        if (pad != null) {
            keyboard.setRows(padRows(pad))
            updateGlide()
            return
        }
        val rows = mutableListOf<KeyboardView.Row>()
        val showTools = symbols && tools && toolsOn
        val letters = if (!symbols) LETTER_ROWS else if (moreSymbols) MORE_SYMBOL_ROWS else SYMBOL_ROWS
        // Shift and delete fill what the top row leaves beside the last one, so that letters are as wide in every row.
        val side = (letters[0].size - letters[2].size) / 2f
        if (showTools) rows += toolRows()
        else letters.forEachIndexed { i, chars ->
            val keys = mutableListOf<KeyboardView.Key>()
            if (i == 2 && !symbols) keys += KeyboardView.Key(
                icon = shiftIcon(), weight = side, description = "Shift",
                background = if (shift != Shift.OFF) palette.accentContainer else palette.keySpecial,
                foreground = palette.text, onPress = ::onShift,
            )
            if (i == 2 && symbols) keys += KeyboardView.Key(
                label = if (moreSymbols) "?123" else "=\\<", weight = side, small = true,
                description = if (moreSymbols) tr("First symbols page") else tr("More symbols"),
                background = palette.keySpecial, foreground = palette.text,
            ) { moreSymbols = !moreSymbols; renderKeys() }
            chars.forEach { ch -> keys += charKey(if (shift != Shift.OFF && !symbols) ch.uppercase() else ch) }
            if (i == 2) keys += KeyboardView.Key(
                icon = R.drawable.ic_backspace, weight = side, description = tr("Delete"),
                background = palette.keySpecial, foreground = palette.text, repeats = true, onPress = ::backspace,
            )
            rows += when {
                // The home row is inset half a key at each end, like a real keyboard; touches there still hit A and L.
                i == 1 && !symbols && chars.size < 10 -> KeyboardView.Row(keys, indentStart = 0.5f, indentEnd = 0.5f, left = 5)
                else -> KeyboardView.Row(keys, left = 5)
            }
        }
        fun spaceKey(weight: Float) = KeyboardView.Key(
            label = when (held) {
                0 -> if (weight < 2) "" else "LarkBoard"
                KeyEvent.META_CTRL_ON -> "Ctrl + …"
                KeyEvent.META_ALT_ON -> "Alt + …"
                else -> "Ctrl + Alt + …"
            },
            weight = weight, small = true, description = tr("Space; hold and slide to move the cursor"),
            background = if (held != 0) palette.accentContainer else palette.key, foreground = if (held != 0) palette.text else palette.textDim,
            slider = cursorSlider,
        ) { if (held != 0) sendKey(KeyEvent.KEYCODE_SPACE) else { space(); typedKey() } }
        val start = mutableListOf(
            KeyboardView.Key(label = if (symbols) "ABC" else "?123", weight = 1.5f, small = true,
                description = if (symbols) tr("Letters; hold for the number pad") else tr("Symbols; hold for the number pad"),
                background = palette.keySpecial, foreground = palette.text, onHold = ::askPad) {
                // In a number field, back to its pad.
                if (held != 0) { held = 0; tools = true; symbols = true } // changed their mind about Ctrl
                else if (padHere() != null) padOff = false
                else { symbols = !symbols; moreSymbols = false; tools = false }
                renderKeys()
            },
        )
        val emoji = !spelling && !passwordField && held == 0
        if (emoji) start += KeyboardView.Key(icon = R.drawable.ic_emoji, description = "Emoji",
            background = palette.keySpecial, foreground = palette.text) { openEmoji() }
        start += if (symbols && toolsOn) KeyboardView.Key(label = ">_", small = true, description = tr("Terminal keys"),
            background = if (showTools) palette.accentContainer else palette.keySpecial, foreground = palette.text) { tools = !tools; renderKeys() }
        else KeyboardView.Key(icon = R.drawable.ic_globe, description = tr("Switch keyboard; hold to choose one"),
            background = palette.keySpecial, foreground = palette.text, onHold = ::chooseKeyboard) { switchKeyboard() }
        start += charKey(if (showTools) "/" else ",")
        val end = listOf(charKey(if (showTools) "-" else "."), enterKey())
        rows += if (split) KeyboardView.Row(start + spaceKey(if (emoji) 1.5f else 2.5f) + spaceKey(2.5f) + end, left = start.size + 1)
        else KeyboardView.Row(start + spaceKey(if (emoji) 3f else 4f) + end)
        keyboard.setRows(rows)
        updateGlide()
    }

    /** Holding ?123: the field's own number pad if it has one, else a general one. */
    private fun askPad() {
        held = 0
        symbols = false; moreSymbols = false; tools = false
        if (padHere() != null) padOff = false else padAsked = true
        renderKeys()
    }

    /** Terminal keys: real key presses, which terminals and editors understand, and shell shortcuts. */
    private fun toolRows(): List<KeyboardView.Row> {
        fun press(label: String, code: Int, description: String = label, repeats: Boolean = false) = KeyboardView.Key(
            label = label, small = label.length > 1, description = description, repeats = repeats,
            background = palette.keySpecial, foreground = palette.text,
        ) { sendKey(code) }
        fun hold(label: String, meta: Int) = KeyboardView.Key(
            label = label, small = true, background = if (held and meta != 0) palette.accentContainer else palette.keySpecial, foreground = palette.text,
        ) {
            // On to the letters, for the key that goes with it; afterwards back here (sendKey).
            held = held xor meta
            if (held != 0) symbols = false
            renderKeys()
        }
        fun text(s: String) = KeyboardView.Key(label = s, small = s.length > 2, background = palette.key, foreground = palette.text) {
            if (held != 0 && s.length == 1) sendChar(s[0]) else { commit(s); tapped.clear() }
        }
        return listOf(
            KeyboardView.Row(listOf(press("Esc", KeyEvent.KEYCODE_ESCAPE, tr("Escape")), press("Tab", KeyEvent.KEYCODE_TAB),
                hold("Ctrl", KeyEvent.META_CTRL_ON), hold("Alt", KeyEvent.META_ALT_ON),
                press("Home", KeyEvent.KEYCODE_MOVE_HOME), press("↑", KeyEvent.KEYCODE_DPAD_UP, tr("Up"), repeats = true),
                press("End", KeyEvent.KEYCODE_MOVE_END), press("PgUp", KeyEvent.KEYCODE_PAGE_UP, tr("Page up"), repeats = true))),
            KeyboardView.Row(listOf(text("~"), text("|"), text("$"), text("_"),
                press("←", KeyEvent.KEYCODE_DPAD_LEFT, tr("Left"), repeats = true), press("↓", KeyEvent.KEYCODE_DPAD_DOWN, tr("Down"), repeats = true),
                press("→", KeyEvent.KEYCODE_DPAD_RIGHT, tr("Right"), repeats = true), press("PgDn", KeyEvent.KEYCODE_PAGE_DOWN, tr("Page down"), repeats = true))),
            KeyboardView.Row(listOf(
                KeyboardView.Key(label = "?123", weight = 1.5f, small = true, description = tr("Symbols"),
                    background = palette.keySpecial, foreground = palette.text) { tools = false; renderKeys() },
                text("&&"), text("||"), text(">>"), text("./"), text("../"), text("--"),
                KeyboardView.Key(icon = R.drawable.ic_backspace, weight = 1.5f, description = tr("Delete"),
                    background = palette.keySpecial, foreground = palette.text, repeats = true, onPress = ::backspace))),
        )
    }

    /** Presses a key as a real keyboard would, with Ctrl or Alt if they're held, and lets go of those. */
    private fun sendKey(code: Int, extraMeta: Int = 0) {
        endSwiped()
        tapped.clear()
        lastSpace = 0
        val now = android.os.SystemClock.uptimeMillis()
        var meta = held or extraMeta
        if (meta and KeyEvent.META_CTRL_ON != 0) meta = meta or KeyEvent.META_CTRL_LEFT_ON
        if (meta and KeyEvent.META_ALT_ON != 0) meta = meta or KeyEvent.META_ALT_LEFT_ON
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        currentInputConnection?.let { ic ->
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                ic.sendKeyEvent(KeyEvent(now, now, action, code, 0, meta, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags))
            }
        }
        if (held != 0) { held = 0; symbols = true; tools = true; renderKeys() }
    }

    /** Ctrl or Alt with [c], as in Ctrl+C. */
    private fun sendChar(c: Char) {
        val down = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(charArrayOf(c.lowercaseChar()))
            ?.lastOrNull { it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode) }
        val shifted = if (c.isLetter() && shift != Shift.OFF && !autoShift) KeyEvent.META_SHIFT_ON else 0
        if (down != null) sendKey(down.keyCode, down.metaState or shifted) else { held = 0; commit(c.toString()); renderKeys() }
    }

    private enum class Shift { OFF, ONCE, LOCKED }
    private var shift = Shift.OFF
    private var lastShiftTap = 0L
    /** Shift is on by itself, for the start of a sentence. */
    private var autoShift = false
    /** The user turned that off here: leave it until they type something. */
    private var autoShiftOff = false
    private var autoShiftTap = 0L

    /**
     * Turns Shift on where the field wants a capital (sentence starts, usually) and off again when
     * the cursor leaves. The app decides: fields like web addresses don't ask for capitals.
     */
    private fun updateAutoShift() {
        if (shift == Shift.LOCKED || (shift == Shift.ONCE && !autoShift)) return // the user's own choice
        val wanted = !autoShiftOff && !spelling && !passwordField &&
            currentInputConnection?.let(::wantsCapital) == true
        if (wanted == autoShift) return
        autoShift = wanted
        shift = if (wanted) Shift.ONCE else Shift.OFF
        renderKeys()
    }

    /** Whether the app's field wants a capital at the cursor. Android's own rule doesn't know that "¿" and "¡" open a sentence. */
    private fun wantsCapital(ic: android.view.inputmethod.InputConnection): Boolean {
        if (ic.getCursorCapsMode(currentInputEditorInfo?.inputType ?: 0) != 0) return true
        if (!capitalizesHere()) return false
        val before = ic.getTextBeforeCursor(CONTEXT_CHARS, 0) ?: return false
        return before.lastOrNull()?.let { it in "¿¡" } == true && startsSentence(before.toString())
    }

    /** Tap: capitalize the next letter. Double-tap: caps lock. Tap again: off. */
    private fun onShift() {
        val now = android.os.SystemClock.uptimeMillis()
        if (autoShift) {
            // Shift was on by itself: the first tap turns it off, a quick second one locks it.
            autoShift = false
            autoShiftOff = true
            shift = Shift.OFF
            lastShiftTap = now
            autoShiftTap = now
            renderKeys()
            return
        }
        if (shift == Shift.OFF && now - autoShiftTap < 350) {
            autoShiftTap = 0
            shift = Shift.LOCKED
            renderKeys()
            return
        }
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

    private fun enterKey(): KeyboardView.Key {
        val action = (currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noEnterAction = ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val actionKey = !noEnterAction && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        val bg = if (actionKey || spelling) palette.accent else palette.keySpecial
        val fg = if (actionKey || spelling) palette.onAccent else palette.text
        fun icon(res: Int, description: String) =
            KeyboardView.Key(icon = res, weight = 1.5f, description = description, background = bg, foreground = fg) { enter() }
        fun text(label: String) =
            KeyboardView.Key(label = label, weight = 1.5f, small = true, background = bg, foreground = fg) { enter() }
        return when {
            !actionKey -> icon(R.drawable.ic_return, tr("Enter"))
            action == EditorInfo.IME_ACTION_SEND -> icon(R.drawable.ic_send, tr("Send"))
            action == EditorInfo.IME_ACTION_SEARCH -> icon(R.drawable.ic_search, tr("Search"))
            action == EditorInfo.IME_ACTION_DONE -> icon(R.drawable.ic_check, tr("Done"))
            action == EditorInfo.IME_ACTION_GO -> text(tr("Go"))
            action == EditorInfo.IME_ACTION_NEXT -> text(tr("Next"))
            else -> icon(R.drawable.ic_return, tr("Enter"))
        }
    }

    private fun charKey(label: String): KeyboardView.Key {
        val letter = label.singleOrNull()?.lowercaseChar()?.let { GlideLexicon.letter(it) }
        val capital = letter != null && label != label.lowercase()
        val more = alternates(label.lowercase()).map { it.toString() }
            .mapNotNull { if (!capital) it else it.uppercase().takeIf { up -> up.length == 1 } }
        return KeyboardView.Key(
            label = label, background = palette.key, foreground = palette.text, letter = letter,
            alternates = more, hint = if (letter != null && letter <= 'z') more.firstOrNull() else null, // no room beside Å or É
            onAlternate = ::typeChar,
        ) { typeChar(label) }
    }

    private fun typeChar(label: String) {
        if (held != 0) { sendChar(label[0]); return }
        // A letter typed after a swiped word starts the next word.
        val c = label[0]
        if (c.isLetterOrDigit() && spacesWords() && swiped?.tail == "" && swipedStillThere()) commit(" ")
        if (label in ENDS_WORD) typeAfterWord(label)
        else {
            commit(label)
            if (c.isLetterOrDigit() || c == '\'') tapped.append(c) else tapped.clear()
        }
        shiftUsed()
        typedKey()
    }

    // ---- Suggestions ------------------------------------------------------------

    /** Something was typed by hand: the strip follows along. */
    private fun typedKey() {
        typing = true
        refreshSuggestions()
    }

    private fun suggesting() = typing && !cursorSlider.active && suggestions && suggester != null && state == State.IDLE && !spelling &&
        pendingInsert == null && ::choiceBar.isInitialized && correctsHere()

    /** Works out, off the main thread, which words fit at the cursor, and shows them. */
    private fun refreshSuggestions() {
        if (!suggesting()) return
        val word = swiped
        if (word != null && !word.settled) return // its other choices are showing
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString().orEmpty()
        if (before.isEmpty() && fieldIsEmpty()) {
            typing = false
            suggestJob?.cancel()
            suggestedFor = null
            hideActions()
            setStatus(idleHint())
            return
        }
        val key = "$before|$shift|${word != null}"
        if (key == suggestedFor && choiceBar.visibility == View.VISIBLE) return
        suggestedFor = key
        suggestJob?.cancel()
        val typed = if (word != null) "" else before.takeLastWhile { it.isLetter() || it == '\'' }.trimStart('\'')
        val ahead = before.removeSuffix(typed)
        // Not inside a word, nor in an address, a hashtag or the like.
        val none = ic.getTextAfterCursor(1, 0)?.firstOrNull()?.isLetterOrDigit() == true ||
            typed.isNotEmpty() && ahead.lastOrNull()?.let { it.isDigit() || it in "@#/\\._-" } == true
        val correct = correcting && typed == tapped.toString() && typed.lowercase() !in leaveAlone
        val finder = suggester ?: return
        val own = ownWords
        val capitals = shift
        val count = if (wide) 5 else 3
        suggestJob = scope.launch {
            val found = if (none) emptyList() else withContext(Dispatchers.Default) {
                finder.suggest(typed, ahead, own, correct, startsSentence(ahead), count).map {
                    if (typed.isNotEmpty()) it
                    else if (capitals == Shift.LOCKED) it.copy(text = it.text.uppercase())
                    else if (capitals == Shift.ONCE) it.copy(text = it.text.replaceFirstChar { c -> c.uppercase() })
                    else it
                }
            }
            if (suggestedFor != key || !suggesting()) return@launch
            showChoiceBar(found.map { s ->
                Choice(if (s.keeps) "“${s.text}”" else s.text, lit = s.replaces, description = if (s.keeps) tr("Keep {0}", s.text) else s.text) { pickSuggestion(s, typed) }
            }, evenly = true)
        }
    }

    /** Puts a suggestion in place of [typed], the start of it at the cursor. The space after it comes with the next word. */
    private fun pickSuggestion(s: Suggester.Suggestion, typed: String) {
        val ic = currentInputConnection ?: return
        if (typed.isNotEmpty() && ic.getTextBeforeCursor(typed.length, 0)?.toString() != typed) { suggestedFor = null; refreshSuggestions(); return }
        ic.beginBatchEdit()
        if (typed.isNotEmpty()) ic.deleteSurroundingText(typed.length, 0)
        else if (needsSpaceBefore(ic)) ic.commitText(" ", 1)
        ic.commitText(s.text, 1)
        ic.endBatchEdit()
        if (s.keeps) leaveAlone += s.text.lowercase()
        tapped.clear()
        lastSpace = 0
        autoShiftOff = false
        swiped = Swiped(s.text, listOf(s.text), typed = typed.ifEmpty { null }, settled = true)
        shiftUsed()
        typedKey()
    }

    private fun startsSentence(ahead: String): Boolean = ahead.trimEnd(' ', '\t', '¿', '¡').let { it.isEmpty() || it.last() in ".!?\n" }

    // ---- Emoji ------------------------------------------------------------------

    private fun openEmoji() {
        emojiSearch = null
        if (keyboard.visibility == View.VISIBLE) emojiPanel.layoutParams = emojiPanel.layoutParams.apply { height = keyboard.height }
        keyboard.visibility = View.GONE
        emojiPanel.visibility = View.VISIBLE
        withEmoji { emojiPanel.show(it) }
    }

    /** Back to the letters, from the emoji or the search for one. */
    private fun closeEmoji() {
        if (!::emojiPanel.isInitialized) return
        val searching = emojiSearch != null
        if (!searching && emojiPanel.visibility != View.VISIBLE) return
        emojiSearch = null
        emojiPanel.closePopup()
        emojiPanel.visibility = View.GONE
        keyboard.visibility = View.VISIBLE
        renderKeys()
        updateAutoShift()
        if (searching) { hideActions(); if (state == State.IDLE) setStatus(idleHint()); if (pendingInsert != null && !passwordField) showPending() else showSwapAction() }
    }

    /** The letters, typing into a search in the strip. */
    private fun searchEmoji() {
        endSwiped()
        tapped.clear()
        emojiSearch = StringBuilder()
        symbols = false
        if (autoShift) { autoShift = false; shift = Shift.OFF }
        emojiPanel.visibility = View.GONE
        keyboard.visibility = View.VISIBLE
        renderKeys()
        refreshEmojiSearch()
    }

    private var emojiFound: List<String> = emptyList()

    private fun refreshEmojiSearch() {
        val query = emojiSearch ?: return
        hideActions()
        statusScroll.visibility = View.GONE
        emojiScroll.visibility = View.VISIBLE
        withEmoji { all ->
            if (emojiSearch !== query) return@withEmoji
            emojiFound = if (query.isBlank()) emojiMemory.recent.take(12) else all.find(query.toString()).map { emojiMemory.toned(it) }
            emojiBar.removeAllViews()
            emojiBar.addView(chip(primary = false).apply {
                visibility = View.VISIBLE
                text = "‹"
                setPadding(0, 0, 0, 0)
                contentDescription = tr("Back to all emoji")
                setOnClickListener { haptic(it); hideActions(); if (state == State.IDLE) setStatus(idleHint()); openEmoji(); showSwapAction() }
            }, LinearLayout.LayoutParams(dp(40), dp(36)).apply { marginStart = dp(4) })
            emojiBar.addView(TextView(this).apply {
                text = if (query.isEmpty()) tr("Type to find an emoji") else if (emojiFound.isEmpty()) tr("{0}▏ Nothing found", query) else "$query▏"
                setTextColor(if (query.isEmpty()) palette.textDim else palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setPadding(dp(8), 0, dp(6), 0)
                maxLines = 1
            })
            for (e in emojiFound) emojiBar.addView(TextView(this).apply {
                text = e
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 25f)
                setTextColor(palette.text)
                background = pressable(Color.TRANSPARENT, dp(10).toFloat())
                isFocusable = false
                setOnClickListener { haptic(it); typeEmoji(e) }
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            emojiScroll.scrollTo(0, 0)
        }
    }

    /** Runs [use] with the emoji, loading them the first time. */
    private fun withEmoji(use: (EmojiList) -> Unit) {
        emojiList?.let { use(it); return }
        scope.launch {
            val loaded = withContext(Dispatchers.Default) { runCatching { EmojiList.load(this@LarkImeService) }.getOrNull() } ?: return@launch
            emojiList = loaded
            use(loaded)
        }
    }

    private fun typeEmoji(emoji: String) {
        val ic = currentInputConnection ?: return
        if (swiped?.tail == "" && spacesWords() && swipedStillThere()) ic.commitText(" ", 1)
        endSwiped()
        tapped.clear()
        lastSpace = 0
        ic.commitText(emoji, 1)
        // An app's private mode asks keyboards to remember nothing.
        if ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0) emojiMemory.used(emoji)
        typedKey()
    }

    // ---- Swipe typing -----------------------------------------------------------

    /** Lets go of everything loaded for the language before. */
    private fun forgetLanguage() {
        language = Lang.pack
        glide = null; autocorrect = null; suggester = null; glideOwnWords = null; emojiList = null
        endSwiped(); tapped.clear(); suggestedFor = null
        forgetInsert()
    }

    /** Loads the words, for swiping, autocorrect and suggestions, in the background the first time; lets go of what's switched off. */
    private fun prepareGlide() {
        val swiping = prefs.glide
        correcting = prefs.autocorrect
        val wanted = swiping || correcting || suggestions
        if (!swiping) glide = null
        if (!wanted) { autocorrect = null; suggester = null }
        updateGlide()
        if (glideOwnWords == null) {
            glideOwnWords = GlideLexicon(dictionary.words().asSequence().map { GlideLexicon.Word(it, OWN_WORD_FREQ) }, Lang.pack?.extraKeys.orEmpty(), Lang.pack?.extrasAreLetters != true)
            ownWords = dictionary.words()
        }
        val needWords = wanted && suggester == null
        if (wordsLoading || !(swiping && glide == null || needWords)) return
        wordsLoading = true
        val loading = Lang.pack
        scope.launch {
            withContext(Dispatchers.Default) {
                runCatching {
                    val words = assets.open(Lang.words).bufferedReader().useLines { GlideLexicon.parse(it).toList() }
                    val decoder = if (swiping) GlideDecoder(GlideLexicon(words.asSequence(), Lang.pack?.extraKeys.orEmpty(), Lang.pack?.extrasAreLetters != true)).also { it.warmUp() } else null
                    if (!needWords) return@runCatching Triple(decoder, null, null)
                    val auto = Autocorrect(words, Lang.pack).also { a -> WARM_UP.forEach { a.fix(it) } }
                    val finder = Suggester(words, NextWords(assets.open(Lang.nextWords).use { it.readBytes() }), auto)
                    WARM_UP.forEach { finder.suggest(it, Lang.pack?.warmUpAfter ?: "I will ", emptyList(), true, false, 3) }
                    Triple(decoder, auto, finder)
                }.onFailure { android.util.Log.e("LarkIme", "The word list didn't load", it) }.getOrNull()
            }?.takeIf { loading === Lang.pack }?.let { (decoder, auto, finder) ->
                if (prefs.glide) glide = decoder ?: glide
                autocorrect = auto ?: autocorrect
                suggester = finder ?: suggester
            }
            wordsLoading = false
            // Changed meanwhile: these were the wrong words.
            if (loading !== Lang.pack) prepareGlide() else updateGlide()
        }
    }

    /** Holding the space bar: slide sideways to move the cursor by characters, up and down by lines. */
    private val cursorSlider = CursorSlider()

    private inner class CursorSlider : KeyboardView.Slider {
        var active = false
            private set
        private var around: CursorSlide? = null
        /** The app was asked for another line: until it says where the cursor went, sideways has nowhere to start from. */
        private var waitUntil = 0L
        private var moved = false

        override fun start(): Boolean {
            val ic = currentInputConnection ?: return false
            if (spelling || held != 0 || state != State.IDLE) return false
            if (!terminal && fieldIsEmpty() && ic.getSelectedText(0).isNullOrEmpty()) return false
            active = true
            waitUntil = 0
            moved = false
            suggestJob?.cancel()
            suggestedFor = null
            hideActions()
            look()
            statusScroll.visibility = if (around == null || passwordField) View.VISIBLE else View.GONE
            lens.visibility = if (around == null || passwordField) View.GONE else View.VISIBLE
            if (lens.visibility == View.GONE) setStatus(tr("Slide to move the cursor"))
            return true
        }

        override fun move(right: Int, down: Int) {
            val ic = currentInputConnection ?: return
            val now = android.os.SystemClock.uptimeMillis()
            moved = true
            if (down != 0) {
                // At the very start or end an arrow key would leave the field for the next one.
                val more = terminal || !(if (down < 0) ic.getTextBeforeCursor(1, 0) else ic.getTextAfterCursor(1, 0)).isNullOrEmpty()
                if (!more) return
                repeat(kotlin.math.abs(down)) { sendDownUpKeyEvents(if (down < 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN) }
                around = null
                waitUntil = now + LINE_MS
                tick()
                return
            }
            if (now < waitUntil) return
            if (around == null) look()
            val text = around
            if (text != null) {
                if (!text.move(right)) return
                ic.setSelection(text.at, text.at)
                show()
            } else {
                val more = terminal || !(if (right < 0) ic.getTextBeforeCursor(1, 0) else ic.getTextAfterCursor(1, 0)).isNullOrEmpty()
                if (!more) return
                repeat(kotlin.math.abs(right)) { sendDownUpKeyEvents(if (right < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT) }
            }
            tick()
        }

        /** The app says the cursor moved. */
        fun arrived() {
            waitUntil = 0
            if (around == null) look()
        }

        override fun end() {
            if (!active) return
            active = false
            around = null
            lens.visibility = View.GONE
            statusScroll.visibility = View.VISIBLE
            // Held but not moved is a slow space: what it does to the word before it still applies.
            if (moved) { tapped.clear(); swiped = null; lastSpace = 0 }
            setStatus(idleHint())
            updateAutoShift()
            if (pendingInsert != null && !passwordField) showPending()
            else if (suggesting()) refreshSuggestions()
            else showSwapAction()
        }

        /** Reads the text on both sides of the cursor; null in apps that don't say where it is, which get arrow keys. */
        private fun look() {
            val ic = currentInputConnection
            around = if (ic == null || terminal) null else {
                val before = ic.getTextBeforeCursor(SLIDE_CHARS, 0)?.toString()
                val after = ic.getTextAfterCursor(SLIDE_CHARS, 0)?.toString()
                if (before == null || after == null || selStart < before.length) null
                else CursorSlide(before + ic.getSelectedText(0)?.toString().orEmpty() + after, selStart - before.length, before.length)
            }
            show()
        }

        private fun show() { around?.let { lens.show(it.before, it.after) } }

        private fun tick() {
            if (Build.VERSION.SDK_INT >= 27) keyboard.performHapticFeedback(android.view.HapticFeedbackConstants.TEXT_HANDLE_MOVE)
        }

        /** Terminals take keys, and hold no text to look at. */
        private val terminal get() = currentInputEditorInfo?.inputType == android.text.InputType.TYPE_NULL
    }

    /** Swiping works on the letters, in ordinary fields; never in passwords or while spelling a dictionary word. */
    private fun updateGlide() {
        if (!::keyboard.isInitialized) return
        keyboard.onGlide = if (glide != null && !symbols && held == 0 && !passwordField && !spelling) ::onGlide else null
    }

    private fun onGlide(xs: FloatArray, ys: FloatArray, layout: GlideLayout) {
        val ic = currentInputConnection ?: return
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        // With the words before to go by, look at more of what it could be, then choose.
        val finder = suggester
        val matches = glide?.decode(xs, ys, layout, if (finder != null) CHOICES * 2 else CHOICES, glideOwnWords).orEmpty().let { all ->
            val ahead = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString().orEmpty()
            (finder?.rank(all, ahead) ?: all).take(CHOICES)
        }
        // Never log the word: only how long finding it took.
        android.util.Log.d("LarkIme", "swipe: ${matches.size} choices in ${(android.os.SystemClock.elapsedRealtimeNanos() - started) / 1000} µs")
        if (matches.isEmpty()) return
        // A word tapped out just before is finished now: fix it as a space would.
        if (tapped.isNotEmpty() && spacesWords() && needsSpaceBefore(ic)) typeAfterWord(" ")
        if (spacesWords() && needsSpaceBefore(ic)) ic.commitText(" ", 1)
        // Capitals: as Shift says, or by itself where a sentence starts.
        val sentenceStart = shift == Shift.OFF && !autoShiftOff && wantsCapital(ic)
        val choices = matches.map { m ->
            when {
                shift == Shift.LOCKED -> m.word.text.uppercase()
                shift == Shift.ONCE || sentenceStart -> m.word.text.replaceFirstChar { it.uppercase() }
                else -> m.word.text
            }
        }.distinct()
        ic.commitText(choices[0], 1)
        tapped.clear()
        lastSpace = 0
        autoShiftOff = false
        shiftUsed()
        swiped = Swiped(choices[0], choices)
        typing = true
        showChoices()
    }

    /** Email addresses have no spaces between words; everywhere else swiped words get them. */
    private fun spacesWords(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: 0
        val variation = type and android.text.InputType.TYPE_MASK_VARIATION
        return type and android.text.InputType.TYPE_MASK_CLASS != android.text.InputType.TYPE_CLASS_TEXT ||
            (variation != android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
                variation != android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
    }

    private fun needsSpaceBefore(ic: android.view.inputmethod.InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(2, 0)
        if (before.isNullOrEmpty()) return false
        val last = before.last()
        if (last.isWhitespace() || last in "([{<“‘#@/\\-_¿¡") return false
        // A straight quote opens when nothing, or a space, comes before it.
        return last !in "\"'" || !(before.length == 1 || before[0].isWhitespace())
    }

    /** Whether the swiped word is still right before the cursor, untouched. */
    private fun swipedStillThere(): Boolean {
        val word = swiped ?: return false
        return currentInputConnection?.getTextBeforeCursor(word.inField.length, 0)?.toString() == word.inField
    }

    private fun showChoices() {
        val word = swiped ?: return
        // While dictating, the strip belongs to the transcript.
        if (state != State.IDLE || !::choiceBar.isInitialized || word.choices.size < 2) return
        suggestJob?.cancel()
        suggestedFor = null
        var room = if (wide) CHOICE_LETTERS * 2 else if (suggestions) CHOICE_LETTERS - 6 else CHOICE_LETTERS
        val fitting = word.choices.filterIndexed { i, choice -> room -= choice.length + 2; room >= 0 || i < 2 }
        showChoiceBar(fitting.map { choice ->
            val chosen = choice == word.text
            // In quotes: what they typed, to keep it.
            Choice(if (choice == word.typed) "“$choice”" else choice, chosen, if (chosen) tr("{0}, typed", choice) else tr("Change to {0}", choice)) { pickChoice(choice) }
        }, evenly = false)
    }

    /** A word in the strip to tap; [lit] for the one that's in the text, or will be. */
    private class Choice(val shown: String, val lit: Boolean, val description: String, val pick: () -> Unit)

    /** Fills the strip with words, [evenly] sized or by their length, and with ✦ if there's text for Grammar, Pro and the styles. */
    private fun showChoiceBar(choices: List<Choice>, evenly: Boolean) {
        actionIsAddWord = false
        actionIsSwap = false
        actionButton.visibility = View.GONE
        secondaryButton.visibility = View.GONE
        hideVersionBar()
        statusScroll.visibility = View.GONE
        choiceBar.visibility = View.VISIBLE
        choiceBar.removeAllViews()
        for (choice in choices) choiceBar.addView(chip(primary = false).apply {
            visibility = View.VISIBLE
            text = choice.shown
            maxWidth = Int.MAX_VALUE
            setPadding(dp(4), 0, dp(4), 0)
            setTextColor(if (choice.lit) palette.onAccentContainer else palette.text)
            background = pressable(if (choice.lit) palette.accentContainer else palette.keySpecial, dp(18).toFloat())
            isSelected = choice.lit
            isFocusable = false
            contentDescription = choice.description
            setOnClickListener { haptic(it); choice.pick() }
        }, LinearLayout.LayoutParams(0, dp(36), if (evenly) 1f else choice.shown.length + 3f).apply { marginStart = dp(4) })
        if (choices.isEmpty()) choiceBar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        if (suggesting() && (inserted?.field == activeField && inserted != null || typedTextHere())) {
            choiceBar.addView(iconButton(R.drawable.ic_sparkle, tr("Clean up this text: Grammar, Pro and styles")) {
                typing = false
                swiped = null
                suggestJob?.cancel()
                suggestedFor = null
                showSwapAction()
            }.apply { background = pressable(palette.keySpecial, dp(18).toFloat()) }, LinearLayout.LayoutParams(dp(38), dp(36)).apply { marginStart = dp(4) })
        }
    }

    /** Puts [choice] in place of the swiped word. */
    private fun pickChoice(choice: String) {
        val word = swiped ?: return
        val ic = currentInputConnection
        if (ic == null || !swipedStillThere()) { endSwiped(); return }
        if (choice != word.text) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(word.inField.length, 0)
            ic.commitText(choice + word.tail, 1)
            if (choice == word.typed) leaveAlone += choice.lowercase()
            swiped = Swiped(choice, word.choices, word.typed, word.tail)
            ic.endBatchEdit()
        }
        showChoices()
    }

    /** The user moved on from the swiped word: the strip goes back to what it showed. */
    private fun endSwiped() {
        if (swiped == null) return
        swiped = null
        if (!::choiceBar.isInitialized || choiceBar.visibility != View.VISIBLE) return
        if (suggesting()) { suggestedFor = null; refreshSuggestions(); return } // the bar stays, for the next words
        hideVersionBar()
        if (state != State.IDLE || spelling) return
        setStatus(idleHint())
        if (pendingInsert != null && !passwordField) showPending() else showSwapAction()
    }

    // ---- Editing ----------------------------------------------------------------

    /** Shift applied to what was just typed: back to small letters, unless the field wants every letter capital. */
    private fun shiftUsed() {
        if (shift != Shift.ONCE) return
        shift = Shift.OFF
        autoShift = false
        renderKeys()
        if ((currentInputEditorInfo?.inputType ?: 0) and android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0) updateAutoShift()
    }

    private var lastSpace = 0L

    /** Space; twice quickly after a word makes it a period and a space. */
    private fun space() {
        val now = android.os.SystemClock.uptimeMillis()
        val twice = now - lastSpace < DOUBLE_SPACE_MS
        lastSpace = 0
        val ic = currentInputConnection
        if (twice && ic != null && !spelling && !passwordField && spacesWords() && padHere() == null) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
            if (before.length == 2 && before[1] == ' ' && (before[0].isLetterOrDigit() || before[0] in ")]\"'”’%")) {
                endSwiped()
                ic.beginBatchEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                ic.endBatchEdit()
                updateAutoShift()
                return
            }
        }
        typeAfterWord(" ")
        lastSpace = now
        // Now rather than when the app reports back, so that a fast next letter is a capital too.
        updateAutoShift()
    }

    /** Types what ends a word (a space or punctuation), fixing the word first if it's a typo. */
    private fun typeAfterWord(end: String) {
        val typed = tapped.toString()
        tapped.clear()
        val ic = currentInputConnection
        val auto = autocorrect
        // "I" is a capital wherever sentences are, autocorrect or not.
        val lonelyI = Lang.pack == null && typed in I_WORDS && capitalizesHere()
        if (ic == null || typed.isEmpty() || !(lonelyI || correcting && auto != null && correctsHere()) || typed.lowercase() in leaveAlone) { commit(end); return }
        // Only when it's exactly the word just tapped, standing on its own.
        val before = ic.getTextBeforeCursor(typed.length + CONTEXT_CHARS, 0)?.toString().orEmpty()
        val ahead = before.removeSuffix(typed)
        if (ahead.length == before.length || ahead.lastOrNull()?.let { it.isLetterOrDigit() || it in "'’@#/\\._-" } == true ||
            ic.getTextAfterCursor(1, 0)?.firstOrNull()?.isLetterOrDigit() == true
        ) { commit(end); return }
        val started = android.os.SystemClock.elapsedRealtimeNanos()
        val fixes = if (lonelyI) listOf(typed.replaceFirstChar { it.uppercase() }) 
            else auto!!.fix(typed, ownWords, startsSentence(ahead), suggester?.likelihood(ahead), ahead)
        // Never log the word: only how long it took.
        android.util.Log.d("LarkIme", "autocorrect: ${fixes.size} in ${(android.os.SystemClock.elapsedRealtimeNanos() - started) / 1000} µs")
        if (fixes.isEmpty()) { commit(end); return }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(typed.length, 0)
        commit(fixes[0] + end)
        ic.endBatchEdit()
        swiped = Swiped(fixes[0], listOf(fixes[0], typed) + fixes.drop(1), typed = typed, tail = end, settled = lonelyI)
        if (!lonelyI) showChoices() // too common to announce; backspace still undoes it
    }

    /** Whether the app wants sentences here to start with capitals. */
    private fun capitalizesHere(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        val caps = android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
        return !passwordField && !spelling && spacesWords() && padHere() == null && type and caps != 0
    }

    /** Ordinary text only: not passwords, addresses, names, or fields that ask for no suggestions. */
    private fun correctsHere(): Boolean {
        val type = currentInputEditorInfo?.inputType ?: return false
        if (passwordField || spelling || type and android.text.InputType.TYPE_MASK_CLASS != android.text.InputType.TYPE_CLASS_TEXT) return false
        if (type and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) return false
        return when (type and android.text.InputType.TYPE_MASK_VARIATION) {
            android.text.InputType.TYPE_TEXT_VARIATION_URI, android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER -> false
            else -> true
        }
    }

    private fun commit(text: String) {
        lastSpace = 0
        autoShiftOff = false
        endSwiped()
        wordEdit?.let { it.text.append(text); refreshWordEdit(); return }
        emojiSearch?.let { it.append(text.lowercase()); refreshEmojiSearch(); return }
        currentInputConnection?.commitText(text, 1)
    }

    private fun backspace() {
        deleteBack()
        if (!spelling) typedKey()
    }

    private fun deleteBack() {
        emojiSearch?.let { if (it.isNotEmpty()) it.deleteCharAt(it.length - 1); refreshEmojiSearch(); return }
        wordEdit?.let { e ->
            if (e.text.isNotEmpty()) e.text.deleteCharAt(e.text.length - 1)
            refreshWordEdit()
            return
        }
        val ic = currentInputConnection ?: return
        // Straight after swiping a word, backspace takes the whole word back; after a correction, undoes it.
        val word = swiped
        if (word != null) {
            val there = swipedStillThere()
            endSwiped()
            if (there) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(word.inField.length, 0)
                // A corrected word: put back what was typed, and don't correct it again.
                word.typed?.let { ic.commitText(it, 1); leaveAlone += it.lowercase(); tapped.clear(); tapped.append(it) }
                ic.endBatchEdit()
                lastSpace = 0
                return
            }
        }
        if (tapped.isNotEmpty()) tapped.deleteCharAt(tapped.length - 1)
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) ic.commitText("", 1)
        else {
            val emoji = lastEmoji(ic.getTextBeforeCursor(40, 0)?.toString().orEmpty())
            if (emoji > 0) ic.deleteSurroundingText(emoji, 0) else ic.deleteSurroundingTextInCodePoints(1, 0)
        }
    }

    /** How many characters the emoji at the end of [text] is made of (a family is eleven), or 0 if it doesn't end in one. */
    private fun lastEmoji(text: String): Int {
        if (text.isEmpty() || !(text.last().isLowSurrogate() || text.last() == '\uFE0F' || text.last() == '\u20E3')) return 0
        val signs = android.icu.text.BreakIterator.getCharacterInstance()
        signs.setText(text)
        val start = signs.preceding(text.length)
        return if (start == android.icu.text.BreakIterator.DONE) 0 else text.length - start
    }

    private fun enter() {
        if (wordEdit != null) { saveWordEdit(); return }
        if (emojiSearch != null) { emojiFound.firstOrNull()?.let(::typeEmoji); return }
        endSwiped()
        tapped.clear()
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

    private fun chooseKeyboard() {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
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
        /** Screens at least this wide get split keys and more suggestions; under this height, shorter keys. In dp. */
        private const val WIDE_DP = 600
        private const val LOW_DP = 480
        /** How much of the text before the cursor suggestions look at: enough for the last two words. */
        private const val CONTEXT_CHARS = 60
        /** Typed text up to this long is cleaned up as a whole; in anything longer, a paragraph at a time. */
        private const val WHOLE_FIELD = 1500
        /** How long a message shows in place of the Original / Grammar / Pro buttons. */
        private const val NOTICE_MS = 3000L
        /** Most text read from a field at once; longer fields can't have their insert swapped. */
        private const val FIELD_CHARS = 50_000
        /** How far each way the space bar's slide can take the cursor in one go, and how long to wait for an app to change lines. */
        private const val SLIDE_CHARS = 5_000
        private const val LINE_MS = 80L
        /** How long a returning field's connection must stay put before held text goes in. */
        private const val SETTLE_MS = 300L
        /** What ends a word, besides space, and so has autocorrect look at it. */
        private val ENDS_WORD = setOf(".", ",", "!", "?", ";", ":", ")")
        private val I_WORDS = setOf("i", "i'm", "i'll", "i've", "i'd")
        private val WARM_UP get() = Lang.pack?.warmUp ?: listOf("tommorow", "definately", "teh", "peoole", "mornimg", "appoinment")
        /** Two spaces this close together end the sentence. */
        private const val DOUBLE_SPACE_MS = 600L
        /** How long the screen stays on for a dictation in which no words are heard. */
        private const val QUIET_MS = 60_000L
        /** How many words a swipe offers: the one typed, and three others. */
        private const val CHOICES = 4
        /** About how many letters of them fit in the strip. */
        private const val CHOICE_LETTERS = 38
        /** Words from the user's dictionary count as this common (0-255, log scale): they added them to use them. */
        private const val OWN_WORD_FREQ = 150

        private val SAMPLE_TRANSCRIPT get() = Lang.pack?.sample ?:
            "um yeah so me and jake aint gonna make it uh the the truck broke down can we do thursday at 3 no 4"

        /** What a phone's keypad has under each digit; under 0 what holding it types, under 1 nothing. */
        private val PHONE_LETTERS = listOf("+", "", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")

        /** What holding a key offers, the one in its corner first. */
        private val ALTERNATES = mapOf(
            "q" to "1", "w" to "2", "e" to "3éèêëēęė", "r" to "4", "t" to "5þ", "y" to "6ýÿ", "u" to "7úùûüū", "i" to "8íìîïīį", "o" to "9óòôöõøōœ", "p" to "0",
            "a" to "@áàâäãåāæ", "s" to "#ßśš", "d" to "\$ð", "f" to "_", "g" to "&ğ", "h" to "-", "j" to "+", "k" to "(", "l" to ")ł",
            "z" to "*žźż", "x" to "\"", "c" to "'çćč", "v" to ":", "b" to ";", "n" to "!ñńň", "m" to "?",
            "." to "?!…:;'\"", "," to "'\";:-–—", "!" to "¡", "?" to "¿", "'" to "’‘", "\"" to "”“„«»", "-" to "–—•·", "+" to "±", "/" to "\\|",
            "$" to "€£¥¢₹₽₩", "%" to "‰", "&" to "§", "*" to "★†‡", "#" to "№", "(" to "[{<", ")" to "]}>", "=" to "≠≈", "<" to "≤«", ">" to "≥»",
            "1" to "¹½⅓¼⅛", "2" to "²⅔", "3" to "³¾", "4" to "⁴", "0" to "°∅ⁿ", "°" to "′″", "•" to "·○●■", "π" to "Ωμ∞∑", "√" to "∛∫",
        )
        private fun alternates(label: String) = Lang.pack?.alternates?.get(label) ?: ALTERNATES[label].orEmpty()

        private val LETTER_ROWS get() = (Lang.pack?.rows ?: LanguagePack.QWERTY).map { row -> row.map { it.toString() } }
        private val SYMBOL_ROWS = listOf(
            "1234567890".map { it.toString() },
            listOf("@", "#", "$", "&", "-", "+", "(", ")", "/", "*"),
            listOf("!", "?", "'", "\"", ":", ";", "%"),
        )
        private val MORE_SYMBOL_ROWS = listOf(
            listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "°"),
            listOf("€", "£", "¥", "¢", "^", "_", "=", "{", "}", "\\"),
            listOf("©", "®", "™", "[", "]", "<", ">"),
        )
    }
}
