package dev.lark.keyboard

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Setup and settings: permissions, enabling the keyboard, and choosing the cleanup engine. */
class SettingsActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var prefs: Prefs
    private lateinit var nano: NanoRefiner
    private lateinit var gemma: GemmaModel
    private lateinit var dictionary: Dictionary
    private lateinit var wordList: LinearLayout

    private lateinit var micStatus: TextView
    private lateinit var imeStatus: TextView
    private lateinit var nanoStatus: TextView
    private lateinit var nanoButton: Button
    private lateinit var gemmaStatus: TextView
    private lateinit var gemmaButton: Button
    private lateinit var claudeSection: LinearLayout
    private var gemmaPoll: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        nano = NanoRefiner()
        gemma = GemmaModel(this)
        dictionary = Dictionary(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(20)
            setPadding(p, p, p, p)
        }

        col.addView(heading("Lark keyboard"))
        col.addView(body("Speak, and Lark turns what you said into clean, well-worded text in the field you're typing in. You review it there before sending."))

        col.addView(heading("1. Microphone"))
        micStatus = body("")
        col.addView(micStatus)
        col.addView(button("Grant microphone access") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
        })

        col.addView(heading("2. Turn on the keyboard"))
        imeStatus = body("")
        col.addView(imeStatus)
        col.addView(button("Open keyboard settings") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        col.addView(button("Switch to Lark") {
            getSystemService(InputMethodManager::class.java).showInputMethodPicker()
        })

        col.addView(heading("3. Cleanup engine"))
        val refineBox = CheckBox(this).apply {
            text = "Clean up dictation with AI (off = insert exactly what you said)"
            isChecked = prefs.refineEnabled
            setOnCheckedChangeListener { _, checked -> prefs.refineEnabled = checked }
        }
        col.addView(refineBox)

        val group = RadioGroup(this)
        Engine.entries.forEach { engine ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                tag = engine
                text = engine.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                isChecked = prefs.engine == engine
            })
        }
        group.setOnCheckedChangeListener { g, checkedId ->
            prefs.engine = g.findViewById<View>(checkedId).tag as Engine
            claudeSection.visibility = if (prefs.engine == Engine.CLAUDE) View.VISIBLE else View.GONE
        }
        col.addView(group)

        // Gemini Nano
        col.addView(subheading("Gemini Nano"))
        col.addView(body("Google's model built into supported phones (Galaxy S25, recent Pixels). Free, private, works offline."))
        nanoStatus = body("Checking…")
        col.addView(nanoStatus)
        nanoButton = button("Download Gemini Nano") { downloadNano() }.apply { visibility = View.GONE }
        col.addView(nanoButton)

        // Gemma
        col.addView(subheading("Gemma"))
        col.addView(body("Google's open Gemma 4 model, run by Lark itself. Free, private, works offline on most recent phones. One-time 2.5 GB download; best on Wi-Fi."))
        gemmaStatus = body("")
        col.addView(gemmaStatus)
        gemmaButton = button("") { onGemmaButton() }
        col.addView(gemmaButton)

        // Claude
        claudeSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        claudeSection.addView(subheading("Claude"))
        claudeSection.addView(body("Highest-quality cleanup, through Anthropic's API. Needs internet and your own API key (a fraction of a cent per message). Get a key at console.anthropic.com; it's stored encrypted on this phone."))
        val keyField = EditText(this).apply {
            hint = "sk-ant-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.apiKey)
        }
        claudeSection.addView(keyField)
        claudeSection.addView(body("Model"))
        val modelField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.model)
        }
        claudeSection.addView(modelField)
        claudeSection.addView(button("Save Claude settings") {
            prefs.apiKey = keyField.text.toString()
            prefs.model = modelField.text.toString()
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        })
        claudeSection.visibility = if (prefs.engine == Engine.CLAUDE) View.VISIBLE else View.GONE
        col.addView(claudeSection)

        col.addView(heading("4. Personal dictionary"))
        col.addView(body("Names and words Lark should spell your way. Quickest way to add one: select a misheard word in any text box, then tap “Add to dictionary” on the keyboard and type the right spelling. Lark remembers the mishearing and fixes it next time."))
        wordList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(wordList)
        val wordRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val wordField = EditText(this).apply {
            hint = "Add a word, e.g. Qwen"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        wordRow.addView(wordField, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        wordRow.addView(button("Add") {
            dictionary.add(wordField.text.toString())
            wordField.setText("")
            refreshWords()
        })
        col.addView(wordRow)

        col.addView(heading("Try it"))
        col.addView(EditText(this).apply {
            hint = "Tap here, then tap the mic on the Lark keyboard"
            minLines = 3
        })

        setContentView(ScrollView(this).apply { addView(col) })
    }

    override fun onResume() {
        super.onResume()
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        micStatus.text = if (micOk) "✓ Granted" else "Not granted yet."
        val enabled = getSystemService(InputMethodManager::class.java).enabledInputMethodList
            .any { it.packageName == packageName }
        imeStatus.text = if (enabled) "✓ Lark is enabled. Pick it with “Switch to Lark”."
        else "Enable Lark in the system keyboard list."
        refreshNano()
        refreshGemma()
        refreshWords()
    }

    private fun refreshWords() {
        wordList.removeAllViews()
        val entries = dictionary.entries()
        if (entries.isEmpty()) {
            wordList.addView(body("No words yet."))
            return
        }
        entries.forEach { e ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            val label = if (e.heardAs.isEmpty()) e.word else "${e.word}  (heard as: ${e.heardAs.joinToString(", ")})"
            row.addView(body(label), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(button("Remove") {
                dictionary.remove(e.word)
                refreshWords()
            })
            wordList.addView(row)
        }
    }

    // Words can be added from the keyboard while this screen is open.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshWords()
    }

    override fun onPause() {
        gemmaPoll?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        scope.cancel()
        nano.close()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onResume()
    }

    // ---- Gemini Nano ------------------------------------------------------------

    private fun refreshNano() {
        scope.launch {
            val status = nano.status()
            nanoStatus.text = when (status) {
                FeatureStatus.AVAILABLE -> "✓ Ready on this phone."
                FeatureStatus.DOWNLOADABLE -> "Supported, but the model needs downloading first."
                FeatureStatus.DOWNLOADING -> "Downloading (handled by Android; this can take a few minutes)…"
                else -> "Not available on this phone. Use Gemma or Claude instead."
            }
            nanoButton.visibility = if (status == FeatureStatus.DOWNLOADABLE) View.VISIBLE else View.GONE
        }
    }

    private fun downloadNano() {
        nanoButton.visibility = View.GONE
        scope.launch {
            try {
                var total = 0L
                nano.download().collect { s ->
                    when (s) {
                        is DownloadStatus.DownloadStarted -> {
                            total = s.bytesToDownload
                            nanoStatus.text = "Downloading Gemini Nano…"
                        }
                        is DownloadStatus.DownloadProgress -> nanoStatus.text =
                            if (total > 0) "Downloading Gemini Nano… ${s.totalBytesDownloaded * 100 / total}%"
                            else "Downloading Gemini Nano… ${s.totalBytesDownloaded / 1_000_000} MB"
                        is DownloadStatus.DownloadCompleted -> nanoStatus.text = "✓ Ready on this phone."
                        is DownloadStatus.DownloadFailed -> {
                            nanoStatus.text = "Download failed: ${s.e.message}"
                            nanoButton.visibility = View.VISIBLE
                        }
                        else -> Unit
                    }
                }
            } catch (e: Exception) {
                nanoStatus.text = "Download failed: ${e.message}"
                nanoButton.visibility = View.VISIBLE
            }
        }
    }

    // ---- Gemma ------------------------------------------------------------------

    private fun refreshGemma() {
        gemmaPoll?.cancel()
        val progress = gemma.progress()
        when {
            progress != null -> {
                val (done, total) = progress
                gemmaStatus.text = "Downloading… ${done / 1_000_000} of ${total / 1_000_000} MB (${done * 100 / total.coerceAtLeast(1)}%)"
                gemmaButton.text = "Cancel download"
                gemmaPoll = scope.launch {
                    delay(1000)
                    if (isActive) refreshGemma()
                }
            }
            gemma.isReady -> {
                gemmaStatus.text = "✓ Downloaded (${gemma.file.length() / 1_000_000} MB)."
                gemmaButton.text = "Delete model"
            }
            else -> {
                gemmaStatus.text = "Not downloaded."
                gemmaButton.text = "Download Gemma (2.5 GB)"
            }
        }
    }

    private fun onGemmaButton() {
        when {
            gemma.progress() != null || gemma.isReady -> gemma.delete()
            else -> gemma.startDownload()
        }
        refreshGemma()
    }

    // ---- Views ------------------------------------------------------------------

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setPadding(0, dp(18), 0, dp(6))
    }

    private fun subheading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun body(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
    }

    private fun button(label: String, onClick: (View) -> Unit) = Button(this).apply {
        text = label
        setOnClickListener(onClick)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_MIC = 1
    }
}
