package dev.lark.keyboard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * An engine elsewhere (Cloud, Claude, the user's server) with one on the phone behind it: when the
 * first fails or takes too long, the second does the job. Used only when the user switched that on
 * and the phone has an engine ready; without one this is just the first engine.
 */
class FallbackRefiner(
    private val name: String,
    private val remote: Refiner,
    /** The phone's engine and its name, or null while it has none. */
    private val local: suspend () -> Pair<String, Refiner>?,
    private val outage: Outage,
) : Refiner {

    /** What's known about the remote engine being down, kept between requests. */
    class Outage(private val clock: () -> Long) {
        private var until = 0L
        private var note: String? = null
        /** Failed lately: go straight to the phone's engine, rather than wait for it again. */
        val active: Boolean get() = clock() < until
        fun begin(message: String) { until = clock() + RETRY_AFTER_MS; note = message }
        /** What to tell the user, once per outage. */
        fun takeNote(): String? = note.also { note = null }
    }

    override suspend fun refine(text: String, vocabulary: List<String>, style: Style): String {
        val (localName, onPhone) = local() ?: return remote.refine(text, vocabulary, style)
        if (outage.active) return onPhone.refine(text, vocabulary, style)
        val failure = try {
            // On its own, so that giving up on it doesn't have to wait for a stuck connection.
            val request = background.async { runCatching { remote.refine(text, vocabulary, style) } }
            val result = withTimeoutOrNull(PATIENCE_MS + text.length * PATIENCE_PER_LETTER_MS) { request.await() }
            if (result == null) request.cancel()
            result?.getOrNull()?.let { return it }
            result?.exceptionOrNull() ?: RefineException(tr("{0} is taking too long.", name))
        } catch (e: CancellationException) {
            throw e // the user cancelled
        }
        currentCoroutineContext().ensureActive()
        val done = try {
            onPhone.refine(text, vocabulary, style)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw if (failure is RefineException) failure else RefineException(tr("{0} failed.", name), failure)
        }
        val reason = (failure as? RefineException)?.message ?: tr("{0} failed.", name)
        outage.begin(tr("{0} Used {1} on your phone.", reason, localName))
        return done
    }

    override suspend fun prepare(styles: List<Style>) { if (!outage.active) remote.prepare(styles) }

    private companion object {
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val RETRY_AFTER_MS = 2 * 60 * 1000L
        /** How long the remote engine gets: longer for long texts, which take longer to write. */
        const val PATIENCE_MS = 8_000L
        const val PATIENCE_PER_LETTER_MS = 12L
    }
}
