package dev.lark.keyboard

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * LarkBoard Cloud: cleanup on our own hosted model (chosen on the server; Gemma 4 E4B now), with nothing to download and
 * no key. Free while LarkBoard is new; it may later move to a paid tier.
 *
 * The app finds the server by itself: it has a built-in address, and checks [CONFIG_URL] (on the
 * LarkBoard website) at most once a day for a newer one, so the server can move without an update.
 * The text, style and dictionary words go to the server, which cleans them up and keeps nothing
 * (`server/gateway.py`). Audio is never sent.
 */
class CloudRefiner(context: Context) : Refiner {

    private val store = context.applicationContext.getSharedPreferences("cloud_config", Context.MODE_PRIVATE)
    private val agent = "LarkBoard/" + runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull().orEmpty() + " (Android)"

    /** The cleanup URL: the website's latest, or the built-in one. */
    private val endpoint: String get() = store.getString(KEY_ENDPOINT, null) ?: DEFAULT_ENDPOINT

    /** A message the website can set, e.g. while the service is paused; shown instead of calling it. */
    private val pausedMessage: String? get() = store.getString(KEY_PAUSED, null)

    /** Checks the website for the current server address, at most once a day. Failures keep the last one. */
    suspend fun refreshConfig(force: Boolean = false) = withContext(Dispatchers.IO) {
        if (!force && System.currentTimeMillis() - store.getLong(KEY_CHECKED, 0) < CONFIG_MAX_AGE_MS) return@withContext
        try {
            val conn = (URL(CONFIG_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000; readTimeout = 5_000
                setRequestProperty("User-Agent", agent)
                useCaches = false
            }
            val json = try {
                if (conn.responseCode != 200) return@withContext
                JSONObject(conn.inputStream.bufferedReader().readText())
            } finally {
                conn.disconnect()
            }
            val url = json.optString("endpoint").takeIf { it.startsWith("https://") }
            val feedback = json.optString("feedback").takeIf { it.startsWith("https://") }
            store.edit()
                .putLong(KEY_CHECKED, System.currentTimeMillis())
                .apply { if (url != null) putString(KEY_ENDPOINT, url) else remove(KEY_ENDPOINT) }
                .apply { if (feedback != null) putString(KEY_FEEDBACK, feedback) else remove(KEY_FEEDBACK) }
                .apply {
                    val paused = json.optString("paused_message").takeIf { !json.optBoolean("enabled", true) && it.isNotBlank() }
                    if (paused != null) putString(KEY_PAUSED, paused) else remove(KEY_PAUSED)
                }
                .apply()
        } catch (e: Exception) {
            Log.w(TAG, "Cloud config check failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Other languages' instructions have names of their own on the server ("PT_BASIC"). One that doesn't have them yet
     * answers 400; its English ones do for Basic and Grammar, which keep the language, but not for the rest.
     */
    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String {
        val pack = Lang.pack
        return if (pack == null) ask(text, vocabulary, style, style.name)
        else try {
            ask(text, vocabulary, style, pack.cloudName(style))
        } catch (e: UnknownStyle) {
            if (style != Style.BASIC && style != Style.GRAMMAR) throw RefineException(tr("{0} isn't on LarkBoard Cloud in this language yet.", style.label), e)
            ask(text, vocabulary, style, style.name)
        }
    }

    private class UnknownStyle : Exception()

    private suspend fun ask(text: String, vocabulary: List<String>, style: Style, name: String): String = withContext(Dispatchers.IO) {
        // The address is checked when the keyboard opens (Refiners.warmUp), not here: no wait.
        pausedMessage?.let { throw RefineException(it) }
        val body = JSONObject()
            .put("style", name)
            .put("text", text)
            .put("vocabulary", JSONArray(vocabulary))
            .toString().toByteArray()
        val conn = try {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 60_000
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", agent)
                outputStream.use { it.write(body) }
            }
        } catch (e: IOException) {
            throw RefineException(tr("Couldn't reach LarkBoard Cloud. Check your connection."), e)
        }
        try {
            val code = try {
                conn.responseCode
            } catch (e: SocketTimeoutException) {
                throw RefineException(tr("LarkBoard Cloud took too long to answer."), e)
            } catch (e: IOException) {
                throw RefineException(tr("Couldn't reach LarkBoard Cloud. Check your connection."), e)
            }
            when (code) {
                200 -> {
                    val out = CleanupPrompt.tidy(JSONObject(conn.inputStream.bufferedReader().readText()).optString("text"))
                    if (out.isEmpty()) throw RefineException(tr("LarkBoard Cloud returned no text."))
                    out
                }
                400 -> throw if (name != style.name) UnknownStyle() else RefineException(tr("LarkBoard Cloud isn't available right now (400)."))
                429 -> throw RefineException(tr("LarkBoard Cloud's limit is reached. Try again in a minute."))
                503 -> throw RefineException(tr("LarkBoard Cloud is busy. Try again in a moment."))
                413 -> throw RefineException(tr("Too long for LarkBoard Cloud."))
                else -> {
                    // A new server address may be out; check sooner than tomorrow.
                    store.edit().remove(KEY_CHECKED).apply()
                    throw RefineException(tr("LarkBoard Cloud isn't available right now ({0}).", code))
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Names the styles only: nothing the user said, which hasn't been said yet. */
    override suspend fun prepare(styles: List<Style>) = withContext(Dispatchers.IO) {
        val url = endpoint
        if (pausedMessage != null || !url.endsWith("/cleanup")) return@withContext
        runCatching {
            val body = JSONObject().put("styles", JSONArray(styles.map { Lang.pack?.cloudName(it) ?: it.name })).toString().toByteArray()
            val conn = URL(url.removeSuffix("/cleanup") + "/warm").openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"; conn.connectTimeout = 5_000; conn.readTimeout = 5_000; conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("User-Agent", agent)
                conn.outputStream.use { it.write(body) }
                conn.responseCode
            } finally {
                conn.disconnect()
            }
        }
        Unit
    }

    companion object {
        private const val TAG = "LarkCloud"
        const val DEFAULT_ENDPOINT = "https://larkboard.slack.pugbot.net/v1/cleanup"
        const val CONFIG_URL = "https://halcyon.tel/larkboard/cloud.json"
        const val DEFAULT_FEEDBACK = "https://larkboard.slack.pugbot.net/v1/feedback"
        private const val KEY_FEEDBACK = "feedback"

        /** Where in-app feedback goes: the website's latest address, or the built-in one. */
        fun feedbackUrl(context: Context): String =
            context.applicationContext.getSharedPreferences("cloud_config", Context.MODE_PRIVATE)
                .getString(KEY_FEEDBACK, null) ?: DEFAULT_FEEDBACK
        private const val CONFIG_MAX_AGE_MS = 24 * 60 * 60 * 1000L
        private const val KEY_ENDPOINT = "endpoint"
        private const val KEY_PAUSED = "paused"
        private const val KEY_CHECKED = "checked"
    }
}
