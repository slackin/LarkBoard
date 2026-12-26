package dev.lark.keyboard

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine as LlmEngine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Gemma model file: Gemma 4 E2B, Apache-2.0, downloaded once from Hugging Face
 * (no account or key needed) into the app's own storage.
 */
class GemmaModel(private val context: Context) {

    val file: File get() = File(context.getExternalFilesDir(null), FILE_NAME)
    private val partial: File get() = File(context.getExternalFilesDir(null), "$FILE_NAME.part")

    /** The file is only renamed into place once the download completes, so existing means complete. */
    val isReady: Boolean
        get() {
            progress() // moves a just-finished download into place
            return file.exists() && file.length() > 0
        }

    private val downloads get() = context.getSystemService(DownloadManager::class.java)
    private val prefs get() = context.getSharedPreferences("gemma_download", Context.MODE_PRIVATE)

    /** Starts (or keeps) a system download; it continues if the app is closed. */
    fun startDownload(): Long {
        activeDownloadId()?.let { return it }
        partial.delete()
        val request = DownloadManager.Request(Uri.parse(URL))
            .setTitle(tr("LarkBoard: Gemma model"))
            .setDescription(tr("On-device model for dictation cleanup (2.5 GB)"))
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(partial))
        val id = downloads.enqueue(request)
        prefs.edit().putLong(KEY_ID, id).apply()
        return id
    }

    /** Progress as (downloaded, total), or null when no download is running. Finishes the file when done. */
    fun progress(): Pair<Long, Long>? {
        val id = activeDownloadId() ?: return null
        downloads.query(DownloadManager.Query().setFilterById(id)).use { c ->
            if (!c.moveToFirst()) { prefs.edit().remove(KEY_ID).apply(); return null }
            val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            return when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs.edit().remove(KEY_ID).apply()
                    if (partial.length() > 0 && (total <= 0 || partial.length() == total)) partial.renameTo(file)
                    else partial.delete()
                    null
                }
                DownloadManager.STATUS_FAILED -> {
                    prefs.edit().remove(KEY_ID).apply()
                    partial.delete()
                    null
                }
                else -> done to (if (total > 0) total else APPROX_SIZE_BYTES)
            }
        }
    }

    fun delete() {
        activeDownloadId()?.let { downloads.remove(it) }
        prefs.edit().remove(KEY_ID).apply()
        partial.delete()
        file.delete()
    }

    private fun activeDownloadId(): Long? = prefs.getLong(KEY_ID, -1L).takeIf { it != -1L }

    companion object {
        const val FILE_NAME = "gemma-4-E2B-it.litertlm"
        const val APPROX_SIZE_BYTES = 2_480_000_000L
        const val URL = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/$FILE_NAME"
        private const val KEY_ID = "download_id"
    }
}

/** Gemma 4 E2B run on the phone with LiteRT-LM: free, offline, works on most recent phones. */
class GemmaRefiner(private val model: GemmaModel) : Refiner {

    private val lock = Mutex()
    private var engine: LlmEngine? = null

    /** Loads the model, on the GPU when the phone supports it and the CPU otherwise. Takes a few seconds. */
    private fun engine(): LlmEngine {
        engine?.let { return it }
        if (!model.isReady) throw RefineException(tr("The Gemma model isn't downloaded yet. Open LarkBoard settings to get it."))
        val cacheDir = model.file.parentFile?.absolutePath
        val loaded = try {
            LlmEngine(EngineConfig(model.file.absolutePath, Backend.GPU(), cacheDir = cacheDir)).apply { initialize() }
        } catch (e: Exception) {
            Log.w(TAG, "GPU backend failed, using CPU", e)
            LlmEngine(EngineConfig(model.file.absolutePath, Backend.CPU(), cacheDir = cacheDir)).apply { initialize() }
        }
        engine = loaded
        return loaded
    }

    suspend fun warmUp() {
        if (!model.isReady) return
        try {
            withContext(Dispatchers.Default) { lock.withLock { engine() } }
        } catch (e: Exception) {
            Log.w(TAG, "Gemma warm-up failed", e)
        }
    }

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val llm = try {
                engine()
            } catch (e: RefineException) {
                throw e
            } catch (e: Exception) {
                throw RefineException(tr("Couldn't load the Gemma model: {0}", e.message), e)
            }
            val config = ConversationConfig(
                systemInstruction = Contents.of(CleanupPrompt.system(style)),
                samplerConfig = SamplerConfig(10, 0.95, 0.2, 0),
            )
            val reply = try {
                llm.createConversation(config).use { it.sendMessage(CleanupPrompt.wrap(text, vocabulary)) }
            } catch (e: Exception) {
                throw RefineException(tr("Gemma error: {0}", e.message), e)
            }
            val raw = reply.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            val out = CleanupPrompt.tidy(raw)
            if (out.isEmpty()) throw RefineException(tr("Gemma returned no text."))
            out
        }
    }

    fun close() {
        engine?.close()
        engine = null
    }

    companion object { private const val TAG = "LarkGemma" }
}
