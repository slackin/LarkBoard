package dev.lark.keyboard

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gemini Nano only runs for the app in the foreground, and Android doesn't count a
 * keyboard as foreground. While Nano works, Lark shows this invisible, untouchable,
 * unfocusable screen so it counts as foreground without taking focus from the text
 * field the user is typing in.
 */
class ForegroundShimActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        )
        if (!ForegroundShim.attach(this)) finish()
    }

    override fun onResume() {
        super.onResume()
        ForegroundShim.resumed()
    }

    override fun onDestroy() {
        ForegroundShim.detach(this)
        super.onDestroy()
    }
}

object ForegroundShim {
    private var activity: Activity? = null
    private var waiting: CompletableDeferred<Unit>? = null
    private var wanted = false

    /** Runs [block] while Lark counts as the foreground app. */
    suspend fun <T> run(context: Context, block: suspend () -> T): T {
        val ready = CompletableDeferred<Unit>()
        waiting = ready
        wanted = true
        context.startActivity(
            Intent(context, ForegroundShimActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
            ),
        )
        try {
            // A timeout here is an ordinary failure, not a cancellation: the keyboard inserts the raw text.
            withTimeoutOrNull(3000) { ready.await() }
                ?: throw RefineException("Gemini Nano couldn't start in time.")
            return block()
        } finally {
            wanted = false
            waiting = null
            activity?.finish()
            activity = null
        }
    }

    internal fun attach(a: Activity): Boolean {
        if (!wanted) return false
        activity = a
        return true
    }

    internal fun resumed() { waiting?.complete(Unit) }

    internal fun detach(a: Activity) { if (activity === a) activity = null }
}
