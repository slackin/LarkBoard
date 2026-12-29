package dev.lark.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import java.text.BreakIterator

/** The text around the cursor while it's being moved by sliding on the space bar. [base]: where [text] starts in the field. */
class CursorSlide(private val text: String, private val base: Int, private var index: Int) {
    val at: Int get() = base + index
    val before: String get() = text.substring(0, index)
    val after: String get() = text.substring(index)

    /** Moves by [steps] whole characters (an emoji or an accented letter is one); true if there was somewhere to go. */
    fun move(steps: Int): Boolean {
        val whole = BreakIterator.getCharacterInstance().also { it.setText(text) }
        val from = index
        repeat(kotlin.math.abs(steps)) {
            val next = if (steps > 0) whole.following(index.coerceAtMost(text.length)) else whole.preceding(index)
            if (next == BreakIterator.DONE) return index != from
            index = next
        }
        return index != from
    }
}

/** An enlarged look at the text around the cursor, which stays in the middle while the text moves under it. */
class CursorLens(context: Context, private val palette: KeyboardPalette) : View(context) {
    private var before = ""
    private var after = ""
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 22f, resources.displayMetrics)
        color = palette.text
    }
    private val cursor = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.accent; strokeWidth = 2.5f * dp; strokeCap = Paint.Cap.ROUND }

    fun show(before: String, after: String) {
        // Only what can fit: the lens is one line, whatever the text has.
        this.before = before.takeLast(AROUND).replace('\n', '↵')
        this.after = after.take(AROUND).replace('\n', '↵')
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val middle = width / 2f
        val baseline = height / 2f - (paint.descent() + paint.ascent()) / 2
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(before, middle - 1.5f * dp, baseline, paint)
        paint.textAlign = Paint.Align.LEFT
        canvas.drawText(after, middle + 1.5f * dp, baseline, paint)
        canvas.drawLine(middle, baseline + paint.ascent() * 0.95f, middle, baseline + paint.descent(), cursor)
    }

    private companion object { const val AROUND = 40 }
}
