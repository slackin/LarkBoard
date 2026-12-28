package dev.lark.keyboard

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/** Sends dictated text to Claude and returns a cleaned-up version. */
class ClaudeRefiner(private val prefs: Prefs, /** For tests: a stand-in server, and no key. */ private val testUrl: String? = null) : Refiner {

    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    private fun client(): AnthropicClient {
        val key = if (testUrl != null) "test" else prefs.apiKey
        if (key.isBlank()) throw RefineException(tr("Add your Anthropic API key in LarkBoard settings."))
        if (client == null || clientKey != key) {
            client = AnthropicOkHttpClient.builder()
                .apiKey(key)
                .apply { testUrl?.let { baseUrl(it) } }
                .timeout(Duration.ofSeconds(30))
                .maxRetries(1)
                .build()
            clientKey = key
        }
        return client!!
    }

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(prefs.model)
            .maxTokens(4096L)
            .system(CleanupPrompt.system(style))
            // Low effort keeps latency down: this is a light rewrite, not a hard problem.
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            // If a safety classifier declines, let the API retry on a fallback model server-side.
            .addBeta("server-side-fallback-2026-07-01")
            .fallbacksDefault()
            .addUserMessage(CleanupPrompt.wrap(text, vocabulary))
            .build()

        val response = try {
            client().beta().messages().create(params)
        } catch (e: UnauthorizedException) {
            throw RefineException(tr("API key was rejected. Check it in LarkBoard settings."), e)
        } catch (e: RateLimitException) {
            throw RefineException(tr("Rate limited by the API. Try again in a moment."), e)
        } catch (e: AnthropicServiceException) {
            throw RefineException(tr("API error ({0}).", e.statusCode()), e)
        } catch (e: RefineException) {
            throw e
        } catch (e: Exception) {
            throw RefineException(tr("Couldn't reach the API: {0}", e.message ?: e.javaClass.simpleName), e)
        }

        if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) {
            throw RefineException(tr("The model declined to rewrite this text."))
        }

        val out = response.content()
            .mapNotNull { it.text().orElse(null)?.text() }
            .joinToString("")
            .trim()
        if (out.isEmpty()) throw RefineException(tr("The model returned no text."))
        out
    }
}
