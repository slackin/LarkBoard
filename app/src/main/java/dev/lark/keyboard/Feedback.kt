package dev.lark.keyboard

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app feedback. Reports go to LarkBoard's own server (`server/feedback.py`), where a developer
 * reviews them; only approved ones become public GitHub issues, and never with the email address.
 * Besides the message (and an email, if the user gives one) a report carries [details]: shown to
 * the user before sending, never anything they dictated or typed.
 */
object Feedback {
    enum class Kind(private val english: String) { BUG("Bug"), IDEA("Idea"), OTHER("Other"); val label: String get() = tr(english) }

    /** App version, Android version, phone model and engine, as shown in the dialog and sent. */
    fun details(context: Context, prefs: Prefs): Map<String, String> = linkedMapOf(
        "app_version" to (runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""),
        "android" to Build.VERSION.RELEASE,
        "device" to listOf(Build.MANUFACTURER.replaceFirstChar { it.uppercase() }, Build.MODEL).distinct().joinToString(" "),
        "engine" to prefs.engine.english,
    )

    fun describe(details: Map<String, String>) =
        "LarkBoard ${details["app_version"]} · Android ${details["android"]} · ${details["device"]} · ${details["engine"]}"

    /** Sends a report. Throws [RefineException] with a message for the user if it didn't go. */
    suspend fun send(context: Context, kind: Kind, message: String, email: String, details: Map<String, String>) = withContext(Dispatchers.IO) {
        val body = JSONObject().put("kind", kind.name.lowercase()).put("message", message.trim()).put("email", email.trim())
        details.forEach { (k, v) -> body.put(k, v) }
        val bytes = body.toString().toByteArray()
        val conn = try {
            (URL(CloudRefiner.feedbackUrl(context)).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 10_000; readTimeout = 20_000; doOutput = true
                setFixedLengthStreamingMode(bytes.size)
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(bytes) }
            }
        } catch (e: IOException) {
            throw RefineException(tr("Couldn't send it. Check your connection and try again."), e)
        }
        try {
            when (val code = try { conn.responseCode } catch (e: IOException) { throw RefineException(tr("Couldn't send it. Check your connection and try again."), e) }) {
                200 -> Unit
                429 -> throw RefineException(tr("You've sent a few already. Please try again in an hour."))
                400 -> throw RefineException(
                    if (conn.errorStream?.bufferedReader()?.readText()?.contains("bad_email") == true) tr("That email address doesn't look right.")
                    else tr("Couldn't send it ({0}).", code))
                413 -> throw RefineException(tr("That's too long. Please keep it under 4,000 characters."))
                else -> throw RefineException(tr("Couldn't send it right now ({0}). Please try again later.", code))
            }
        } finally {
            conn.disconnect()
        }
    }
}
