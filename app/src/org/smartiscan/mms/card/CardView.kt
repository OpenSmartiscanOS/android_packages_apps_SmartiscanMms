package org.smartiscan.mms.card

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.ContactsTheme
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.parse.CardAction
import org.smartiscan.mms.parse.CardInfo
import org.smartiscan.mms.parse.ParseResult
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.MenuDialog

/** Colours of the card parts (spec B 3.2); theme keys `app.mms.card.text.*`, defaults are the A11 values. */
object CardColors {
    fun primary(c: Context) = ContactsTheme.color(c, "app.mms.card.text.primary", 0xCC000000.toInt())
    fun secondary(c: Context) = ContactsTheme.color(c, "app.mms.card.text.secondary", 0x99000000.toInt())
    fun hint(c: Context) = ContactsTheme.color(c, "app.mms.card.text.hint", 0x4D000000)
    fun split(c: Context) = ContactsTheme.color(c, "app.mms.card.text.split", 0x14000000)
    fun accent(c: Context) = ContactsTheme.color(c, "app.mms.card.accent", 0xFF5079D9.toInt())
    fun alert(c: Context) = ContactsTheme.color(c, "app.mms.card.alert", 0xFFCC4339.toInt())
    const val DISABLED = 0x33000000
}

/**
 * A card message (spec B 1, 3, 4): a rounded white box of at most 750 px with a head, one or two body parts and
 * two buttons at the bottom, assembled from the A11 parts (101/506/508/509/503/507/505/613/progress/901).
 * Which parts a type uses is decided in [build] by the rules of spec B 4; the A11 originals came from cloud templates.
 */
class CardView(
    ctx: Context,
    private val parse: ParseResult,
    private val card: CardInfo,
    private val body: String,
    private val host: Host,
) : FrameLayout(ctx) {
    interface Host {
        fun toText()
        fun act(a: CardAction)
        fun copyCode()
        fun enabled(a: CardAction): Boolean
        fun calendarAdded(): Boolean
    }

    private val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private var headed = false
    private val sideL = ctx.cpx(62.5f)
    private val sideR = ctx.cpx(42.5f)

    init {
        val train = card.type == "train"
        val bg = ctx.mmsDrawable(if (train) "card.bg_train" else "card.bg")
        background = bg ?: round(Color.WHITE, ctx.cpxF(20f), ctx.cpx(1.67f).coerceAtLeast(1), 0x1A000000)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, ctx.cpxF(20f)) }
        }
        addView(col, LayoutParams(-1, -2))
        build()
        // the way back to the plain text: the small logo at the top right (A11 duoqu_right_logo)
        val logo = ToTextIcon(ctx, headed)
        logo.setOnClickListener { host.toText() }
        addView(logo, LayoutParams(ctx.cpx(92.5f), ctx.cpx(60f), Gravity.END or Gravity.TOP).apply { topMargin = ctx.cpx(if (headed) 20f else 15f); rightMargin = ctx.cpx(15f) })
    }

    // ---- small helpers ----

    private fun t(text: CharSequence?, px: Float, color: Int, bold: Boolean = false): TextView = Ui.text(context, text, px, color, bold)

    private fun add(v: View, lp: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)) { col.addView(v, lp) }

    private fun line(): View = View(context).apply { setBackgroundColor(CardColors.split(context)); layoutParams = LinearLayout.LayoutParams(-1, context.cpx(1.67f).coerceAtLeast(1)) }

    private fun s(id: Int) = context.getString(id)

    private fun part(): LinearLayout = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(sideL, 0, sideR, 0) }

    private fun f(k: String): String? = card.str(k)

    private fun money(v: String?): String? = v?.let { if (it.startsWith("¥") || it.startsWith("￥")) it else "¥$it" }

    // ---- parts ----

    /** 101: coloured head with the sender / company in white bold. */
    private fun head(title: String?) {
        if (title.isNullOrBlank()) return
        headed = true
        val c = ContactsTheme.color(context, "app.mms.card.head.${card.type}", 0xFF5079D9.toInt())
        val h = FrameLayout(context).apply { setBackgroundColor(c); minimumHeight = context.cpx(100f) }
        h.addView(t(title, 40f, Color.WHITE, true).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; maxWidth = context.cpx(480f) },
            LayoutParams(-2, -2, Gravity.CENTER).apply { topMargin = context.cpx(2.5f) })
        add(h, LinearLayout.LayoutParams(-1, -2))
    }

    /** Content text size by length (A11 ChannelContentUtil.needUpdateContTextSize; thresholds are ours, spec B 12-C5). */
    private fun bigSize(text: String): Float = when {
        text.length <= 8 -> 80f
        text.length <= 11 -> 64f
        text.length <= 15 -> 52f
        else -> 42f
    }

    /** 508: small grey title, big content, line below. */
    private fun twoText(title: String, content: String, copyable: Boolean = false) {
        val p = part()
        p.addView(t(title, 30f, CardColors.hint(context)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(37.5f) })
        val big = t(content, bigSize(content), CardColors.primary(context)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        p.addView(big, LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(35f); bottomMargin = context.cpx(35f) })
        add(p)
        add(line())
    }

    /** 506: label, big code (tap = copy), line, dot + original text. */
    private fun verification(label: String, code: String) {
        val p = part()
        p.addView(t(label, 30f, CardColors.hint(context)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(37.5f) })
        val big = t(code, bigSize(code), CardColors.primary(context)).apply { setSingleLine(); isClickable = true; setOnClickListener { host.copyCode() } }
        p.addView(big, LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(35f); bottomMargin = context.cpx(35f) })
        add(p)
        add(line())
        hint(body)
    }

    /** 509 (and the tail of 506): dot + original text, at most three lines. */
    private fun hint(text: String) {
        if (text.isBlank()) return
        val p = part()
        val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val dot = ImageView(context).apply { setImageDrawable(context.mmsDrawable("card.dot") ?: DotDrawable(CardColors.hint(context))) }
        r.addView(dot, LinearLayout.LayoutParams(context.cpx(15f), context.cpx(15f)).apply { topMargin = context.cpx(12.5f); rightMargin = context.cpx(10f) })
        r.addView(t(text, 25f, CardColors.hint(context)).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(0, -2, 1f))
        p.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(22.5f); bottomMargin = context.cpx(37.5f) })
        add(p)
    }

    /** 503: key / value rows, 4 shown, "more" expands to 8 (spec B 3.3). */
    private fun table(rows: List<Pair<String, String>>) {
        val use = rows.filter { it.second.isNotBlank() }.take(8)
        if (use.isEmpty()) return
        val p = part()
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun fill(n: Int) {
            box.removeAllViews()
            for ((k, v) in use.take(n)) {
                val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                r.addView(t(k, 30f, CardColors.hint(context)).apply { setSingleLine(); minWidth = context.cpx(100f) }, LinearLayout.LayoutParams(-2, -2))
                r.addView(t(v, 30f, CardColors.primary(context)).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = context.cpx(45f) })
                box.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.cpx(25f) })
            }
        }
        fill(minOf(4, use.size))
        p.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(30f) })
        if (use.size > 4) {
            val more = t(s(R.string.card_more), 28f, CardColors.accent(context)).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, context.cpx(20f)) }
            var open = false
            more.setOnClickListener { open = !open; fill(if (open) use.size else 4); more.text = s(if (open) R.string.card_less else R.string.card_more) }
            p.addView(more, LinearLayout.LayoutParams(-1, -2))
        }
        add(p)
    }

    /** 507: "number recognition", the caller (contact name when the number is known). */
    private fun call(number: String) {
        val p = part()
        p.addView(t(s(R.string.card_call_title), 30f, CardColors.hint(context)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(37.5f) })
        val big = t(Names.formatNumber(number), 80f, CardColors.primary(context)).apply { setSingleLine(); gravity = Gravity.CENTER; ellipsize = TextUtils.TruncateAt.END; minHeight = context.cpx(157.5f) }
        p.addView(big, LinearLayout.LayoutParams(-1, -2))
        add(p); add(line())
        Thread {
            val name = Names.lookup(context, number).name
            if (name != null) big.post { big.text = name; big.setDesignPx(if (name.length > 8) 50f else 80f) }
        }.start()
    }

    private fun fmtDate(ymd: String?): String? {
        val m = Regex("^([0-9]{4})-([0-9]{2})-([0-9]{2})$").find(ymd.orEmpty()) ?: return null
        return context.getString(R.string.card_md, m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }

    /** 505: flight number + state, the two cities, the two times with the plane between, the dates. */
    private fun air() {
        val p = part()
        val top = FrameLayout(context)
        top.addView(t(f("flight_no").orEmpty().ifEmpty { f("airline").orEmpty() }, 33.75f, CardColors.accent(context)), LayoutParams(-2, -2, Gravity.START))
        val st = f("state_text")
        if (st != null && f("state") != "plan") top.addView(t(st, 33.75f, CardColors.alert(context)).apply { setPadding(0, 0, context.cpx(150f), 0) }, LayoutParams(-2, -2, Gravity.END))
        p.addView(top, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(37.5f); bottomMargin = context.cpx(27.5f) })
        p.addView(line())
        fun city(city: String?, term: String?) = (city.orEmpty() + (term?.let { " $it" } ?: "")).trim().ifEmpty { s(R.string.card_unknown) }
        val cities = FrameLayout(context)
        cities.addView(t(city(f("depart_city"), f("terminal")), 30f, CardColors.primary(context)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; maxWidth = context.cpx(215f) }, LayoutParams(-2, -2, Gravity.START))
        cities.addView(t(city(f("arrive_city"), f("arrive_terminal")), 30f, CardColors.primary(context)).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; maxWidth = context.cpx(215f); gravity = Gravity.END }, LayoutParams(-2, -2, Gravity.END))
        p.addView(cities, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(27.5f) })
        val times = FrameLayout(context)
        times.addView(t(f("depart_time") ?: "--:--", 80f, CardColors.primary(context)).apply { setSingleLine() }, LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL))
        times.addView(t(f("arrive_time") ?: "--:--", 80f, CardColors.primary(context)).apply { setSingleLine() }, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        times.addView(ImageView(context).apply { setImageDrawable(context.mmsDrawable("card.plane") ?: PlaneDrawable(CardColors.hint(context))) }, LayoutParams(context.cpx(115f), context.cpx(40f), Gravity.CENTER))
        p.addView(times, LinearLayout.LayoutParams(-1, context.cpx(175f)))
        val dates = FrameLayout(context)
        dates.addView(t(fmtDate(f("depart_date")) ?: s(R.string.card_depart_date), 30f, CardColors.hint(context)), LayoutParams(-2, -2, Gravity.START))
        dates.addView(t(fmtDate(f("arrive_date")) ?: fmtDate(f("depart_date")) ?: s(R.string.card_unknown_time), 30f, CardColors.hint(context)), LayoutParams(-2, -2, Gravity.END))
        p.addView(dates, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.cpx(30f) })
        add(p); add(line())
    }

    /** 613: 12306 ticket body: from / train / to with dates and times, line, info table below. */
    private fun ticket() {
        val p = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(context.cpx(45f), context.cpx(37.5f), context.cpx(45f), context.cpx(37.5f)); gravity = Gravity.CENTER_VERTICAL }
        fun side(date: String?, station: String, time: String?, end: Boolean): LinearLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = if (end) Gravity.END else Gravity.START
            addView(t(date.orEmpty(), 35f, 0x80000000.toInt()).apply { setSingleLine() }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = context.cpx(30f) })
            addView(t(station, if (station.length > 6) 35f else 45f, CardColors.primary(context), true).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(-2, -2))
            addView(t(time.orEmpty().ifEmpty { "--:--" }, 35f, 0x80000000.toInt()).apply { setSingleLine() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(30f) })
        }
        val dd = fmtDate(f("depart_date"))
        val ad = fmtDate(f("arrive_date"))?.takeIf { it != dd }
        p.addView(side(dd, f("depart_station").orEmpty().ifEmpty { "--" }, f("depart_time"), false), LinearLayout.LayoutParams(0, -2, 1f))
        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        mid.addView(t(f("train_no").orEmpty(), 30f, CardColors.primary(context)).apply { setSingleLine() })
        mid.addView(ImageView(context).apply { setImageDrawable(context.mmsDrawable("card.interval") ?: LineDrawable(0xFF505050.toInt(), context.cpx(1.67f).coerceAtLeast(1))); scaleType = ImageView.ScaleType.FIT_XY },
            LinearLayout.LayoutParams(context.cpx(115f), context.cpx(10f)).apply { topMargin = context.cpx(8f) })
        p.addView(mid, LinearLayout.LayoutParams(context.cpx(120f), -2).apply { leftMargin = context.cpx(10f); rightMargin = context.cpx(10f) })
        p.addView(side(ad, f("arrive_station").orEmpty().ifEmpty { "--" }, f("arrive_time"), true), LinearLayout.LayoutParams(0, -2, 1f))
        add(p)
        add(View(context).apply { setBackgroundColor(0xFFEBEBEB.toInt()); layoutParams = LinearLayout.LayoutParams(-1, context.cpx(1.67f).coerceAtLeast(1)) })
    }

    /** Traffic table: "used" with a bar, "left" as plain content (A11 BubbleProgressBarTable). */
    private fun traffic() {
        val p = part()
        val used = f("used"); val left = f("left")
        val total = card.fields.optDouble("total_mb", 0.0)
        val usedMb = card.fields.optDouble("used_mb", -1.0)
        val leftMb = card.fields.optDouble("left_mb", -1.0)
        val denom = if (total > 0) total else if (usedMb >= 0 && leftMb >= 0) usedMb + leftMb else 0.0
        if (used != null) {
            val top = FrameLayout(context)
            top.addView(t(s(R.string.card_used_data), 30f, CardColors.hint(context)), LayoutParams(-2, -2, Gravity.START))
            top.addView(t(used, 30f, 0xFF343434.toInt()), LayoutParams(-2, -2, Gravity.END))
            p.addView(top, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(37.5f) })
            if (denom > 0 && usedMb >= 0) p.addView(Bar(context, (usedMb / denom).toFloat().coerceIn(0f, 1f), CardColors.accent(context)),
                LinearLayout.LayoutParams(-1, context.cpx(7.5f)).apply { topMargin = context.cpx(17.5f) })
        }
        if (left != null) {
            p.addView(t(s(R.string.card_left_data), 30f, CardColors.hint(context)), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(if (used != null) 30f else 37.5f) })
            p.addView(t(left, 30f, 0xFF343434.toInt()), LinearLayout.LayoutParams(-2, -2).apply { topMargin = context.cpx(17.5f); bottomMargin = context.cpx(37.5f) })
        } else p.addView(View(context), LinearLayout.LayoutParams(1, context.cpx(37.5f)))
        add(p); add(line())
    }

    /** A warning line under the card (suspicious / fraud flight), spec B 3.5. */
    private fun warnBar(text: String) {
        val p = part()
        p.addView(t(text, 33.75f, 0x66000000).apply { setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.cpx(20f); bottomMargin = context.cpx(20f) })
        add(line()); add(p)
    }

    /** 901: at most two buttons, a third and later action goes behind "more". */
    private fun buttons() {
        val acts = CardActions.usable(context, card.actions)
        if (acts.isEmpty()) return
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(context.cpx(23.75f), 0, context.cpx(6f), 0) }
        fun btn(label: String, key: String?, enabled: Boolean, click: () -> Unit): TextView = t(label, 33.75f, if (enabled) CardColors.secondary(context) else CardColors.DISABLED).apply {
            gravity = Gravity.CENTER; setSingleLine(); isClickable = enabled
            if (enabled) setOnClickListener { click() }
            val d = key?.let { context.mmsDrawable("card.btn.$it") }
            if (d != null) { d.setBounds(0, 0, context.cpx(80f), context.cpx(80f)); setCompoundDrawablesRelative(d, null, null, null); compoundDrawablePadding = context.cpx(8f) }
        }
        fun keyOf(a: CardAction) = when (a.id) { "copy" -> "copy"; "call" -> "call"; "geo" -> "map"; "sms" -> "reply"; "url" -> "url"; "calendar" -> "remind"; "email" -> "email"; else -> null }
        fun one(a: CardAction): TextView {
            val added = a.id == "calendar" && host.calendarAdded()
            val label = if (added) s(R.string.card_calendar_added) else a.label
            lateinit var b: TextView
            b = btn(label, keyOf(a), !added && host.enabled(a)) {
                host.act(a)
                if (a.id == "copy") { b.text = s(R.string.card_copied); b.postDelayed({ b.text = a.label }, 1500) }
            }
            return b
        }
        val shown = if (acts.size <= 2) acts else acts.take(1)
        for (a in shown) row.addView(one(a), LinearLayout.LayoutParams(0, context.cpx(105f), 1f))
        if (acts.size > 2) {
            val rest = acts.drop(1)
            row.addView(btn(s(R.string.card_more), null, true) {
                val d = MenuDialog(context)
                d.setItems(rest.map { it.label as CharSequence }.toTypedArray()) { _, i -> if (host.enabled(rest[i])) host.act(rest[i]) }
                d.show()
            }, LinearLayout.LayoutParams(0, context.cpx(105f), 1f))
        }
        add(row)
    }

    // ---- assembly per type (spec B 4) ----

    private fun build() {
        val c = context
        when (card.type) {
            "verification" -> {
                head(parse.signature)
                verification(parse.code?.label ?: "验证码", parse.code?.value ?: f("code").orEmpty())
            }
            "express" -> {
                head(f("company") ?: parse.signature)
                if (f("state") == "pickup" && f("pickup_code") != null) twoText(s(R.string.card_pickup_code), f("pickup_code")!!)
                else twoText(s(R.string.card_post_state), f("state_text") ?: s(R.string.card_unknown))
                table(listOfNotNull(opt(R.string.card_address, "address"), opt(R.string.card_deadline, "deadline"), opt(R.string.card_hours, "hours"),
                    opt(R.string.card_tracking, "tracking_no"), opt(R.string.card_phone, "phone")))
            }
            "flight" -> {
                air()
                table(listOfNotNull(opt(R.string.card_gate, "gate"), opt(R.string.card_seat, "seat"), opt(R.string.card_counter, "counter")))
                when (card.warn) {
                    "fraud_flight" -> warnBar(s(R.string.warn_fraud_flight))
                    "suspicious_flight" -> warnBar(s(R.string.warn_suspicious_flight))
                }
            }
            "train" -> {
                ticket()
                val seat = f("seat") ?: listOfNotNull(f("carriage")?.let { "${it}车" }, f("seat_no")?.let { "${it}号" }).joinToString("").ifEmpty { null }
                table(listOfNotNull(
                    f("state_text")?.takeIf { f("state") != "ticket" }?.let { s(R.string.card_state) to it },
                    opt(R.string.card_seat_class, "seat_class"), seat?.let { s(R.string.card_seat) to it }, opt(R.string.card_check, "gate"),
                    opt(R.string.card_order, "order_no"), opt(R.string.card_price, "price")))
            }
            "bank", "salary" -> {
                head(f("bank") ?: parse.signature)
                val dir = when (f("direction")) {
                    "expense" -> R.string.card_dir_expense; "income" -> R.string.card_dir_income; "repay" -> R.string.card_dir_repay
                    "bill" -> R.string.card_dir_bill; else -> R.string.card_dir_balance
                }
                val title = if (card.type == "salary") s(R.string.card_salary) else s(dir)
                val amount = money(f("amount") ?: f("bill_amount") ?: f("balance"))
                if (amount != null) twoText(title, amount)
                val tail = f("card_tail")?.let { c.getString(R.string.card_tail, it, s(if (f("card_type") == "credit") R.string.card_credit else R.string.card_debit)) }
                table(listOfNotNull(tail?.let { s(R.string.card_card_no) to it }, opt(R.string.card_merchant, "merchant"), opt(R.string.card_time, "time_text"),
                    f("balance")?.takeIf { f("amount") != null }?.let { s(R.string.card_dir_balance) to money(it)!! }, f("min_due")?.let { s(R.string.card_min_due) to money(it)!! },
                    f("due_date")?.let { d -> s(R.string.card_due_date) to (Regex("^([0-9]{2})-([0-9]{2})$").find(d)?.let { m -> c.getString(R.string.card_md, m.groupValues[1].toInt(), m.groupValues[2].toInt()) } ?: d) },
                    f("limit")?.let { s(R.string.card_limit) to money(it)!! }))
            }
            "carrier" -> {
                head(f("carrier") ?: parse.signature)
                when (f("kind")) {
                    "data" -> traffic()
                    "arrears" -> twoText(s(R.string.card_arrears), money(f("balance") ?: f("amount")) ?: s(R.string.card_unknown))
                    "recharge_ok" -> twoText(s(R.string.card_recharge_ok), money(f("amount")) ?: "")
                    "bill" -> twoText(s(R.string.card_bill_month), money(f("amount")) ?: "")
                    else -> twoText(s(R.string.card_balance), money(f("balance") ?: f("amount")) ?: s(R.string.card_unknown))
                }
                table(listOfNotNull(opt(R.string.card_plan, "plan"), opt(R.string.card_period, "period")))
            }
            "utility" -> {
                head(f("item") ?: f("provider") ?: parse.signature)
                val title = when (f("status")) { "arrears" -> R.string.card_amount_arrears; "paid" -> R.string.card_amount_paid; else -> R.string.card_amount_due }
                twoText(s(title), money(f("amount")) ?: s(R.string.card_unknown))
                table(listOfNotNull(opt(R.string.card_account, "account_no"), opt(R.string.card_period, "period"), opt(R.string.card_deadline2, "deadline"), f("status")?.let { st -> s(R.string.card_state) to s(when (st) { "arrears" -> R.string.card_st_arrears; "paid" -> R.string.card_st_paid; else -> R.string.card_st_notice }) }))
            }
            "missed_call" -> {
                call(f("caller").orEmpty())
                table(listOfNotNull(opt(R.string.card_call_time, "call_time_text"), opt(R.string.card_call_count, "count"), opt(R.string.card_call_last, "last_time_text"), opt(R.string.card_call_state, "own_state")))
            }
            "code_text" -> {
                head(parse.signature)
                twoText(f("label").orEmpty().ifEmpty { s(R.string.card_code_default) }, f("code").orEmpty())
                hint(body)
            }
            else -> hint(body)
        }
        buttons()
    }

    private fun opt(label: Int, key: String): Pair<String, String>? = f(key)?.let { s(label) to it }

    // ---- pieces drawn in code ----

    /** Fallback of the "back to text" logo: a small white rounded square with a T (A11 shows the sender logo here). */
    private class ToTextIcon(ctx: Context, onHead: Boolean) : ImageView(ctx) {
        init {
            val d = ctx.mmsDrawable("card.to_text")
            if (d != null) setImageDrawable(d) else {
                val fill = if (onHead) Color.WHITE else 0xFFF2F2F2.toInt()
                setImageDrawable(object : Drawable() {
                    val p = Paint(Paint.ANTI_ALIAS_FLAG)
                    override fun draw(c: Canvas) {
                        val b = bounds
                        val r = RectF(b.exactCenterX() - ctx.cpxF(20f), b.exactCenterY() - ctx.cpxF(16f), b.exactCenterX() + ctx.cpxF(20f), b.exactCenterY() + ctx.cpxF(16f))
                        p.style = Paint.Style.FILL; p.color = fill; c.drawRoundRect(r, ctx.cpxF(8f), ctx.cpxF(8f), p)
                        p.color = if (onHead) 0xFF5079D9.toInt() else 0x99000000.toInt(); p.textAlign = Paint.Align.CENTER; p.isFakeBoldText = true; p.textSize = ctx.cpxF(24f)
                        c.drawText("T", r.centerX(), r.centerY() - (p.descent() + p.ascent()) / 2, p)
                    }
                    override fun setAlpha(a: Int) {}
                    override fun setColorFilter(cf: ColorFilter?) {}
                    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
                })
            }
            scaleType = ScaleType.FIT_CENTER
            contentDescription = ctx.getString(R.string.card_to_text)
        }
    }

    private class DotDrawable(private val color: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) { p.color = color; c.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), bounds.width() / 2f, p) }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class LineDrawable(private val color: Int, private val w: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) { p.color = color; p.strokeWidth = w.toFloat(); c.drawLine(0f, bounds.exactCenterY(), bounds.width().toFloat(), bounds.exactCenterY(), p) }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** Dashed line with a small plane in the middle (A11 duoqu_v_by_icon_7). */
    private class PlaneDrawable(private val color: Int) : Drawable() {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun draw(c: Canvas) {
            val b = bounds
            p.color = color; p.style = Paint.Style.STROKE; p.strokeWidth = b.height() / 14f
            p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(b.height() / 5f, b.height() / 5f), 0f)
            c.drawLine(b.left.toFloat(), b.exactCenterY(), b.right.toFloat(), b.exactCenterY(), p)
            p.pathEffect = null; p.style = Paint.Style.FILL
            val cx = b.exactCenterX(); val cy = b.exactCenterY(); val u = b.height() / 4f
            val path = android.graphics.Path().apply {
                moveTo(cx + 2.2f * u, cy); lineTo(cx + 0.6f * u, cy - 0.35f * u); lineTo(cx - 0.4f * u, cy - 1.6f * u); lineTo(cx - 0.9f * u, cy - 1.6f * u)
                lineTo(cx - 0.4f * u, cy - 0.3f * u); lineTo(cx - 1.4f * u, cy - 0.3f * u); lineTo(cx - 1.9f * u, cy - 0.9f * u); lineTo(cx - 2.2f * u, cy - 0.9f * u)
                lineTo(cx - 1.9f * u, cy); lineTo(cx - 2.2f * u, cy + 0.9f * u); lineTo(cx - 1.9f * u, cy + 0.9f * u); lineTo(cx - 1.4f * u, cy + 0.3f * u)
                lineTo(cx - 0.4f * u, cy + 0.3f * u); lineTo(cx - 0.9f * u, cy + 1.6f * u); lineTo(cx - 0.4f * u, cy + 1.6f * u); lineTo(cx + 0.6f * u, cy + 0.35f * u); close()
            }
            c.drawPath(path, p)
        }
        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: ColorFilter?) {}
        @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class Bar(ctx: Context, private val frac: Float, private val color: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val r = height / 2f
            p.color = 0x14000000; c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
            p.color = color; c.drawRoundRect(0f, 0f, maxOf(width * frac, height.toFloat()), height.toFloat(), r, r, p)
        }
    }
}
