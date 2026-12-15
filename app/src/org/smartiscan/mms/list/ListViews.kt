package org.smartiscan.mms.list

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.contacts.common.setWeight
import org.smartiscan.mms.data.ConvRow
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.ui.Fonts

/** Three segments 全部 / 通知 / 个人, 350 x 120 each (spec-a 2.1, CAP-01: selected segment grey, white bold text). */
class TabGroup(ctx: Context, labels: List<CharSequence>, private val onSelect: (Int) -> Unit) : FrameLayout(ctx) {
    private val tvs = ArrayList<TextView>()
    var selected = 0
        set(v) { field = v; refresh() }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFD8D8D8.toInt(); strokeWidth = ctx.cpxF(2f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0B0B0.toInt() }
    private val white = Paint().apply { color = Color.WHITE }

    init {
        setWillNotDraw(false)
        setBackgroundColor(Color.WHITE)
        val box = android.widget.LinearLayout(ctx)
        addView(box, LayoutParams(-1, -1).apply { leftMargin = ctx.cpx(15f); rightMargin = ctx.cpx(15f); topMargin = ctx.cpx(22f); bottomMargin = ctx.cpx(22f) })
        labels.forEachIndexed { i, s ->
            val t = Ui.text(ctx, s, 37.5f, 0xCC000000.toInt()).apply { gravity = Gravity.CENTER; setWeight(Fonts.WEIGHT_MEDIUM) }
            tvs += t
            box.addView(t, android.widget.LinearLayout.LayoutParams(0, -1, 1f))
            t.setOnClickListener { if (selected != i) { selected = i; onSelect(i) } }
        }
        refresh()
    }

    private fun refresh() {
        tvs.forEachIndexed { i, t -> t.setTextColor(if (i == selected) Color.WHITE else 0xCC000000.toInt()) }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val l = context.cpxF(15f); val r = width - l
        val t = context.cpxF(22f); val b = height - t
        val rad = context.cpxF(14f)
        val third = (r - l) / 3
        val rect = android.graphics.RectF(l, t, r, b)
        c.drawRoundRect(rect, rad, rad, white)
        val sel = android.graphics.RectF(l + third * selected, t, l + third * (selected + 1), b)
        c.save(); c.clipRect(sel)
        c.drawRoundRect(if (selected == 0) rect.let { android.graphics.RectF(l, t, l + third + rad * 2, b) } else if (selected == 2) android.graphics.RectF(r - third - rad * 2, t, r, b) else sel, if (selected == 1) 0f else rad, if (selected == 1) 0f else rad, fill)
        c.restore()
        c.drawRoundRect(rect, rad, rad, stroke)
        c.drawLine(l + third, t, l + third, b, stroke)
        c.drawLine(l + third * 2, t, l + third * 2, b, stroke)
    }
}

/** The fake search bar: grey pill with a magnifier (spec-a 2.1, 120 high). */
class SearchFake(ctx: Context, hint: CharSequence?) : FrameLayout(ctx) {
    init {
        setBackgroundColor(Color.WHITE)
        // A11 search_bar_bg_fake already has the magnifier in the bitmap: draw ours only for the code fallback
        val themed = ctx.mmsDrawable("search.bg_fake")
        val pill = FrameLayout(ctx).apply {
            background = themed ?: org.smartiscan.mms.ui.round(0xFFF5F5F5.toInt(), ctx.cpxF(38f), ctx.cpx(2f), 0xFFE4E4E4.toInt())
        }
        addView(pill, LayoutParams(-1, -1).apply { leftMargin = ctx.cpx(15f); rightMargin = ctx.cpx(15f); topMargin = ctx.cpx(22f); bottomMargin = ctx.cpx(22f) })
        if (themed == null) pill.addView(ImageView(ctx).apply { setImageDrawable(CGlyph(CGlyph.Kind.SEARCH, 0xFF8A8A8A.toInt())) },
            LayoutParams(ctx.cpx(48f), ctx.cpx(48f), Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(25f) })
        if (hint != null) pill.addView(Ui.text(ctx, hint, 40f, MC.HINT), LayoutParams(-2, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(90f) })
        isClickable = true
    }
}

/** One conversation row, 150 high (spec-a 2.2). Press = blue background, white text. */
class ConversationRowView(ctx: Context) : ViewGroup(ctx) {
    val avatar = org.smartiscan.mms.ui.SmallAvatar(ctx, 95f)
    val check = CheckCircle(ctx)
    val name = Ui.text(ctx, null, 40f, MC.NAME).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    val date = Ui.text(ctx, null, 33.75f, MC.DATE).apply { setSingleLine() }
    val subject = Ui.text(ctx, null, 33.75f, MC.SUBJECT).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    val draft = Ui.text(ctx, null, 33.75f, MC.DRAFT).apply { setSingleLine() }
    val star = ImageView(ctx)
    val divLine = View(ctx).apply { setBackgroundColor(0xFFE0E0E0.toInt()) }
    val dot = ImageView(ctx)
    val arrow = ImageView(ctx)
    private val line = Paint().apply { color = 0xFFEAEAEA.toInt() }
    var editing = false
    var showDivider = true
    private var rowPressed = false
    /** Kept pressed (blue) while the long press menu is open (spec-a 2.5). */
    var hold = false
        set(v) { field = v; rowPressed = v || isPressed; applyColors() }

    init {
        layoutParams = android.widget.AbsListView.LayoutParams(-1, ctx.cpx(150f))
        setBackgroundColor(Color.WHITE)
        setWillNotDraw(false)
        star.setImageDrawable(ctx.mmsDrawable("conv.favorite") ?: CGlyph(CGlyph.Kind.STAR, 0xFFF2B600.toInt()))
        arrow.setImageDrawable(ctx.mmsDrawable("conv.arrow") ?: CGlyph(CGlyph.Kind.CHEVRON, 0xFFB2B2B2.toInt()))
        dot.setImageDrawable(ctx.mmsDrawable("conv.status_red") ?: org.smartiscan.mms.ui.round(0xFFD44D44.toInt(), 100f))
        for (v in listOf(avatar, name, date, subject, draft, star, divLine, dot, arrow, check)) addView(v)
        check.visibility = GONE
    }

    fun bind(r: ConvRow, text: CharSequence, dateText: CharSequence) {
        avatar.bind(r.name, r.photoUri)
        name.text = r.name
        date.text = dateText
        subject.text = text
        draft.text = if (r.draft != null) context.getString(org.smartiscan.mms.R.string.has_draft) else ""
        draft.visibility = if (r.draft != null) VISIBLE else GONE
        star.visibility = if (r.favorite) VISIBLE else GONE
        divLine.visibility = if (r.favorite) VISIBLE else GONE
        dot.visibility = if (r.unread) VISIBLE else GONE
        name.setWeight(if (r.unread) Fonts.WEIGHT_BOLD else Fonts.WEIGHT_REGULAR)
        applyColors()
    }

    fun setEditing(on: Boolean, selected: Boolean) {
        editing = on
        check.visibility = if (on) VISIBLE else GONE
        check.checked = selected
        requestLayout()
    }

    private fun applyColors() {
        name.setTextColor(if (rowPressed) Color.WHITE else MC.NAME)
        date.setTextColor(if (rowPressed) Color.WHITE else MC.DATE)
        subject.setTextColor(if (rowPressed) Color.WHITE else MC.SUBJECT)
        setBackgroundColor(if (rowPressed) MC.PRESSED else Color.WHITE)
    }

    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); rowPressed = pressed || hold; applyColors() }
    override fun dispatchSetPressed(pressed: Boolean) {}

    override fun onMeasure(wm: Int, hm: Int) {
        val c = context
        val w = MeasureSpec.getSize(wm)
        setMeasuredDimension(w, c.cpx(150f))
        val shift = if (editing) c.cpx(105f) else 0
        fun ex(v: View, ww: Int, hh: Int) = v.measure(MeasureSpec.makeMeasureSpec(ww, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(hh, MeasureSpec.EXACTLY))
        fun at(v: View, ww: Int) = v.measure(MeasureSpec.makeMeasureSpec(ww, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(c.cpx(60f), MeasureSpec.AT_MOST))
        avatar.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        ex(check, c.cpx(90f), c.cpx(90f)); ex(star, c.cpx(30f), c.cpx(30f)); ex(divLine, c.cpx(2f), c.cpx(30f))
        ex(dot, c.cpx(30f), c.cpx(30f)); ex(arrow, c.cpx(15f), c.cpx(25f))
        at(date, c.cpx(300f)); at(draft, c.cpx(200f))
        val textLeft = c.cpx(188f) + shift
        at(name, w - textLeft - c.cpx(260f))
        at(subject, w - textLeft - c.cpx(110f) - (if (draft.visibility == VISIBLE) draft.measuredWidth + c.cpx(45f) else 0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val c = context
        val w = r - l
        val shift = if (editing) c.cpx(105f) else 0
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        put(check, c.cpx(8f), (c.cpx(150f) - check.measuredHeight) / 2)
        put(avatar, c.cpx(25f) + shift, c.cpx(27f))
        put(dot, c.cpx(120f) + shift, c.cpx(20f))
        val left = c.cpx(188f) + shift
        put(name, left, c.cpx(24f))
        put(subject, left, c.cpx(83f))
        put(draft, w - c.cpx(110f) - draft.measuredWidth, c.cpx(83f))
        put(arrow, w - c.cpx(45f), (c.cpx(150f) - arrow.measuredHeight) / 2)
        put(date, w - c.cpx(75f) - date.measuredWidth, c.cpx(29f))
        put(star, w - c.cpx(75f) - date.measuredWidth - c.cpx(20f) - divLine.measuredWidth - c.cpx(20f) - star.measuredWidth, c.cpx(33f))
        put(divLine, w - c.cpx(75f) - date.measuredWidth - c.cpx(20f) - divLine.measuredWidth, c.cpx(31f))
    }

    override fun onDraw(c: Canvas) {
        if (showDivider) c.drawRect(if (editing) 0f else context.cpxF(150f), height - 1f, width.toFloat(), height.toFloat(), line)
        // A11 left box edge (conversation_list_item_left_box_width 150)
        if (!editing) c.drawRect(context.cpxF(150f) - 1f, 0f, context.cpxF(150f), height.toFloat(), line)
    }
}
