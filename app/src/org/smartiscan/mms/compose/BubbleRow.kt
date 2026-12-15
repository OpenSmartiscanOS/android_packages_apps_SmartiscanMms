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
    }

    private val stamp = Ui.text(ctx, null, 26.25f, MC.GREY, true).apply { gravity = Gravity.CENTER }
    private val check = CheckCircle(ctx)
    private val avatarL = org.smartiscan.mms.ui.SmallAvatar(ctx, 100f)
    private val avatarR = org.smartiscan.mms.ui.SmallAvatar(ctx, 100f)
    private val bubble = LinearLayout(ctx).apply { orientation = VERTICAL }
    private val row = LinearLayout(ctx).apply { orientation = HORIZONTAL }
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
        bubble.removeAllViews()
        fillBubble(m, out)
        val bd = BubbleDrawable(c, out)
        bubble.background = if (out) c.mmsDrawable("bubble.send") ?: bd else c.mmsDrawable("bubble.recv") ?: bd
        val pad = Rect(); bd.pad(pad)
        if (bubble.background === bd) bubble.setPadding(pad.left, pad.top, pad.right, pad.bottom)
        val lp = LayoutParams(-2, -2).apply { topMargin = c.cpx(6f) }
        if (sel && out) { row.gravity = Gravity.START; row.addView(View(c), LayoutParams(0, 1, 1f)) }
        if (out) { row.addView(bubble, lp.also { it.rightMargin = c.cpx(10f) }); row.addView(av, LayoutParams(c.cpx(100f), c.cpx(100f)).apply { topMargin = c.cpx(8f) }) }
        else { row.addView(av, LayoutParams(c.cpx(100f), c.cpx(100f)).apply { topMargin = c.cpx(8f); rightMargin = c.cpx(10f) }); row.addView(bubble, lp) }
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

    private fun tv(text: CharSequence, out: Boolean): TextView = Ui.text(context, text, 37.5f, if (out) MC.SEND_TEXT else MC.RECV_TEXT).apply {
        setLineSpacing(0f, 1.2f); maxWidth = clip()
        autoLinkMask = 0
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

    private fun fillBubble(m: Msg, out: Boolean) {
        val c = context
        if (m.kind != Kind.MMS) {
            val t = tv(m.body.orEmpty().ifEmpty { " " }, out)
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
