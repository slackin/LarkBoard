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
 * - With [onGlide] set, a finger that sets off from one letter and clearly travels to others is
 *   swiping a word: its whole path is reported on lifting, and no key types. A tap that slid a
 *   little is still a tap.
 * - Holding a key with [Key.alternates] shows them in a row above it; slide to one and lift.
 * - Holding a key with a [Key.slider] and sliding moves something else (the space bar: the cursor), while the keys go blank.
 * - With [split] set, wide keyboards put half of each row at each edge, in reach of the thumbs. The
 *   space between belongs to the nearest key too.
 */
class KeyboardView(context: Context, private val palette: KeyboardPalette, rowDp: Int = 54, private val split: Boolean = false) : View(context) {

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
        /** The letter (a to z) this key stands for in swipe typing. */
        val letter: Char? = null,
        /** Smaller text under the label: a phone pad's letters. An empty one just keeps the digits in line. */
        val sub: String? = null,
        /** A number pad's digit: larger. */
        val big: Boolean = false,
        /** What holding the key offers, the likeliest first; [onAlternate] gets the one picked. */
        val alternates: List<String> = emptyList(),
        val onAlternate: ((String) -> Unit)? = null,
        /** Drawn small in the key's corner: what holding it types. */
        val hint: String? = null,
        /** Holding the key does this instead of pressing it. */
        val onHold: (() -> Unit)? = null,
        /** Holding the key and sliding goes here; held without sliding, it's pressed as usual. */
        val slider: Slider? = null,
        val onPress: () -> Unit,
    )

    interface Slider {
        /** The key is held; false if there's nothing to slide now. */
        fun start(): Boolean
        /** Moved by so many steps, right and down being positive; one of them is 0. */
        fun move(right: Int, down: Int)
        fun end()
    }

    /** A row of keys; [indentStart]/[indentEnd] are empty space, in key widths, that still belongs to the nearest key. */
    class Row(
        val keys: List<Key>, val indentStart: Float = 0f, val indentEnd: Float = 0f,
        /** When the keyboard is split: how many of the keys go left. 0 keeps the row whole. */
        val left: Int = 0,
        /** Not stretched over a wide screen, but kept together in the middle (number pads). */
        val compact: Boolean = false,
    )

    private val dp = resources.displayMetrics.density
    private val rowHeight = rowDp * dp
    private val gapX = 3 * dp
    private val gapY = (if (rowDp < 48) 2.5f else 4f) * dp
    private val radius = 10 * dp

    /** Swipe typing: gets a finished swipe's path and the letters' places, in key widths. Null turns it off. */
    var onGlide: ((xs: FloatArray, ys: FloatArray, layout: GlideLayout) -> Unit)? = null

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
            val halves = split && row.left > 0
            val wide = if (row.compact) minOf(width, COMPACT_WIDTH * dp) else width
            // Split keys are the size they are on a phone, and leave some space between the halves.
            val unit = if (halves) minOf(width / 10, SPLIT_KEY * dp, (width - SPLIT_GAP * dp) / 11)
            else wide / (row.keys.sumOf { it.weight.toDouble() }.toFloat() + row.indentStart + row.indentEnd)
            var x = paddingLeft + (width - wide) / 2 + row.indentStart * unit
            val top = paddingTop + r * rowHeight
            row.keys.mapIndexed { k, key ->
                if (halves && k == row.left) x = paddingLeft + width - unit * (row.keys.drop(k).sumOf { it.weight.toDouble() }.toFloat() + row.indentEnd)
                RectF(x, top, x + key.weight * unit, top + rowHeight).also { x = it.right }
            }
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

    private class Touch(val key: Key, var typed: Boolean = false) {
        /** Where the finger has been, in pixels, while it may be (or is) swiping a word. */
        var path: Path? = null
        var gliding = false
        /** The row of alternates showing above the key, and the one under the finger (-1: none, slid away). */
        var popup: RectF? = null
        var picked = 0
        /** The first alternate is the rightmost. */
        var fromRight = false
        val alternates = key.alternates.take(MAX_ALTERNATES)
        /** Sliding with [Key.slider]: whether it has moved yet, the finger's latest place, and what's left over from the last step. */
        var sliding = false
        var slid = false
        var x = 0f
        var y = 0f
        var time = 0L
        var restX = 0f
        var restY = 0f
    }
    private class Path {
        val x = ArrayList<Float>()
        val y = ArrayList<Float>()
        val t = ArrayList<Long>()
        fun add(px: Float, py: Float, time: Long) { x += px; y += py; t += time }
    }
    private var lastTapped = 0L
    private val touches = HashMap<Int, Touch>()
    private val handler = Handler(Looper.getMainLooper())
    private var repeating: Key? = null
    private val repeater = object : Runnable {
        override fun run() {
            repeating?.onPress() ?: return
            handler.postDelayed(this, REPEAT_EVERY_MS)
        }
    }

    /** The latest key touched, until it has been held long enough to offer its alternates. */
    private var holding: Touch? = null
    private val holdUp = Runnable {
        val touch = holding ?: return@Runnable
        holding = null
        if (touch.typed || touch.gliding) return@Runnable
        val slider = touch.key.slider
        if (slider != null) {
            if (!slider.start()) return@Runnable
            touch.sliding = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
            return@Runnable
        }
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (touch.alternates.isNotEmpty()) openPopup(touch)
        else { touch.typed = true; release(touch.key); touch.key.onHold?.invoke() }
    }

    /** Puts the alternates over the key, the first right above the finger, the rest towards the middle of the screen. */
    private fun openPopup(touch: Touch) {
        val cell = rows.indices.firstNotNullOfOrNull { r -> cells[r].getOrNull(rows[r].keys.indexOf(touch.key)) } ?: return
        val w = popupCell(touch)
        val total = w * touch.alternates.size
        touch.fromRight = cell.centerX() > width / 2f && touch.alternates.size > 1
        val left = (if (touch.fromRight) cell.centerX() + w / 2 - total else cell.centerX() - w / 2).coerceIn(gapX, maxOf(gapX, width - gapX - total))
        touch.popup = RectF(left, cell.top - rowHeight, left + total, cell.top)
        touch.picked = 0
        invalidate()
    }

    private fun popupCell(touch: Touch) = minOf(maxOf(keyWidth(), 34 * dp).coerceAtMost(48 * dp), (width - 2 * gapX) / touch.alternates.size)

    /** Which alternate a finger at ([x], [y]) is on: only sideways counts, until it goes well below the key. */
    private fun pickAt(touch: Touch, x: Float, y: Float): Int {
        val popup = touch.popup ?: return -1
        if (y > popup.bottom + 2 * rowHeight) return -1
        val i = ((x - popup.left) / popupCell(touch)).toInt().coerceIn(0, touch.alternates.size - 1)
        return if (touch.fromRight) touch.alternates.size - 1 - i else i
    }

    /** Keys to draw pressed: held now, or just released (so a quick tap still shows). */
    private val lit = HashMap<Key, Long>()

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                // The other hand brushing the keys mustn't type into the text being moved through.
                if (touches.values.any { it.sliding }) return true
                // Rollover: a new finger landed before the last one lifted. Type the held keys
                // now, so the letters come out in the order they were touched; and before finding
                // the new one, as typing can change the keys (a space turning on capitals).
                touches.values.filter { !it.typed && !it.key.repeats }.forEach { it.typed = true; finish(it) }
                val key = keyAt(e.getX(i), e.getY(i)) ?: return true
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                val touch = Touch(key).apply { x = e.getX(i); y = e.getY(i); time = e.eventTime }
                if (onGlide != null && key.letter != null) touch.path = Path().apply { add(e.getX(i), e.getY(i), e.eventTime) }
                touches[e.getPointerId(i)] = touch
                lit[key] = Long.MAX_VALUE
                if (key.repeats) {
                    touch.typed = true
                    key.onPress()
                    repeating = key
                    handler.removeCallbacks(repeater)
                    handler.postDelayed(repeater, REPEAT_AFTER_MS)
                }
                handler.removeCallbacks(holdUp)
                holding = touch.takeIf { key.alternates.isNotEmpty() || key.onHold != null || key.slider != null }
                if (holding != null) handler.postDelayed(holdUp, HOLD_MS)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) follow(e, i)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                follow(e, e.actionIndex)
                val touch = touches.remove(e.getPointerId(e.actionIndex)) ?: return true
                if (touch.key.repeats) stopRepeating()
                else if (!touch.typed) finish(touch)
                if (holding === touch) holding = null
                if (touch.gliding) invalidate() else release(touch.key)
            }
            MotionEvent.ACTION_CANCEL -> {
                // The system took the gesture (e.g. a system swipe): type nothing that wasn't already.
                touches.values.forEach { release(it.key); if (it.sliding) it.key.slider?.end() }
                touches.clear()
                holding = null
                stopRepeating()
            }
        }
        return true
    }

    /** Adds finger [i]'s latest movement to its path, and decides whether it's swiping a word. */
    private fun follow(e: MotionEvent, i: Int) {
        val touch = touches[e.getPointerId(i)] ?: return
        if (touch.sliding) slide(touch, e.getX(i), e.getY(i), e.eventTime)
        touch.x = e.getX(i); touch.y = e.getY(i); touch.time = e.eventTime
        if (touch.popup != null) {
            val picked = pickAt(touch, e.getX(i), e.getY(i))
            if (picked != touch.picked) { touch.picked = picked; invalidate() }
            return
        }
        val path = touch.path ?: return
        if (touch.typed) return
        for (h in 0 until e.historySize) path.add(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalEventTime(h))
        path.add(e.getX(i), e.getY(i), e.eventTime)
        if (!touch.gliding) {
            // Fast typing drags fingers a little: a swipe has to reach another key, and go further
            // still right after a tap.
            val far = (if (e.eventTime - lastTapped < TYPING_MS) GLIDE_FAR_TYPING else GLIDE_FAR) * keyWidth()
            if (kotlin.math.hypot(path.x.last() - path.x[0], path.y.last() - path.y[0]) < far || keyAt(path.x.last(), path.y.last()) === touch.key) return
            touch.gliding = true
            if (holding === touch) holding = null
            lit.remove(touch.key)
        }
        invalidate()
    }

    /** A finger that holds a key with a [Slider] got to ([x], [y]): a step for every so far, more of them the faster it goes. */
    private fun slide(touch: Touch, x: Float, y: Float, time: Long) {
        val slider = touch.key.slider ?: return
        val dx = (x - touch.x) / dp
        val speed = kotlin.math.abs(dx) / (time - touch.time).coerceAtLeast(1)
        touch.restX += dx * (1 + (speed * 1.5f).coerceAtMost(2f))
        touch.restY += (y - touch.y) / dp
        val right = (touch.restX / SLIDE_X).toInt()
        val down = (touch.restY / SLIDE_Y).toInt()
        // One direction at a time: a finger never goes quite straight.
        if (right != 0) { touch.restX -= right * SLIDE_X; touch.restY = 0f; touch.slid = true; slider.move(right, 0) }
        else if (down != 0) { touch.restY -= down * SLIDE_Y; touch.restX = 0f; touch.slid = true; slider.move(0, down) }
    }

    /** A finger is done: type its key, or report the word it swiped. */
    private fun finish(touch: Touch) {
        if (touch.sliding) {
            touch.sliding = false
            touch.key.slider?.end()
            invalidate()
            if (touch.slid) return
        }
        if (touch.popup != null) {
            touch.popup = null
            invalidate()
            touch.alternates.getOrNull(touch.picked)?.let { touch.key.onAlternate?.invoke(it) }
            return
        }
        val path = touch.path
        val glide = onGlide
        if (!touch.gliding || path == null || glide == null) {
            lastTapped = SystemClock.uptimeMillis()
            touch.key.onPress()
            return
        }
        val unit = keyWidth()
        val lx = FloatArray(GlideLexicon.KEYS) { UNREACHABLE }
        val ly = FloatArray(GlideLexicon.KEYS) { UNREACHABLE }
        rows.forEachIndexed { r, row ->
            row.keys.forEachIndexed { k, key ->
                key.letter?.let { lx[it - 'a'] = cells[r][k].centerX() / unit; ly[it - 'a'] = cells[r][k].centerY() / unit }
            }
        }
        glide(FloatArray(path.x.size) { path.x[it] / unit }, FloatArray(path.y.size) { path.y[it] / unit }, GlideLayout(lx, ly))
    }

    /** One letter key's width. */
    private fun keyWidth(): Float = cells.firstOrNull()?.firstOrNull()?.width()?.takeIf { it > 0 } ?: (40 * dp)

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
        holding = null
        touches.values.forEach { if (it.sliding) it.key.slider?.end() }
        touches.clear()
        super.onDetachedFromWindow()
    }

    // ---- Drawing ----------------------------------------------------------------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val shape = RectF()
    private val icons = HashMap<Int, Drawable>()

    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }

    /** The swiping finger's recent path, thinning towards its tail. */
    private fun drawTrail(canvas: Canvas, path: Path, now: Long) {
        // Drawn solid on its own layer, so overlapping pieces don't show through each other.
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), 170)
        trail.color = palette.accent
        for (i in path.x.size - 1 downTo 1) {
            val fresh = 1f - (now - path.t[i]) / TRAIL_MS
            if (fresh <= 0f) break
            trail.strokeWidth = (1 + 7 * fresh) * dp
            canvas.drawLine(path.x[i - 1], path.y[i - 1], path.x[i], path.y[i], trail)
        }
        canvas.restoreToCount(layer)
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        lit.entries.removeAll { it.value < now }
        val sliding = touches.values.any { it.sliding }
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
                if (sliding) return@forEachIndexed // blank keys: a touchpad now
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
                    text.textSize = minOf(sp(if (key.small) 14f else if (key.big) 25f else 21f), rowHeight * 0.5f)
                    text.typeface = if (key.small) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    val baseline = shape.centerY() - (text.descent() + text.ascent()) / 2 - if (key.sub != null) 6 * dp else 0f
                    canvas.drawText(key.label, shape.centerX(), baseline, text)
                    if (key.hint != null) {
                        text.textSize = minOf(sp(10.5f), rowHeight * 0.24f)
                        text.typeface = Typeface.DEFAULT
                        text.color = palette.textDim
                        canvas.drawText(key.hint, shape.right - 8 * dp, shape.top + 2.5f * dp - text.ascent(), text)
                    }
                    if (!key.sub.isNullOrEmpty()) {
                        text.textSize = sp(10.5f)
                        text.typeface = Typeface.DEFAULT_BOLD
                        text.alpha = 170
                        canvas.drawText(key.sub, shape.centerX(), shape.bottom - 6 * dp, text)
                        text.alpha = 255
                    }
                }
            }
        }
        touches.values.forEach { t ->
            if (t.gliding && !t.typed) t.path?.let { drawTrail(canvas, it, now) }
            if (!t.typed) t.popup?.let { drawPopup(canvas, t, it) }
        }
    }

    /** The alternates. For the top row this is over the strip, outside this view: its parent mustn't clip it. */
    private fun drawPopup(canvas: Canvas, touch: Touch, popup: RectF) {
        fill.color = palette.keySpecial
        fill.setShadowLayer(6 * dp, 0f, 2 * dp, 0x55000000)
        canvas.drawRoundRect(popup, radius, radius, fill)
        fill.clearShadowLayer()
        val w = popupCell(touch)
        touch.alternates.forEachIndexed { i, s ->
            val left = popup.left + w * if (touch.fromRight) touch.alternates.size - 1 - i else i
            shape.set(left + 2 * dp, popup.top + 3 * dp, left + w - 2 * dp, popup.bottom - 3 * dp)
            val on = i == touch.picked
            if (on) { fill.color = palette.accent; canvas.drawRoundRect(shape, radius, radius, fill) }
            text.color = if (on) palette.onAccent else palette.text
            text.textSize = minOf(sp(21f), rowHeight * 0.5f)
            text.typeface = Typeface.DEFAULT
            canvas.drawText(s, shape.centerX(), shape.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    companion object {
        /** How long a key is held before it offers its alternates. */
        private const val HOLD_MS = 350L
        private const val MAX_ALTERNATES = 9
        /** Widths in dp: a number pad at its widest, a key of a split keyboard, and the least space between its halves. */
        private const val COMPACT_WIDTH = 440
        private const val SPLIT_KEY = 56
        private const val SPLIT_GAP = 40
        private const val REPEAT_AFTER_MS = 400L
        private const val REPEAT_EVERY_MS = 60L
        private const val PRESS_FLASH_MS = 80L
        /** How far a finger must travel, in key widths, to be swiping a word: normally, and within [TYPING_MS] of a tap. */
        private const val GLIDE_FAR = 0.75f
        private const val GLIDE_FAR_TYPING = 1.3f
        private const val TYPING_MS = 250L
        /** How far a held space bar slides for one step of the cursor, in dp: a character, and a line. */
        private const val SLIDE_X = 9f
        private const val SLIDE_Y = 22f
        private const val TRAIL_MS = 600f
        private const val UNREACHABLE = 1000f
    }
}
