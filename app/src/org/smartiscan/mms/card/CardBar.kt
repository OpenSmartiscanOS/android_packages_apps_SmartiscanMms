package org.smartiscan.mms.card

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.mms.R
import org.smartiscan.mms.data.Flags
import org.smartiscan.mms.parse.CardAction
import org.smartiscan.mms.parse.ParseResult
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round

/** What the conversation page knows about one received message after recognition (spec B 1.2, 3.5, 8.6). */
class Parsed(
    val result: ParseResult,
    /** Card mode (2) or text mode (1); fixed per message, kept in `card_state`. */
    var cardMode: Boolean,
    var calendarAdded: Boolean,
    /** The "intercept" button is offered (spec B 8.6). */
    var tdOffer: Boolean,
    var tdDone: Boolean = false,
) {
    /** Cards are on and the library found a card: the small switch icon is shown. */
    fun hasCard(ctx: Context): Boolean = result.card != null && Flags.cards(ctx)
    val code get() = result.code

    companion object {
        const val DEFAULT_CARD_CONF = 70
        const val MIN_CODE_HIGHLIGHT = 60
    }
}

/** Button strip under a text bubble (A11 click_layout, spec B 3.5): at most three rows of icon + text. */
class CardBar(ctx: Context) : LinearLayout(ctx) {
    class Row(val label: String, val iconKey: String?, val enabled: Boolean, val click: (TextView) -> Unit)

    init { orientation = VERTICAL }

    fun set(rows: List<Row>) {
        removeAllViews()
        val n = rows.take(3)
        n.forEachIndexed { i, r -> addView(row(r), LayoutParams(-2, context.cpx(100f)).apply { if (i > 0) topMargin = context.cpx(-2f) }) }
        visibility = if (n.isEmpty()) GONE else VISIBLE
    }

    private fun row(r: Row): TextView = Ui.text(context, r.label, 33.75f, if (r.enabled) 0xE6000000.toInt() else 0x33000000).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL; setSingleLine(); compoundDrawablePadding = context.cpx(15f)
        setPadding(context.cpx(30f), 0, context.cpx(30f), 0)
        background = round(0x0D000000, context.cpxF(18f))
        val d = r.iconKey?.let { context.mmsDrawable("card.bar.$it") }
        if (d != null) { d.setBounds(0, 0, context.cpx(40f), context.cpx(40f)); setCompoundDrawablesRelative(d, null, null, null) }
        isClickable = r.enabled
        if (r.enabled) setOnClickListener { r.click(this) }
    }

    companion object {
        fun iconFor(a: CardAction, type: String): String? = when (a.id) {
            "copy" -> if (type == "express") "express" else "copy"
            "call" -> "call"; "geo" -> "map"; "calendar" -> "calendar"; "url" -> "recharge"
            else -> null
        }
    }
}
