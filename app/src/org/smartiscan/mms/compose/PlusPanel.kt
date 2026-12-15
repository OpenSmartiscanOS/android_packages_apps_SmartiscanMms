package org.smartiscan.mms.compose

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round

/** Horizontal pager with page snapping (no AndroidX ViewPager). */
class SnapPager(ctx: Context, private val onPage: (Int) -> Unit) : HorizontalScrollView(ctx) {
    val strip = LinearLayout(ctx)
    var page = 0
        private set
    private var downX = 0

    init { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(strip) }

    override fun fling(v: Int) {}

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); post { scrollTo(page * w, 0) } }

    /** Before the first layout: remember the page, [onSizeChanged] scrolls there. */
    fun preset(p: Int) { page = p; onPage(p); if (width > 0) scrollTo(p * width, 0) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) downX = scrollX
        val r = super.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
            val w = width.coerceAtLeast(1)
            val d = scrollX - downX
            val target = if (d > w / 6) page + 1 else if (d < -w / 6) page - 1 else page
            goTo(target.coerceIn(0, strip.childCount - 1), true)
        }
        return r
    }

    fun goTo(p: Int, smooth: Boolean) {
        page = p; onPage(p)
        if (smooth) smoothScrollTo(p * width, 0) else scrollTo(p * width, 0)
    }
}

/** The "+" panel (spec-a 3.3): emoji pages 5 x 3, page dots, four bottom cells. */
class PlusPanel(ctx: Context, private val host: Host) : LinearLayout(ctx) {
    interface Host {
        fun insertEmoji(s: String)
        fun pickMedia()
        fun quickReply()
        fun shareContact()
        fun backspace()
    }

    private val dots = LinearLayout(ctx).apply { gravity = Gravity.CENTER }
    private val pager = SnapPager(ctx) { p -> markDot(p) }
    private val dotViews = ArrayList<ImageView>()
    private var recentPage: LinearLayout? = null
    private val delRunner = object : Runnable {
        override fun run() { host.backspace(); Ui.main.postDelayed(this, 60) }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.WHITE)
        addView(Ui.line(ctx, 0xFFE6E6E6.toInt(), 2f))
        val top = FrameLayout(ctx)
        addView(top, LayoutParams(-1, ctx.cpx(497f)))
        top.addView(dots, FrameLayout.LayoutParams(-1, ctx.cpx(30f)).apply { topMargin = ctx.cpx(30f) })
        top.addView(pager, FrameLayout.LayoutParams(-1, -1).apply { topMargin = ctx.cpx(60f) })
        val pages = listOf(recent()) + fixedPages.map { page(it) }
        for ((i, p) in pages.withIndex()) {
            pager.strip.addView(p, LayoutParams(Design1080(ctx), -1))
            dots.addView(dot(i).also { dotViews += it }, LayoutParams(ctx.cpx(30f), ctx.cpx(30f)).apply { marginStart = ctx.cpx(6f); marginEnd = ctx.cpx(6f) })
        }
        markDot(0)
        pager.preset(1)
        addView(bottom(), LayoutParams(-1, ctx.cpx(133f)))
    }

    private fun Design1080(ctx: Context) = org.smartiscan.ui.Design.shortSide(ctx)

    private fun dot(i: Int): ImageView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER
        if (i == 0) setImageDrawable(context.mmsDrawable("panel.recent") ?: CGlyph(CGlyph.Kind.CLOCK, 0xFFCFCFCF.toInt()))
        else setImageDrawable(round(0xFFD8D8D8.toInt(), 100f).apply { setSize(context.cpx(16f), context.cpx(16f)) })
    }

    private fun markDot(p: Int) {
        dotViews.forEachIndexed { i, v ->
            val sel = i == p
            if (i == 0) v.setImageDrawable(context.mmsDrawable(if (sel) "panel.recent_hi" else "panel.recent") ?: CGlyph(CGlyph.Kind.CLOCK, if (sel) 0xFF757575.toInt() else 0xFFCFCFCF.toInt()))
            else v.setImageDrawable(context.mmsDrawable(if (sel) "panel.indicator_hi" else "panel.indicator") ?: round(if (sel) 0xFF757575.toInt() else 0xFFD8D8D8.toInt(), 100f).apply { setSize(context.cpx(16f), context.cpx(16f)) })
        }
    }

    private fun cell(s: String): TextView = Ui.text(context, s, 67.5f, Color.BLACK).apply {
        gravity = Gravity.CENTER; isClickable = true
        setOnClickListener { if (s.isNotEmpty()) { host.insertEmoji(s); noteRecent(s) } }
    }

    private fun grid(items: List<String>): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL; setPadding(context.cpx(30f), 0, context.cpx(30f), 0)
        for (r in 0 until 3) addView(LinearLayout(context).apply {
            for (c in 0 until 5) addView(cell(items.getOrElse(r * 5 + c) { "" }), LayoutParams(0, -1, 1f))
        }, LayoutParams(-1, context.cpx(141f)))
    }

    private fun recent(): LinearLayout = grid(recentList()).also { recentPage = it }

    private fun page(s: String) = grid(split(s))

    private fun recentList(): List<String> = Prefs.sp(context).getString(Prefs.RECENT_EMOJI, "").orEmpty().split(' ').filter { it.isNotEmpty() }.take(15)

    private fun noteRecent(s: String) {
        val l = (listOf(s) + recentList().filter { it != s }).take(15)
        Prefs.sp(context).edit().putString(Prefs.RECENT_EMOJI, l.joinToString(" ")).apply()
        val idx = pager.strip.indexOfChild(recentPage)
        val np = grid(l)
        pager.strip.removeViewAt(idx); recentPage = np
        pager.strip.addView(np, idx, LayoutParams(Design1080(context), -1))
    }

    private fun bottom(): View {
        val c = context
        val row = LinearLayout(c).apply { orientation = HORIZONTAL; setBackgroundColor(0xFFFAFAFA.toInt()) }
        fun cellView(w: Float, key: String, kind: CGlyph.Kind, label: Int, click: () -> Unit): View {
            val col = LinearLayout(c).apply { orientation = VERTICAL; gravity = Gravity.CENTER; isClickable = true; setOnClickListener { click() } }
            col.addView(Ui.glyph(c, key, kind, 0xFF8A8A8A.toInt(), 8f), LayoutParams(c.cpx(60f), c.cpx(60f)))
            col.addView(Ui.text(c, c.getString(label), 25f, MC.PANEL_TEXT), LayoutParams(-2, -2).apply { topMargin = c.cpx(6f) })
            row.addView(col, LayoutParams(c.cpx(w), -1))
            return col
        }
        cellView(294f, "panel.camera", CGlyph.Kind.VIDEO, R.string.panel_media) { host.pickMedia() }
        cellView(247f, "panel.quick_reply", CGlyph.Kind.MESSAGE, R.string.panel_quick) { host.quickReply() }
        cellView(247f, "panel.contact", CGlyph.Kind.PERSON, R.string.panel_contact) { host.shareContact() }
        val del = FrameLayout(c).apply { isClickable = true }
        del.addView(Ui.glyph(c, "panel.delete", CGlyph.Kind.CANCEL, 0xFF8A8A8A.toInt(), 8f), FrameLayout.LayoutParams(c.cpx(68f), c.cpx(45f), Gravity.CENTER))
        del.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { host.backspace(); Ui.main.postDelayed(delRunner, 400) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> Ui.main.removeCallbacks(delRunner)
            }
            true
        }
        row.addView(del, LayoutParams(c.cpx(292f), -1))
        return row
    }

    companion object {
        private fun split(s: String): List<String> {
            val out = ArrayList<String>()
            var i = 0
            while (i < s.length) { val cp = s.codePointAt(i); val n = Character.charCount(cp); out += s.substring(i, i + n); i += n }
            return out.map { if (it in setOf("\u263A", "\u2764", "\u270C", "\u261D")) it + "\uFE0F" else it }
        }
        val fixedPages = listOf(
            "😄😊😃☺😉😍😘😚😳😌😁😜😝😒😏",
            "😓😔😞😖😥😰😨😣😢😭😂😲😱😠😡",
            "😪😷👿👽💛💙💜💕💚❤💔💖💘✨🌟",
            "⭐💢🌙❕☔❔💤💨💦🎶🎵🔥💩👍👎",
            "👌👊✊✌👋✋👐👆👇👉👈🙌🙏☝👏",
            "💪🚶🏃👫💃👯🙆🙅💁🙇💏💑💆💇💅",
        )
    }
}
