package dev.lark.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.annotation.DrawableRes

/**
 * The key area, drawn and touched as one view, the way real keyboards work:
 * - Every touch lands on a key: the gaps between keys and the empty ends of a row belong to the
 *   nearest key, so there are no dead zones.
 * - A key types when its finger lifts, wherever the finger slid meanwhile. If another finger
 *   lands first (fast, rolling typing), the held key types right then, so letters keep their order.
 * - Changing the keys (shift, symbols) only redraws; a touch in progress is never dropped.
 */
class KeyboardView(context: Context, private val palette: KeyboardPalette) : View(context) {

    class Key(
        val label: String? = null,
        @DrawableRes val icon: Int = 0,
        val weight: Float = 1f,
        val background: Int,
        val foreground: Int,
        /** Smaller, bold label for keys like "?123". */
        val small: Boolean = false,
        val description: String = label.orEmpty(),
        /** Fires on touch and then repeats while held (backspace). */
        val repeats: Boolean = false,
        val onPress: () -> Unit,
    )

    /** A row of keys; [indentStart]/[indentEnd] are empty space, in key widths, that still belongs to the nearest key. */
    class Row(val keys: List<Key>, val indentStart: Float = 0f, val indentEnd: Float = 0f)

    private val dp = resources.displayMetrics.density
    private val rowHeight = 54 * dp
    private val gapX = 3 * dp
    private val gapY = 4 * dp
    private val radius = 10 * dp

    private var rows: List<Row> = emptyList()
    /** Each key's whole cell (its touch area, gaps included), per row. */
    private var cells: List<List<RectF>> = emptyList()

    fun setRows(newRows: List<Row>) {
        val sameShape = newRows.size == rows.size
        rows = newRows
        layoutCells()
        if (!sameShape) requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (rows.size * rowHeight).toInt() + paddingTop + paddingBottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = layoutCells()

    private fun layoutCells() {
        val width = (this.width - paddingLeft - paddingRight).toFloat()
        cells = rows.mapIndexed { r, row ->
            val unit = width / (row.keys.sumOf { it.weight.toDouble() }.toFloat() + row.indentStart + row.indentEnd)
            var x = paddingLeft + row.indentStart * unit
            val top = paddingTop + r * rowHeight
            row.keys.map { key -> RectF(x, top, x + key.weight * unit, top + rowHeight).also { x = it.right } }
        }
    }

    /** The key a touch at ([x], [y]) belongs to: the one in that row whose cell is nearest. */
    private fun keyAt(x: Float, y: Float): Key? {
        if (rows.isEmpty() || cells.size != rows.size) return null
        val r = ((y - paddingTop) / rowHeight).toInt().coerceIn(0, rows.size - 1)
        val rowCells = cells[r]
        var best = -1
        var bestDistance = Float.MAX_VALUE
        rowCells.forEachIndexed { i, c ->
            val d = when {
                x < c.left -> c.left - x
                x > c.right -> x - c.right
                else -> 0f
            }
            if (d < bestDistance) { bestDistance = d; best = i }
        }
        return rows[r].keys.getOrNull(best)
    }

    // ---- Touch ------------------------------------------------------------------------

    private class Touch(val key: Key, var typed: Boolean = false)
    private val touches = HashMap<Int, Touch>()
    private val handler = Handler(Looper.getMainLooper())
    private var repeating: Key? = null
    private val repeater = object : Runnable {
        override fun run() {
            repeating?.onPress() ?: return
            handler.postDelayed(this, REPEAT_EVERY_MS)
        }
    }

    /** Keys to draw pressed: held now, or just released (so a quick tap still shows). */
    private val lit = HashMap<Key, Long>()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val key = keyAt(e.getX(i), e.getY(i)) ?: return true
                // Rollover: a new finger landed before the last one lifted. Type the held keys
                // now, so the letters come out in the order they were touched.
                touches.values.filter { !it.typed && !it.key.repeats }.forEach { it.typed = true; it.key.onPress() }
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val touch = Touch(key)
                touches[e.getPointerId(i)] = touch
                lit[key] = Long.MAX_VALUE
                if (key.repeats) {
                    touch.typed = true
                    key.onPress()
                    repeating = key
                    handler.removeCallbacks(repeater)
                    handler.postDelayed(repeater, REPEAT_AFTER_MS)
                }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val touch = touches.remove(e.getPointerId(e.actionIndex)) ?: return true
                if (touch.key.repeats) stopRepeating()
                else if (!touch.typed) touch.key.onPress()
                release(touch.key)
            }
            MotionEvent.ACTION_CANCEL -> {
                // The system took the gesture (e.g. a system swipe): type nothing that wasn't already.
                touches.values.forEach { release(it.key) }
                touches.clear()
                stopRepeating()
            }
        }
        return true
    }

    private fun stopRepeating() {
        repeating = null
        handler.removeCallbacks(repeater)
    }

    private fun release(key: Key) {
        lit[key] = SystemClock.uptimeMillis() + PRESS_FLASH_MS
        invalidate()
        postInvalidateDelayed(PRESS_FLASH_MS)
    }

    override fun onDetachedFromWindow() {
        stopRepeating()
        touches.clear()
        super.onDetachedFromWindow()
    }

    // ---- Drawing ----------------------------------------------------------------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val shape = RectF()
    private val icons = HashMap<Int, Drawable>()

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        lit.entries.removeAll { it.value < now }
        rows.forEachIndexed { r, row ->
            row.keys.forEachIndexed { k, key ->
                val cell = cells.getOrNull(r)?.getOrNull(k) ?: return@forEachIndexed
                shape.set(cell.left + gapX, cell.top + gapY, cell.right - gapX, cell.bottom - gapY)
                fill.color = key.background
                canvas.drawRoundRect(shape, radius, radius, fill)
                if (key in lit) {
                    fill.color = palette.ripple
                    canvas.drawRoundRect(shape, radius, radius, fill)
                }
                if (key.icon != 0) {
                    val icon = icons.getOrPut(key.icon) { context.getDrawable(key.icon)!!.mutate() }
                    icon.setTint(key.foreground)
                    val w = icon.intrinsicWidth
                    val h = icon.intrinsicHeight
                    val left = (shape.centerX() - w / 2f).toInt()
                    val top = (shape.centerY() - h / 2f).toInt()
                    icon.setBounds(left, top, left + w, top + h)
                    icon.draw(canvas)
                } else if (key.label != null) {
                    text.color = key.foreground
                    text.textSize = sp(if (key.small) 14f else 21f)
                    text.typeface = if (key.small) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    val baseline = shape.centerY() - (text.descent() + text.ascent()) / 2
                    canvas.drawText(key.label, shape.centerX(), baseline, text)
                }
            }
        }
    }

    companion object {
        private const val REPEAT_AFTER_MS = 400L
        private const val REPEAT_EVERY_MS = 60L
        private const val PRESS_FLASH_MS = 80L
    }
}
