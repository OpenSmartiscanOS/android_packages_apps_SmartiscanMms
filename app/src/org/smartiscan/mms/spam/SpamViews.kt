package org.smartiscan.mms.spam

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.SmallAvatar
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.round

/** Row of the black list: avatar, name, number, "intercepted N times" (spec B 8.5.5); a swipe to the left shows the delete button. */
class SwipeRow(ctx: Context, private val onDelete: () -> Unit) : FrameLayout(ctx) {
    val avatar = SmallAvatar(ctx, 95f)
    val name = Ui.text(ctx, null, 40f, MC.NAME).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    val sub = Ui.text(ctx, null, 33.75f, MC.SUBJECT).apply { setSingleLine() }
    val count = Ui.text(ctx, null, 33.75f, MC.DATE).apply { setSingleLine() }
    private val front = FrameLayout(ctx).apply { setBackgroundColor(Color.WHITE) }
    private val del = Ui.text(ctx, ctx.getString(org.smartiscan.mms.R.string.delete), 40f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER; setBackgroundColor(MC.RED); isClickable = true
    }
    private val reveal = ctx.cpx(180f)
    private var downX = 0f; private var downY = 0f; private var dragging = false
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    init {
        layoutParams = android.widget.AbsListView.LayoutParams(-1, ctx.cpx(150f))
        addView(del, LayoutParams(reveal, -1, Gravity.END))
        front.addView(avatar, LayoutParams(ctx.cpx(95f), ctx.cpx(95f), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(25f) })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(name); col.addView(sub, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.cpx(5f) })
        front.addView(col, LayoutParams(-1, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(188f); rightMargin = ctx.cpx(260f) })
        front.addView(count, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.cpx(30f) })
        addView(front, LayoutParams(-1, -1))
        del.setOnClickListener { close(); onDelete() }
    }

    fun bind(address: String, hits: Int, countText: String) {
        count.text = countText
        sub.text = Names.formatNumber(address)
        name.text = Names.formatNumber(address)
        avatar.bind(null, null)
        Thread {
            val p = Names.lookup(context, address)
            post { if (p.name != null) name.text = p.name; avatar.bind(p.name, p.photoUri) }
        }.start()
        close()
    }

    fun close() { front.translationX = 0f }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; dragging = false }
            MotionEvent.ACTION_MOVE -> if (!dragging && Math.abs(e.x - downX) > slop && Math.abs(e.x - downX) > Math.abs(e.y - downY) * 1.5f) {
                dragging = true; parent?.requestDisallowInterceptTouchEvent(true)
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (dragging) front.translationX = (e.x - downX).coerceIn(-reveal.toFloat(), 0f)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                front.animate().translationX(if (front.translationX < -reveal / 2f) -reveal.toFloat() else 0f).setDuration(150).start(); dragging = false
            } else if (e.actionMasked == MotionEvent.ACTION_UP) { if (front.translationX < -1f) front.animate().translationX(0f).setDuration(150).start() else performClick() }
            MotionEvent.ACTION_DOWN -> return true
        }
        return true
    }
}

/** Empty state: main text and sub text, centred (spec B 8.5.2, 8.5.5). */
fun emptyView(ctx: Context, main: CharSequence, sub: CharSequence?): View = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
    addView(Ui.text(ctx, main, 45f, 0x4D000000).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = ctx.cpx(137.5f); rightMargin = ctx.cpx(137.5f) })
    if (sub != null) addView(Ui.text(ctx, sub, 35f, 0x4D000000).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = ctx.cpx(75f); rightMargin = ctx.cpx(75f); topMargin = ctx.cpx(27.5f) })
}

/** Plain white row with a number (white list / keywords), optionally with a red delete mark at the left in edit mode. */
class TextRow(ctx: Context) : FrameLayout(ctx) {
    val text = Ui.text(ctx, null, 45f, MC.NAME).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    val mark = Ui.glyph(ctx, null, CGlyph.Kind.CANCEL, Color.WHITE, 10f).apply { background = round(MC.RED, ctx.cpxF(45f)); visibility = GONE }
    init {
        layoutParams = android.widget.AbsListView.LayoutParams(-1, ctx.cpx(135f))
        setBackgroundColor(Color.WHITE)
        addView(mark, LayoutParams(ctx.cpx(60f), ctx.cpx(60f), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(30f) })
        addView(text, LayoutParams(-1, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(45f); rightMargin = ctx.cpx(45f) })
    }
    fun setEditing(on: Boolean) {
        mark.visibility = if (on) VISIBLE else GONE
        (text.layoutParams as LayoutParams).leftMargin = context.cpx(if (on) 115f else 45f)
        text.requestLayout()
    }
    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); setBackgroundColor(if (pressed) 0xFFF0F0F0.toInt() else Color.WHITE) }
    override fun dispatchSetPressed(pressed: Boolean) {}
}
