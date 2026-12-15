package org.smartiscan.mms.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF

/** Floating card menu of a long pressed conversation row (spec-a 2.5, A11 message_quickmenu_popup). */
class Popover(private val ctx: Context) {
    class Item(val text: CharSequence, val themeKey: String, val kind: CGlyph.Kind, val color: Int = 0xFF8A8A8A.toInt(), val action: () -> Unit)

    private var window: PopupWindow? = null

    /** [rowTop] / [rowBottom] in screen px of the pressed row, [screenH] its parent's height. */
    fun show(anchor: View, items: List<Item>, rowTop: Int, rowBottom: Int, onDismiss: () -> Unit) {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        items.forEachIndexed { i, it ->
            if (i > 0) col.addView(Ui.line(ctx, 0xFFEBEBEB.toInt(), 2f))
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; isClickable = true
                setPadding(ctx.cpx(30f), 0, ctx.cpx(30f), 0)
                val ic = Ui.glyph(ctx, "menu." + it.themeKey, it.kind, it.color, 22f)
                addView(ic, LinearLayout.LayoutParams(ctx.cpx(90f), ctx.cpx(90f)))
                val t = Ui.text(ctx, it.text, 40f, 0x99000000.toInt())
                addView(t, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = ctx.cpx(20f) })
                setOnClickListener { _ -> window?.dismiss(); it.action() }
            }
            row.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> v.setBackgroundColor(0xFFEFEFEF.toInt())
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.setBackgroundColor(Color.TRANSPARENT)
                }
                false
            }
            col.addView(row, LinearLayout.LayoutParams(-1, ctx.cpx(105f)))
        }
        val card = FrameLayout(ctx).apply {
            background = round(Color.WHITE, ctx.cpxF(24f)); clipToOutline = true; outlineProvider = ViewOutlineProvider.BACKGROUND
            elevation = ctx.cpxF(16f); addView(col)
        }
        val holder = FrameLayout(ctx).apply { setPadding(ctx.cpx(30f), ctx.cpx(20f), ctx.cpx(30f), ctx.cpx(40f)); addView(card) }
        val w = ctx.cpx(510f)
        val h = ctx.cpx(105f) * items.size + ctx.cpx(60f)
        val pw = PopupWindow(holder, w, h, true)
        pw.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pw.isOutsideTouchable = true
        pw.setOnDismissListener { onDismiss() }
        window = pw
        val screenH = anchor.rootView.height
        val below = rowBottom + h < screenH - ctx.cpx(100f)
        val y = if (below) rowBottom - ctx.cpx(20f) else rowTop - h + ctx.cpx(40f)
        pw.showAtLocation(anchor.rootView, Gravity.TOP or Gravity.START, ctx.cpx(380f), y)
    }

    fun dismiss() { window?.dismiss() }
}
