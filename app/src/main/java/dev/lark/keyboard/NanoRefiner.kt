package dev.lark.keyboard

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import kotlinx.coroutines.flow.Flow

/**
 * Gemini Nano, run on the phone by Android AICore through ML Kit's Prompt API.
 * Free, offline and private, but only on supported phones (recent Pixels, Galaxy S25-class).
 */
class NanoRefiner : Refiner {

    private var model: GenerativeModel? = null
    private fun model(): GenerativeModel = model ?: Generation.getClient().also { model = it }

    /** One of [FeatureStatus]: UNAVAILABLE, DOWNLOADABLE, DOWNLOADING or AVAILABLE. */
    suspend fun status(): Int = try {
        model().checkStatus()
    } catch (e: Exception) {
        FeatureStatus.UNAVAILABLE
    }

    /** Ask AICore to fetch the model. Progress arrives on the returned flow. */
    fun download(): Flow<DownloadStatus> = model().download()

    suspend fun warmUp() {
        try {
            if (status() == FeatureStatus.AVAILABLE) model().warmup()
        } catch (_: Exception) {
            // Warm-up is only an optimization.
        }
    }

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String {
        when (status()) {
            FeatureStatus.AVAILABLE -> Unit
            FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING ->
                throw RefineException(tr("Gemini Nano isn't downloaded yet. Open LarkBoard settings to get it."))
            else -> throw RefineException(tr("Gemini Nano isn't available on this phone. Pick another engine in LarkBoard settings."))
        }
        val m = model()
        val request = if (m.isSystemPromptAvailable()) {
            generateContentRequest(SystemInstruction(CleanupPrompt.system(style)), TextPart(CleanupPrompt.wrap(text, vocabulary))) {
                temperature = 0.2f
                topK = 10
            }
        } else {
            generateContentRequest(TextPart(CleanupPrompt.system(style) + "\n\n" + CleanupPrompt.wrap(text, vocabulary))) {
                temperature = 0.2f
                topK = 10
            }
        }
        val response = try {
            m.generateContent(request)
        } catch (e: GenAiException) {
            throw RefineException(tr("Gemini Nano error: {0}", e.message ?: "code ${e.errorCode}"), e)
        }
        val out = CleanupPrompt.tidy(response.candidates.firstOrNull()?.text.orEmpty())
        if (out.isEmpty()) throw RefineException(tr("Gemini Nano returned no text."))
        return out
    }

    fun close() {
        model?.close()
        model = null
    }
}
