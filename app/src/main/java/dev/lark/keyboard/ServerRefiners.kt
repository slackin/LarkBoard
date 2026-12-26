package dev.lark.keyboard

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL

/*
 * Engines on the user's own server: Ollama, or anything with an OpenAI-compatible chat API
 * (OpenAI itself, LM Studio, vLLM, llama.cpp's server, OpenRouter, Ollama's /v1…). Settings asks
 * only for the address (and a key, if the server needs one), lists the server's models, and the
 * user picks one. The text goes to that server and nowhere else.
 */

/** One HTTP exchange's result. */
private class Reply(val code: Int, val body: String)

private fun call(url: String, body: JSONObject? = null, key: String = "", readTimeoutMs: Int = 120_000): Reply {
    val conn = try {
        (URL(url).openConnection() as HttpURLConnection)
    } catch (e: Exception) {
        throw RefineException(tr("That address doesn't look right."), e)
    }
    try {
        conn.connectTimeout = 10_000
        conn.readTimeout = readTimeoutMs
        conn.setRequestProperty("Accept", "application/json")
        if (key.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $key")
        if (body != null) {
            val bytes = body.toString().toByteArray()
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(bytes) }
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return Reply(code, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
    } catch (e: SocketTimeoutException) {
        throw RefineException(tr("Your server took too long to answer."), e)
    } catch (e: IOException) {
        throw RefineException(tr("Couldn't reach your server: {0}", e.message ?: e.javaClass.simpleName), e)
    } finally {
        conn.disconnect()
    }
}

/** The error message a server sent back, if it sent one we can read. */
private fun serverError(r: Reply): String? = runCatching {
    val json = JSONObject(r.body)
    json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
        ?: json.optString("error").takeIf { it.isNotBlank() }
}.getOrNull()

/** Turns what the user typed into a base URL: a scheme added if missing, and known API paths dropped. */
object ServerAddress {
    /** No scheme means http (a server on the user's network), on Ollama's port if none is given. */
    fun ollama(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return ""
        if ("://" !in s) {
            s = "http://$s"
            val uri = runCatching { URI(s) }.getOrNull()
            if (uri != null && uri.port == -1 && uri.path.isNullOrEmpty()) s += ":11434"
        }
        return s.removeSuffix("/api/tags").removeSuffix("/api/chat").removeSuffix("/api").trimEnd('/')
    }

    /** No scheme means http for addresses on the user's network (an IP, localhost, .local, .lan), else https. */
    fun openai(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return ""
        if ("://" !in s) {
            val host = s.substringBefore('/').substringBefore(':')
            val local = host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") ||
                host.all { it.isDigit() || it == '.' }
            s = (if (local) "http://" else "https://") + s
        }
        return s.removeSuffix("/chat/completions").removeSuffix("/models").trimEnd('/')
    }

    /** True for an unencrypted address outside the user's own network: worth a warning. */
    fun isPlainHttpOutside(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme != "http") return false
        val host = uri.host ?: return false
        val private = host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") ||
            host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("127.") ||
            Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(host) || host.startsWith("100.")
        return !private
    }
}

/** Models that can't write text (embedders, speech, images), left out of the lists. */
private val NOT_CHAT = Regex("""embed|whisper|tts|transcribe|dall-e|image|moderation|rerank|realtime|audio""", RegexOption.IGNORE_CASE)

class OllamaRefiner(private val prefs: Prefs) : Refiner {

    private var lastWarm = 0L
    /** Set when the server rejected "think": an older Ollama. */
    private var noThink = false

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String = withContext(Dispatchers.IO) {
        val base = prefs.ollamaUrl
        val model = prefs.ollamaModel
        if (base.isBlank() || model.isBlank()) throw RefineException(tr("Set up your Ollama server in LarkBoard settings."))
        val messages = JSONArray()
        for ((role, content) in CleanupPrompt.chat(style, text, vocabulary)) messages.put(JSONObject().put("role", role).put("content", content))
        fun request() = JSONObject()
            .put("model", model).put("stream", false).put("messages", messages)
            .put("options", JSONObject().put("temperature", 0))
            // Reasoning models would think for many seconds first; a keyboard can't wait for that.
            .apply { if (!noThink) put("think", false) }
        var r = call("$base/api/chat", request())
        if (r.code == 400 && !noThink && serverError(r)?.contains("think", ignoreCase = true) == true) {
            noThink = true
            r = call("$base/api/chat", request())
        }
        when {
            r.code == 404 -> throw RefineException(tr("“{0}” isn't on your Ollama server. Pick another model in LarkBoard settings.", model))
            r.code !in 200..299 -> throw RefineException(tr("Your Ollama server said: {0}", serverError(r) ?: "error ${r.code}"))
        }
        val out = runCatching { JSONObject(r.body).getJSONObject("message").getString("content") }.getOrNull()
            ?.let { CleanupPrompt.tidy(it) }
        if (out.isNullOrEmpty()) throw RefineException(tr("Your Ollama server returned no text."))
        out
    }

    override suspend fun prepare(styles: List<Style>) = withContext(Dispatchers.IO) {
        val base = prefs.ollamaUrl
        val model = prefs.ollamaModel
        if (base.isBlank() || model.isBlank()) return@withContext
        for (style in styles) runCatching {
            val messages = JSONArray()
            for ((role, content) in CleanupPrompt.chat(style, "").dropLast(1) + ("user" to "<text>\n")) {
                messages.put(JSONObject().put("role", role).put("content", content))
            }
            call("$base/api/chat", JSONObject().put("model", model).put("stream", false).put("messages", messages)
                .put("options", JSONObject().put("temperature", 0).put("num_predict", 1))
                .apply { if (!noThink) put("think", false) }, readTimeoutMs = 60_000)
        }
    }

    /** Asks the server to load the model while the user gets ready to speak; at most every few minutes. */
    suspend fun warmUp() = withContext(Dispatchers.IO) {
        val base = prefs.ollamaUrl
        val model = prefs.ollamaModel
        if (base.isBlank() || model.isBlank() || SystemClock.elapsedRealtime() - lastWarm < WARM_EVERY_MS) return@withContext
        lastWarm = SystemClock.elapsedRealtime()
        // A generate request with no prompt only loads the model.
        runCatching { call("$base/api/generate", JSONObject().put("model", model), readTimeoutMs = 60_000) }
    }

    companion object {
        private const val WARM_EVERY_MS = 4 * 60 * 1000L

        /** The server's models that can write text, for the settings picker. [base] is already normalized. */
        suspend fun models(base: String): List<String> = withContext(Dispatchers.IO) {
            val r = call("$base/api/tags", readTimeoutMs = 15_000)
            if (r.code !in 200..299) throw RefineException(tr("That server didn't answer like Ollama (error {0}).", r.code))
            val list = runCatching { JSONObject(r.body).getJSONArray("models") }.getOrNull()
                ?: throw RefineException(tr("That server didn't answer like Ollama."))
            (0 until list.length()).map { list.getJSONObject(it) }.filter { m ->
                val caps = m.optJSONArray("capabilities")
                if (caps != null) (0 until caps.length()).any { caps.optString(it) == "completion" }
                else !NOT_CHAT.containsMatchIn(m.optString("name"))
            }.map { it.optString("name") }.filter { it.isNotBlank() }.sorted()
        }
    }
}

class OpenAiRefiner(private val prefs: Prefs) : Refiner {

    /** Set when the model rejected temperature (some reasoning models only take the default). */
    private var noTemperature = false

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String = withContext(Dispatchers.IO) {
        val base = prefs.openaiUrl
        val model = prefs.openaiModel
        if (base.isBlank() || model.isBlank()) throw RefineException(tr("Set up your server in LarkBoard settings."))
        val messages = JSONArray()
        for ((role, content) in CleanupPrompt.chat(style, text, vocabulary)) messages.put(JSONObject().put("role", role).put("content", content))
        fun request() = JSONObject().put("model", model).put("messages", messages).put("stream", false)
            .apply { if (!noTemperature) put("temperature", 0) }
        var r = call("$base/chat/completions", request(), prefs.openaiKey)
        if (r.code == 400 && !noTemperature && serverError(r)?.contains("temperature", ignoreCase = true) == true) {
            noTemperature = true
            r = call("$base/chat/completions", request(), prefs.openaiKey)
        }
        when (r.code) {
            in 200..299 -> Unit
            401, 403 -> throw RefineException(tr("Your server rejected the API key. Check it in LarkBoard settings."))
            404 -> throw RefineException(tr("Your server doesn't have “{0}”. Pick another model in LarkBoard settings.", model))
            429 -> throw RefineException(tr("Your server is rate limiting. Try again in a moment."))
            else -> throw RefineException(tr("Your server said: {0}", serverError(r) ?: "error ${r.code}"))
        }
        val out = runCatching {
            JSONObject(r.body).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }.getOrNull()?.let { CleanupPrompt.tidy(it) }
        if (out.isNullOrEmpty()) throw RefineException(tr("Your server returned no text."))
        out
    }

    companion object {
        /**
         * Finds the API under what the user typed (as is, or with /v1 added) and lists its models.
         * Returns the base URL that worked and the model names.
         */
        suspend fun models(input: String, key: String): Pair<String, List<String>> = withContext(Dispatchers.IO) {
            val typed = ServerAddress.openai(input)
            val candidates = if (typed.endsWith("/v1")) listOf(typed) else listOf(typed, "$typed/v1")
            var last: Reply? = null
            for (base in candidates) {
                val r = call("$base/models", key = key, readTimeoutMs = 15_000)
                if (r.code == 401 || r.code == 403) throw RefineException(tr("The server rejected the API key."))
                val data = if (r.code in 200..299) runCatching { JSONObject(r.body).getJSONArray("data") }.getOrNull() else null
                if (data != null) {
                    val names = (0 until data.length()).map { data.getJSONObject(it).optString("id") }
                        .filter { it.isNotBlank() && !NOT_CHAT.containsMatchIn(it) }.sorted()
                    return@withContext base to names
                }
                last = r
            }
            throw RefineException(tr("That server didn't answer like an OpenAI-compatible API") +
                (last?.let { " (error ${it.code})" } ?: "") + ".")
        }
    }
}
