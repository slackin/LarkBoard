package dev.lark.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView

/** The emoji on offer (`assets/emoji.txt`, built by tools/make_emoji.py), less those this phone can't draw. */
class EmojiList(val groups: List<Group>) {
    class Group(val name: String, val emoji: List<Emoji>)
    class Emoji(val text: String, /** Words to find it by, its name first. */ val words: List<String>, /** Light to dark; empty for most. */ val tones: List<String>)

    /** The emoji every word of [query] fits, best first: the name before the keywords, whole words before beginnings. */
    fun find(query: String, count: Int = 40): List<Emoji> {
        val asked = (if (Lang.portuguese) PortugueseWords.plain(query) else query.lowercase()).split(' ').filter { it.isNotEmpty() }
        if (asked.isEmpty()) return emptyList()
        val found = ArrayList<Pair<Int, Emoji>>()
        for (g in groups) for (e in g.emoji) {
            var cost = 0
            val fits = asked.all { a ->
                val whole = e.words.indexOf(a)
                val at = if (whole >= 0) whole else e.words.indexOfFirst { it.startsWith(a) }
                cost += at + if (whole >= 0) 0 else 3
                at >= 0
            }
            if (fits) found += cost to e
        }
        return found.sortedBy { it.first }.take(count).map { it.second }
    }

    companion object {
        fun parse(lines: Sequence<String>, drawable: (String) -> Boolean): EmojiList {
            val groups = ArrayList<Pair<String, ArrayList<Emoji>>>()
            for (line in lines) {
                val parts = line.split('\t')
                if (parts.size < 3) { if (line.startsWith("#")) groups += line.drop(1) to ArrayList(); continue }
                if (drawable(parts[0])) groups.last().second += Emoji(parts[0], parts[1].split(' '), parts[2].split(' ').filter { it.isNotEmpty() })
            }
            return EmojiList(groups.map { Group(it.first, it.second) })
        }

        /** Reads the list; slow enough to do off the main thread. */
        fun load(context: Context): EmojiList {
            val paint = Paint()
            return context.assets.open(if (Lang.portuguese) "emoji_pt.txt" else "emoji.txt").bufferedReader().useLines { lines -> parse(lines) { paint.hasGlyph(it) } }
        }
    }
}

/** The emoji used lately and the skin tone last picked. Kept on the phone only. */
class EmojiMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("emoji", Context.MODE_PRIVATE)

    val recent: List<String> get() = prefs.getString("recent", "").orEmpty().split(' ').filter { it.isNotEmpty() }

    /** 0 (light) to 4 (dark), or -1 for the yellow ones. */
    var tone: Int
        get() = prefs.getInt("tone", -1)
        set(value) = prefs.edit().putInt("tone", value).apply()

    fun used(emoji: String) = prefs.edit().putString("recent", (listOf(emoji) + recent.filter { it != emoji }).take(KEEP).joinToString(" ")).apply()

    /** [e] in the skin tone picked last. */
    fun toned(e: EmojiList.Emoji): String = e.tones.getOrNull(tone) ?: e.text

    private companion object { const val KEEP = 40 }
}

/**
 * The emoji page, shown in place of the keys and as tall: groups along the top, the emoji to scroll
 * through, and a row with the way back, search and delete.
 */
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context, private val palette: KeyboardPalette, private val memory: EmojiMemory,
    private val onPick: (String) -> Unit, onLetters: () -> Unit, onSearch: () -> Unit, onDelete: () -> Unit,
) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** A line of the list: a group's title, or as many emoji as fit. */
    private class Line(val title: String?, val emoji: List<EmojiList.Emoji>)

    private var list: EmojiList? = null
    private var lines: List<Line> = emptyList()
    private var starts: List<Int> = emptyList()
    private var columns = 0
    private var popup: PopupWindow? = null
    private val tabs = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val grid = ListView(context).apply {
        divider = null
        selector = GradientDrawable()
        isVerticalScrollBarEnabled = false
        isFocusable = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(i: Int) = lines[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (lines[i].title != null) 0 else 1
        override fun areAllItemsEnabled() = false
        override fun isEnabled(i: Int) = false
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val line = lines[i]
            if (line.title != null) return (old as? TextView ?: TextView(context).apply {
                setTextColor(palette.textDim)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(dp(8), dp(6), 0, dp(2))
            }).apply { text = line.title }
            val row = (old as? LinearLayout)?.takeIf { it.childCount == columns } ?: LinearLayout(context).apply {
                repeat(columns) { addView(cell(), LayoutParams(0, dp(CELL), 1f)) }
            }
            for (c in 0 until columns) fill(row.getChildAt(c) as TextView, line.emoji.getOrNull(c))
            return row
        }
    }

    init {
        orientation = VERTICAL
        addView(tabs, LayoutParams(LayoutParams.MATCH_PARENT, dp(36)))
        grid.adapter = adapter
        grid.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, state: Int) = Unit
            override fun onScroll(view: AbsListView?, first: Int, visible: Int, total: Int) = markTab(first)
        })
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        val bottom = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        fun button(label: String?, icon: Int, description: String) = (if (label != null) TextView(context).apply {
            text = label
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        } else ImageView(context).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(palette.text)
            scaleType = ImageView.ScaleType.CENTER
        }).apply { background = pressable(palette.keySpecial); contentDescription = description; isFocusable = false }
        fun place(view: View, weight: Float) = bottom.addView(view, LayoutParams(0, dp(40), weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        place(button("ABC", 0, tr("Letters")).apply { setOnClickListener { tap(it); onLetters() } }, 1.5f)
        place(button(tr("Search emoji"), 0, tr("Search emoji")).apply {
            background = pressable(palette.key)
            (this as TextView).setTextColor(palette.textDim)
            setOnClickListener { tap(it); onSearch() }
        }, 5f)
        place(button(null, R.drawable.ic_backspace, tr("Delete")).apply { repeatWhileHeld(this, onDelete) }, 1.5f)
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, dp(46)))
    }

    /** Shows [all], with the latest used on top. Called each time the page opens, not while it's in use: nothing moves under the finger. */
    fun show(all: EmojiList) {
        list = all
        arrange()
        grid.setSelection(0)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) post { arrange() }
    }

    private fun arrange() {
        val all = list ?: return
        if (width == 0) return
        columns = (width / dp(CELL)).coerceAtLeast(6)
        val byText = HashMap<String, EmojiList.Emoji>()
        for (g in all.groups) for (e in g.emoji) byText[e.text] = e
        // As it was sent, with its skin tone; holding it offers the others only from its own group.
        val recent = memory.recent.take(columns * 3).map { byText[it]?.takeIf { e -> e.tones.isEmpty() } ?: EmojiList.Emoji(it, listOf("recent"), emptyList()) }
        val shown = (if (recent.isEmpty()) emptyList() else listOf(EmojiList.Group("Recent", recent))) + all.groups.filter { it.emoji.isNotEmpty() }
        val out = ArrayList<Line>()
        starts = shown.map { g ->
            out.size.also {
                out += Line(tr(g.name), emptyList())
                g.emoji.chunked(columns).forEach { out += Line(null, it) }
            }
        }
        lines = out
        adapter.notifyDataSetChanged()
        tabs.removeAllViews()
        shown.forEachIndexed { i, g ->
            tabs.addView(TextView(context).apply {
                text = ICONS[g.name] ?: g.emoji.first().text
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f)
                setTextColor(palette.text)
                contentDescription = tr(g.name)
                isFocusable = false
                setOnClickListener { tap(it); grid.setSelection(starts[i]) }
            }, LayoutParams(0, dp(32), 1f))
        }
        markedTab = -1
        markTab(grid.firstVisiblePosition)
    }

    private var markedTab = -1
    private fun markTab(line: Int) {
        val now = starts.indexOfLast { it <= line }
        if (now == markedTab) return
        markedTab = now
        for (i in 0 until tabs.childCount) {
            tabs.getChildAt(i).background = pressable(if (i == now) palette.accentContainer else Color.TRANSPARENT)
            tabs.getChildAt(i).alpha = if (i == now) 1f else 0.75f
        }
    }

    private fun cell() = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 27f)
        setTextColor(palette.text)
        background = pressable(Color.TRANSPARENT)
        isFocusable = false
    }

    private fun fill(view: TextView, e: EmojiList.Emoji?) {
        view.text = e?.let { memory.toned(it) }.orEmpty()
        view.contentDescription = e?.words?.first()
        view.isClickable = e != null
        view.setOnClickListener(if (e == null) null else View.OnClickListener { tap(it); onPick(view.text.toString()) })
        view.setOnLongClickListener(if (e == null || e.tones.isEmpty()) null else View.OnLongClickListener { offerTones(view, e); true })
        view.isLongClickable = e != null && e.tones.isNotEmpty()
    }

    /** The emoji in each skin tone. The one picked becomes how all of them show. */
    private fun offerTones(anchor: View, e: EmojiList.Emoji) {
        popup?.dismiss()
        val row = LinearLayout(context).apply {
            background = GradientDrawable().apply { setColor(palette.keySpecial); cornerRadius = dp(12).toFloat() }
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val window = PopupWindow(row, LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { isOutsideTouchable = true; elevation = dp(6).toFloat() }
        (listOf(e.text) + e.tones).forEachIndexed { i, toned ->
            row.addView(cell().apply {
                text = toned
                setOnClickListener {
                    tap(it)
                    memory.tone = i - 1
                    window.dismiss()
                    adapter.notifyDataSetChanged()
                    onPick(toned)
                }
            }, LayoutParams(dp(CELL), dp(CELL)))
        }
        popup = window
        window.showAsDropDown(anchor, 0, -anchor.height - dp(CELL + 12))
    }

    fun closePopup() { popup?.dismiss(); popup = null }

    override fun onDetachedFromWindow() { closePopup(); super.onDetachedFromWindow() }

    @SuppressLint("ClickableViewAccessibility")
    private fun repeatWhileHeld(view: View, action: () -> Unit) {
        val handler = Handler(Looper.getMainLooper())
        val again = object : Runnable { override fun run() { action(); handler.postDelayed(this, 60) } }
        view.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { tap(v); v.isPressed = true; action(); handler.postDelayed(again, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; handler.removeCallbacks(again) }
            }
            true
        }
    }

    private fun tap(v: View) { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    private fun pressable(color: Int): RippleDrawable {
        fun shape(c: Int) = GradientDrawable().apply { setColor(c); cornerRadius = dp(10).toFloat() }
        return RippleDrawable(android.content.res.ColorStateList.valueOf(palette.ripple), if (color == Color.TRANSPARENT) null else shape(color), shape(Color.WHITE))
    }

    private companion object {
        /** An emoji's place in the grid, in dp. */
        const val CELL = 42
        val ICONS = mapOf("Recent" to "🕘", "Smileys" to "😀", "People" to "👋", "Nature" to "🐻", "Food" to "🍔", "Travel" to "🚗",
            "Activities" to "⚽", "Objects" to "💡", "Symbols" to "❤️", "Flags" to "🏁")
    }
}
