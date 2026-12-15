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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Setup and settings: permissions, enabling the keyboard, API key and model. */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var micStatus: TextView
    private lateinit var imeStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)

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

        col.addView(heading("3. Anthropic API key"))
        col.addView(body("Used to clean up your dictation with Claude. Stored encrypted on this phone. Get one at console.anthropic.com."))
        val keyField = EditText(this).apply {
            hint = "sk-ant-…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.apiKey)
        }
        col.addView(keyField)

        col.addView(body("Model"))
        val modelField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(prefs.model)
        }
        col.addView(modelField)

        val refineBox = CheckBox(this).apply {
            text = "Clean up dictation with AI (off = insert the raw transcript)"
            isChecked = prefs.refineEnabled
        }
        col.addView(refineBox)

        col.addView(button("Save") {
            prefs.apiKey = keyField.text.toString()
            prefs.model = modelField.text.toString()
            prefs.refineEnabled = refineBox.isChecked
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        })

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
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        onResume()
    }

    private fun heading(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        setPadding(0, dp(18), 0, dp(6))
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
