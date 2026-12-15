package org.smartiscan.mms.compose

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.text.util.Linkify
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.data.Fmt
import org.smartiscan.mms.data.Kind
import org.smartiscan.mms.data.Msg
import org.smartiscan.mms.data.Part
import org.smartiscan.mms.card.CardActions
import org.smartiscan.mms.card.CardBar
import org.smartiscan.mms.card.CardView
import org.smartiscan.mms.card.Parsed
import org.smartiscan.mms.parse.CardAction
import org.smartiscan.mms.parse.NotificationText
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round

/** Bubble with a tail, drawn in code when the theme has no 9-patch (spec-a 4.3). */
class BubbleDrawable(private val ctx: Context, private val out: Boolean) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (out) 0xFFE9F0FD.toInt() else 0xFFFAFAFA.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.cpxF(2f); color = if (out) 0xFFC8D7F2.toInt() else 0xFFDADADA.toInt() }
    private val tail = ctx.cpx(20f)
    var dim = false
    fun pad(r: Rect) { r.set(ctx.cpx(36f) + if (out) 0 else tail, ctx.cpx(32f), ctx.cpx(36f) + if (out) tail else 0, ctx.cpx(32f)) }

    override fun draw(c: Canvas) {
        val b = bounds
        val r = ctx.cpxF(30f)
        val box = RectF(b.left + if (out) 0f else tail.toFloat(), b.top.toFloat() + 1, b.right - if (out) tail.toFloat() else 0f, b.bottom.toFloat() - 1)
        val p = Path().apply { addRoundRect(box, r, r, Path.Direction.CW) }
        val ty = box.top + ctx.cpxF(54f)
        val t = Path().apply {
            if (out) { moveTo(box.right - 2, ty - tail * 0.7f); lineTo(box.right + tail, ty); lineTo(box.right - 2, ty + tail * 0.7f) }
            else { moveTo(box.left + 2, ty - tail * 0.7f); lineTo(box.left - tail, ty); lineTo(box.left + 2, ty + tail * 0.7f) }
            close()
        }
        fill.alpha = if (dim) 150 else 255
        c.drawPath(p, fill); c.drawPath(t, fill)
        c.drawPath(p, line)
        val edge = Paint(line)
        c.drawLine(if (out) box.right + tail else box.left - tail, ty, if (out) box.right - 2 else box.left + 2, ty - tail * 0.7f, edge)
        c.drawLine(if (out) box.right + tail else box.left - tail, ty, if (out) box.right - 2 else box.left + 2, ty + tail * 0.7f, edge)
    }
    override fun getPadding(r: Rect): Boolean { pad(r); return true }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** One message row of the conversation page: time stamp, avatar, bubble, state, retry (spec-a 4.3, 4.4). */
class BubbleRow(ctx: Context, private val host: Host) : LinearLayout(ctx) {
    interface Host {
        fun retry(m: Msg)
        fun openPart(m: Msg, p: Part)
        fun download(m: Msg)
        fun slideshow(m: Msg)
        fun scheduled(m: Msg)
        fun groupReport(m: Msg)
        fun toggle(m: Msg)
        fun selecting(): Boolean
        fun selected(m: Msg): Boolean
        fun downloading(m: Msg): Boolean
        fun delivery(m: Msg): Boolean
        /** Recognition result of a received SMS (null: none yet / not an SMS); loads in the background. */
        fun parsed(m: Msg): Parsed?
        fun setCardMode(m: Msg, card: Boolean)
        fun cardAction(m: Msg, a: CardAction)
        fun copyCode(m: Msg)
        fun tdBlock(m: Msg)
        fun cardEnabled(a: CardAction): Boolean
    }

    /** Holds the bubble or the card, the button strip and the hint line; touches are blocked in edit mode. */
    private class Holder(ctx: Context) : LinearLayout(ctx) {
        var block = false
        override fun onInterceptTouchEvent(ev: android.view.MotionEvent) = block
    }

    private val stamp = Ui.text(ctx, null, 26.25f, MC.GREY, true).apply { gravity = Gravity.CENTER }
    private val check = CheckCircle(ctx)
    private val avatarL = org.smartiscan.mms.ui.SmallAvatar(ctx, 100f)
    private val avatarR = org.smartiscan.mms.ui.SmallAvatar(ctx, 100f)
    private val bubble = LinearLayout(ctx).apply { orientation = VERTICAL }
    private val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
    private val holder = Holder(ctx).apply { orientation = VERTICAL }
    private val toCard = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; contentDescription = ctx.getString(R.string.card_to_card) }
    private val bar = CardBar(ctx)
    private val tip = Ui.text(ctx, null, 33.75f, 0x66000000).apply { visibility = View.GONE }
    private var fadeIn = false
    private var switching = false
    private val retryBtn = Ui.text(ctx, null, 36f, MC.NAME).apply {
        gravity = Gravity.CENTER; background = round(Color.WHITE, ctx.cpxF(30f), ctx.cpx(2f), 0xFFD0D0D0.toInt()); isClickable = true
        setPadding(ctx.cpx(36f), ctx.cpx(14f), ctx.cpx(36f), ctx.cpx(14f))
    }
    var msg: Msg? = null

    init {
        orientation = VERTICAL
        setPadding(ctx.cpx(30f), ctx.cpx(20f), ctx.cpx(30f), ctx.cpx(28f))
        addView(stamp, LayoutParams(-1, -2).apply { bottomMargin = ctx.cpx(11f) })
        addView(row, LayoutParams(-1, -2))
        addView(retryBtn, LayoutParams(-2, -2).apply { topMargin = ctx.cpx(12f) })
        isClickable = false
    }

    private fun clip(): Int = context.cpx(764f)

    fun bind(m: Msg, name: String?, photo: String?, now: Long) {
        msg = m
        val c = context
        val out = m.outgoing
        // state and time line
        var state: String? = null; var color = MC.GREY
        val date = Fmt.stamp(c, if (m.kind == Kind.SCHEDULED) m.fireAt else m.date, now)
        when {
            m.kind == Kind.WINDOW -> state = c.getString(R.string.status_preparing)
            m.kind == Kind.CANCELED -> { state = c.getString(R.string.status_canceled) + "  " + date; color = MC.RED }
            m.kind == Kind.SCHEDULED -> state = c.getString(R.string.status_scheduled) + " " + date
            m.failed -> { state = c.getString(R.string.status_failed) + "  " + date; color = MC.RED }
            m.sending -> { state = c.getString(R.string.status_sending); color = MC.GREEN }
            m.kind == Kind.SMS && out && m.status == 0 && host.delivery(m) -> state = date + "  " + c.getString(R.string.status_delivered)
        }
        stamp.text = state ?: date
        stamp.setTextColor(color)

        // avatar + bubble
        row.removeAllViews()
        row.gravity = if (out) Gravity.END else Gravity.START
        val sel = host.selecting()
        if (sel) {
            check.checked = host.selected(m)
            (check.parent as? ViewGroup)?.removeView(check)
            row.addView(check, LayoutParams(c.cpx(90f), c.cpx(90f)).apply { rightMargin = c.cpx(17f); topMargin = c.cpx(8f) })
        }
        val av = if (out) avatarR else avatarL
        (av.parent as? ViewGroup)?.removeView(av)
        av.bind(if (out) null else name, if (out) null else photo)
        (bubble.parent as? ViewGroup)?.removeView(bubble)
        (holder.parent as? ViewGroup)?.removeView(holder)
        (toCard.parent as? ViewGroup)?.removeView(toCard)
        holder.removeAllViews(); (bar.parent as? ViewGroup)?.removeView(bar); (tip.parent as? ViewGroup)?.removeView(tip)
        bubble.removeAllViews()
        val ps = if (m.kind == Kind.SMS && !out) host.parsed(m) else null
        fillBubble(m, out, ps)
        val bd = BubbleDrawable(c, out)
        bubble.background = if (out) c.mmsDrawable("bubble.send") ?: bd else c.mmsDrawable("bubble.recv") ?: bd
        val pad = Rect(); bd.pad(pad)
        if (bubble.background === bd) bubble.setPadding(pad.left, pad.top, pad.right, pad.bottom)
        holder.block = sel
        val cardShown = ps != null && ps.cardMode && ps.hasCard(c)
        if (cardShown) holder.addView(buildCard(m, ps!!), LayoutParams(c.cpx(750f), -2))
        else {
            holder.addView(bubble)
            if (ps != null) fillBar(m, ps)
        }
        val lp = LayoutParams(-2, -2).apply { topMargin = c.cpx(6f) }
        if (sel && out) { row.gravity = Gravity.START; row.addView(View(c), LayoutParams(0, 1, 1f)) }
        if (out) { row.addView(holder, lp.also { it.rightMargin = c.cpx(10f) }); row.addView(av, LayoutParams(c.cpx(100f), c.cpx(100f)).apply { topMargin = c.cpx(8f) }) }
        else {
            row.addView(av, LayoutParams(c.cpx(100f), c.cpx(100f)).apply { topMargin = c.cpx(8f); rightMargin = c.cpx(10f) })
            row.addView(holder, lp)
            // text mode of a message with a card: the small icon that switches to the card (A11 change_to_xy_richbubble)
            if (ps != null && ps.hasCard(c) && !ps.cardMode && !sel) {
                toCard.setImageDrawable(c.mmsDrawable("card.to_card") ?: ToCardDrawable(c))
                toCard.setOnClickListener { switchTo(m, true) }
                row.addView(toCard, LayoutParams(c.cpx(92.5f), c.cpx(60f)).apply { topMargin = c.cpx(37.5f); leftMargin = c.cpx(8f) })
            }
        }
        if (fadeIn) {
            fadeIn = false
            holder.alpha = 0f
            holder.animate().alpha(1f).setStartDelay(0).setDuration(300).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
        } else { holder.animate().cancel(); holder.alpha = 1f }
        bubble.alpha = if (m.kind == Kind.WINDOW || m.kind == Kind.CANCELED) 0.7f else 1f

        // retry
        val canRetry = (m.kind == Kind.SMS || m.kind == Kind.MMS) && m.failed
        retryBtn.visibility = if (canRetry) View.VISIBLE else View.GONE
        if (canRetry) {
            retryBtn.text = "  " + c.getString(R.string.resend)
            val icon = c.mmsDrawable("send.failed") ?: FailedMark(MC.RED)
            icon.setBounds(0, 0, c.cpx(48f), c.cpx(48f))
            retryBtn.setCompoundDrawablesRelative(icon, null, null, null)
            retryBtn.setOnClickListener { host.retry(m) }
            (retryBtn.layoutParams as LayoutParams).apply {
                gravity = if (out) Gravity.END else Gravity.START
                // under the bubble, beside the avatar column (CAP-30)
                if (out) { rightMargin = c.cpx(110f); leftMargin = 0 } else { leftMargin = c.cpx(110f); rightMargin = 0 }
            }
        }
        setOnClickListener { if (host.selecting()) host.toggle(m) }
        isClickable = host.selecting()
    }

    private fun tv(text: CharSequence, out: Boolean, m: Msg? = null, ps: Parsed? = null): TextView = Ui.text(context, text, 37.5f, if (out) MC.SEND_TEXT else MC.RECV_TEXT).apply {
        setLineSpacing(0f, 1.2f); maxWidth = clip()
        autoLinkMask = 0
        // the verification code is highlighted like a link and copies on tap (spec B 6.3)
        val code = if (ps != null && m != null) ps.code else null
        if (code != null && org.smartiscan.mms.data.Flags.code(context) && code.conf >= Parsed.MIN_CODE_HIGHLIGHT && code.start >= 0 && code.end <= text.length && code.start < code.end && !host.selecting()) {
            val ss = android.text.SpannableString(text)
            ss.setSpan(object : android.text.style.ClickableSpan() {
                override fun onClick(w: View) { host.copyCode(m!!) }
                override fun updateDrawState(ds: android.text.TextPaint) { ds.color = MC.DATE; ds.isUnderlineText = true }
            }, code.start, code.end, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            this.text = ss
            movementMethod = android.text.method.LinkMovementMethod.getInstance()
        }
        Linkify.addLinks(this, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS)
        setLinkTextColor(MC.DATE)
        if (host.selecting()) { movementMethod = null; isClickable = false; isLongClickable = false }
        else setOnLongClickListener { flash(); true }
    }

    private fun flash() {
        val b = bubble.background
        bubble.alpha = 0.55f
        Ui.main.postDelayed({ bubble.alpha = 1f }, 250)
    }

    /** Card <-> text: the shown view fades out in 200 ms, the other one fades in 300 ms (A11 C2222a; the height animation is not done). */
    private fun switchTo(m: Msg, card: Boolean) {
        if (switching) return
        switching = true
        holder.animate().alpha(0f).setDuration(200).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).withEndAction {
            switching = false; fadeIn = true; host.setCardMode(m, card)
        }.start()
    }

    private fun buildCard(m: Msg, ps: Parsed): View {
        val c = context
        val cv = CardView(c, ps.result, ps.result.card!!, m.body.orEmpty(), object : CardView.Host {
            override fun toText() { switchTo(m, false) }
            override fun act(a: CardAction) { host.cardAction(m, a) }
            override fun copyCode() { host.copyCode(m) }
            override fun enabled(a: CardAction) = host.cardEnabled(a)
            override fun calendarAdded() = ps.calendarAdded
        })
        return cv
    }

    /** The button strip under the text bubble (spec B 3.5): calendar, copy code or intercept, first card action; and the hint line. */
    private fun fillBar(m: Msg, ps: Parsed) {
        val c = context
        val rows = ArrayList<CardBar.Row>()
        val card = if (ps.hasCard(c)) ps.result.card else null
        val usable = card?.let { CardActions.usable(c, it.actions) }.orEmpty()
        usable.firstOrNull { it.id == "calendar" }?.let { a ->
            val added = ps.calendarAdded
            rows += CardBar.Row(c.getString(if (added) R.string.card_calendar_added else R.string.card_calendar), "calendar", !added && host.cardEnabled(a)) { host.cardAction(m, a) }
        }
        if (NotificationText.copyableCode(c, ps.result) != null) rows += CardBar.Row(c.getString(R.string.copy_verification_code), "copy", true) { v ->
            host.copyCode(m); v.text = c.getString(R.string.card_copied); v.postDelayed({ v.text = c.getString(R.string.copy_verification_code) }, 1500)
        } else if (ps.tdOffer && !ps.tdDone) rows += CardBar.Row(c.getString(R.string.td_block), null, true) { host.tdBlock(m) }
        usable.firstOrNull { it.id != "calendar" && !(card?.type == "verification" && it.id == "copy") }?.let { a ->
            rows += CardBar.Row(a.label, CardBar.iconFor(a, card?.type.orEmpty()), host.cardEnabled(a)) { v ->
                host.cardAction(m, a)
                if (a.id == "copy") { v.text = c.getString(R.string.card_copied); v.postDelayed({ v.text = a.label }, 1500) }
            }
        }
        bar.set(rows)
        if (rows.isNotEmpty()) holder.addView(bar, LayoutParams(-2, -2).apply { topMargin = c.cpx(10f); leftMargin = c.cpx(25f) })
        val tipText = when {
            ps.tdDone -> c.getString(R.string.td_block_ok)
            card?.warn == "fraud_flight" -> c.getString(R.string.warn_fraud_flight)
            card?.warn == "suspicious_flight" -> c.getString(R.string.warn_suspicious_flight)
            ps.result.spans.any { it.kind == "url" && it.warn } -> c.getString(R.string.warn_url)
            else -> null
        }
        if (tipText != null) { tip.text = tipText; tip.visibility = View.VISIBLE; holder.addView(tip, LayoutParams(-2, -2).apply { topMargin = c.cpx(12f); leftMargin = c.cpx(25f) }) }
        else tip.visibility = View.GONE
    }

    private fun fillBubble(m: Msg, out: Boolean, ps: Parsed? = null) {
        val c = context
        if (m.kind != Kind.MMS) {
            val t = tv(m.body.orEmpty().ifEmpty { " " }, out, m, ps)
            if (m.kind == Kind.SCHEDULED || m.kind == Kind.WINDOW || m.kind == Kind.CANCELED) { t.movementMethod = null; t.isClickable = false; t.isLongClickable = false }
            bubble.addView(t)
            if (m.groupId > 0) {
                val s = Ui.text(c, c.getString(R.string.group_summary, m.groupOk, m.groupTotal) + if (m.groupFailed > 0) "  " + c.getString(R.string.group_failed, m.groupFailed) else "", 30f,
                    if (m.groupFailed > 0) MC.RED else MC.DATE).apply { setOnClickListener { host.groupReport(m) } }
                bubble.addView(s, LayoutParams(-2, -2).apply { topMargin = c.cpx(14f) })
            }
            if (m.kind == Kind.SCHEDULED) bubble.setOnClickListener { host.scheduled(m) } else bubble.setOnClickListener(null)
            bubble.isClickable = m.kind == Kind.SCHEDULED
            return
        }
        bubble.isClickable = false; bubble.setOnClickListener(null)
        if (m.notDownloaded) {
            val dl = host.downloading(m)
            val r = LinearLayout(c).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            r.addView(Ui.glyph(c, "mms.download", CGlyph.Kind.DROP, 0xFF8A8A8A.toInt(), 20f), LayoutParams(c.cpx(90f), c.cpx(90f)))
            val col = LinearLayout(c).apply { orientation = VERTICAL }
            col.addView(Ui.text(c, if (dl) c.getString(R.string.mms_downloading) else c.getString(R.string.mms_click_download), 37.5f, MC.NAME))
            col.addView(Ui.text(c, android.text.format.Formatter.formatShortFileSize(c, m.size) + (if (m.subject != null) "  " + m.subject else ""), 30f, MC.SUBJECT))
            r.addView(col, LayoutParams(-2, -2).apply { leftMargin = c.cpx(20f) })
            bubble.addView(r)
            bubble.setOnClickListener { host.download(m) }; bubble.isClickable = true
            return
        }
        if (!m.subject.isNullOrEmpty()) bubble.addView(Ui.text(c, m.subject, 37.5f, if (out) MC.SEND_TEXT else MC.RECV_TEXT, true).apply { maxWidth = clip() }, LayoutParams(-2, -2).apply { bottomMargin = c.cpx(10f) })
        val smil = m.parts.firstOrNull { it.isSmil }?.text.orEmpty()
        val pages = Regex("<par\\b").findAll(smil).count()
        if (pages >= 2) {
            val r = LinearLayout(c).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setOnClickListener { host.slideshow(m) } }
            r.addView(Ui.glyph(c, "mms.slide", CGlyph.Kind.VIDEO, 0xFF8A8A8A.toInt(), 8f), LayoutParams(c.cpx(83f), c.cpx(83f)))
            r.addView(Ui.text(c, c.getString(R.string.view_slideshow), 37.5f, MC.DATE), LayoutParams(-2, -2).apply { leftMargin = c.cpx(16f) })
            bubble.addView(r)
        } else for (p in m.attachments) bubble.addView(attachmentView(m, p, out), LayoutParams(-2, -2).apply { bottomMargin = c.cpx(10f) })
        val text = m.parts.filter { it.isText }.joinToString("\n") { it.text.orEmpty() }
        if (text.isNotEmpty()) bubble.addView(tv(text, out))
        if (bubble.childCount == 0) bubble.addView(Ui.text(c, c.getString(R.string.mms_snippet), 37.5f, MC.SUBJECT))
    }

    private fun attachmentView(m: Msg, p: Part, out: Boolean): View {
        val c = context
        if (p.isImage || p.isVideo) {
            val fl = FrameLayout(c)
            val iv = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = round(0xFFDDDDDD.toInt(), c.cpxF(16f)); clipToOutline = true; outlineProvider = android.view.ViewOutlineProvider.BACKGROUND }
            fl.addView(iv, FrameLayout.LayoutParams(c.cpx(420f), c.cpx(300f)))
            val cb: (android.graphics.Bitmap?) -> Unit = { b -> if (b != null) iv.setImageBitmap(b) }
            if (p.isImage) Thumbs.load(c, p.uri, 480, cb) else Thumbs.videoFrame(c, p.uri, cb)
            if (p.isVideo) fl.addView(Ui.glyph(c, "mms.video", CGlyph.Kind.VIDEO, Color.WHITE, 24f), FrameLayout.LayoutParams(c.cpx(100f), c.cpx(100f), Gravity.CENTER))
            fl.setOnClickListener { if (host.selecting()) host.toggle(m) else host.openPart(m, p) }
            return fl
        }
        val r = LinearLayout(c).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; background = round(0x0D000000, c.cpxF(16f)); setPadding(c.cpx(20f), c.cpx(14f), c.cpx(24f), c.cpx(14f)) }
        val (key, kind) = when {
            p.isAudio -> "mms.audio" to CGlyph.Kind.PLUS_ROUND
            p.isVcard -> "mms.vcard_icon" to CGlyph.Kind.PERSON
            else -> "mms.vcard_icon" to CGlyph.Kind.FOLDER
        }
        r.addView(Ui.glyph(c, key, kind, 0xFF8A8A8A.toInt(), 14f), LayoutParams(c.cpx(90f), c.cpx(90f)))
        val name = p.name ?: p.type
        r.addView(Ui.text(c, name, 36f, MC.NAME).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END; maxWidth = c.cpx(420f) }, LayoutParams(-2, -2).apply { leftMargin = c.cpx(14f) })
        r.setOnClickListener { if (host.selecting()) host.toggle(m) else host.openPart(m, p) }
        return r
    }
}

/** Red round "!" of the retry button when the theme has no send_failure_error picture. */
class FailedMark(private val color: Int) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val b = bounds; val r = b.width() / 2f
        p.color = color; p.style = Paint.Style.FILL; c.drawCircle(b.exactCenterX(), b.exactCenterY(), r, p)
        p.color = Color.WHITE
        c.drawRoundRect(RectF(b.exactCenterX() - r * .12f, b.top + r * .45f, b.exactCenterX() + r * .12f, b.top + r * 1.15f), r * .1f, r * .1f, p)
        c.drawCircle(b.exactCenterX(), b.top + r * 1.45f, r * .13f, p)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** Fallback of the "switch to card" icon (A11 change_to_xy_richbubble): a small card outline. */
class ToCardDrawable(private val ctx: Context) : Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(c: Canvas) {
        val b = bounds
        val r = RectF(b.exactCenterX() - ctx.cpxF(20f), b.exactCenterY() - ctx.cpxF(15f), b.exactCenterX() + ctx.cpxF(20f), b.exactCenterY() + ctx.cpxF(15f))
        p.style = Paint.Style.STROKE; p.strokeWidth = ctx.cpxF(2.5f); p.color = 0xFF8A8A8A.toInt()
        c.drawRoundRect(r, ctx.cpxF(6f), ctx.cpxF(6f), p)
        p.style = Paint.Style.FILL
        c.drawRect(r.left + ctx.cpxF(7f), r.top + ctx.cpxF(8f), r.right - ctx.cpxF(7f), r.top + ctx.cpxF(11f), p)
        c.drawRect(r.left + ctx.cpxF(7f), r.top + ctx.cpxF(16f), r.centerX(), r.top + ctx.cpxF(19f), p)
    }
    override fun setAlpha(a: Int) {}
    override fun setColorFilter(f: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
