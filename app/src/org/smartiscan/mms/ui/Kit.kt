package org.smartiscan.mms.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.ContactsTheme
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.contacts.common.setWeight
import org.smartiscan.ui.Fonts
import org.smartiscan.ui.widget.TitleBar
import org.smartiscan.contacts.common.R as CR

/** Colours of the messaging pages (spec-a 12 colour keys, defaults of the A11 values). */
object MC {
    const val NAME = 0xCC000000.toInt()
    const val DATE = 0xFF567ACE.toInt()
    const val SUBJECT = 0xFF999999.toInt()
    const val DRAFT = 0xFFD44D44.toInt()
    const val SEND_TEXT = 0xFF3C5D9A.toInt()
    const val RECV_TEXT = 0xCC000000.toInt()
    const val RED = 0xFFD44D44.toInt()
    const val GREY = 0x4D000000
    const val GREEN = 0xFF79AD31.toInt()
    const val DIVIDER = 0x14000000
    const val HINT = 0x26000000
    const val EDITOR = 0xCC000000.toInt()
    const val PANEL_TEXT = 0x66000000
    const val TOPBAR = 0x99000000.toInt()
    const val HIGHLIGHT = 0xFFD44D44.toInt()
    const val REPORT_OK = 0xFF5079D9.toInt()
    const val REPORT_FAIL = 0xFFBC6061.toInt()
    const val PRESSED = 0xFF5079D9.toInt()
    const val PAGE = 0xFFF0F0F0.toInt()
    const val LINE = 0xFFEBEBEB.toInt()
    const val GREEN_BTN = 0xFF50B855.toInt()
    const val SEND_BUBBLE = 0xFFDCE7FA.toInt()
    const val RECV_STROKE = 0xFFD8D8D8.toInt()
    const val SECONDARY = 0x80000000.toInt()

    fun color(ctx: Context, name: String, fb: Int) = ContactsTheme.color(ctx, "app.mms.color.$name", fb)
}

/** Theme picture of an `app.mms.*` key, null when the theme has none (the callers draw a fallback). */
fun Context.mmsDrawable(key: String): Drawable? = ContactsTheme.drawable(this, "app.mms.$key")

fun round(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable = GradientDrawable().apply {
    setColor(color); cornerRadius = radius
    if (stroke > 0) setStroke(stroke, strokeColor)
}

object Ui {
    val main = Handler(Looper.getMainLooper())

    fun toast(ctx: Context, res: Int) = Toast.makeText(ctx, res, Toast.LENGTH_SHORT).show()
    fun toast(ctx: Context, s: CharSequence) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    fun text(ctx: Context, s: CharSequence?, px: Float, color: Int, bold: Boolean = false): TextView = TextView(ctx).apply {
        text = s; setDesignPx(px); setTextColor(color); includeFontPadding = false
        setWeight(if (bold) Fonts.WEIGHT_BOLD else Fonts.WEIGHT_REGULAR)
    }

    fun line(ctx: Context, color: Int = MC.LINE, h: Float = 2f): View = View(ctx).apply {
        setBackgroundColor(color); layoutParams = LinearLayout.LayoutParams(-1, ctx.cpx(h).coerceAtLeast(1))
    }

    /** Theme picture of [key] or the code glyph. */
    fun glyph(ctx: Context, key: String?, kind: CGlyph.Kind, color: Int, padDp: Float = 0f): ImageView = ImageView(ctx).apply {
        val d = key?.let { ctx.mmsDrawable(it) }
        setImageDrawable(d ?: CGlyph(kind, color))
        if (d == null) { val p = ctx.cpx(padDp); setPadding(p, p, p, p) }
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    /** Title bar icon of 90 x 90: a theme key (`app.mms.` or full) or the fallback glyph. */
    fun titleIcon(ctx: Context, key: String, kind: CGlyph.Kind, color: Int = 0xFF8A8A8A.toInt(), click: () -> Unit): ImageView {
        val d = (if (key.startsWith("widget.") || key.startsWith("app.")) ContactsTheme.drawable(ctx, key) else ctx.mmsDrawable(key))
        return ImageView(ctx).apply {
            setImageDrawable(d ?: CGlyph(kind, color))
            if (d == null) { val p = ctx.cpx(24f); setPadding(p, p, p, p) }
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = android.widget.RelativeLayout.LayoutParams(ctx.cpx(90f), ctx.cpx(90f))
            setOnClickListener { click() }
        }
    }

    fun pageBackground(): Drawable = ColorDrawable(MC.PAGE)
}

object Clicks {
    private var last = 0L
    /** Double tap guard (500 ms). */
    fun just(): Boolean {
        val n = System.currentTimeMillis()
        if (n - last < 500) return true
        last = n; return false
    }
}

/**
 * Base of the pages: status bar inset, [TitleBar] (120), content below. Sub pages slide in from the right
 * and out to the left like the other Smartiscan apps.
 */
abstract class PageActivity : Activity() {
    protected lateinit var root: LinearLayout
    protected lateinit var bar: TitleBar
    protected lateinit var content: FrameLayout

    protected fun buildPage(title: CharSequence?, bg: Drawable = Ui.pageBackground()): FrameLayout {
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, CR.anim.smt_slide_in_from_left, CR.anim.smt_slide_out_to_right)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { onBackPressed() }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = bg }
        bar = TitleBar(this)
        if (title != null) bar.setTitle(title)
        bar.getTitleView()?.let { styleTitle(it) }
        bar.setBackgroundColor(Color.WHITE)
        root.addView(bar, LinearLayout.LayoutParams(-1, cpx(120f)))
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = i.getInsets(WindowInsets.Type.ime()).bottom
            v.setPadding(0, b.top, 0, maxOf(b.bottom, ime))
            WindowInsets.CONSUMED
        }
        setContentView(root)
        return content
    }

    protected fun styleTitle(tv: TextView) { tv.setDesignPx(50f); tv.setWeight(Fonts.WEIGHT_BOLD); tv.setTextColor(MC.TOPBAR) }

    protected fun backIcon(click: () -> Unit = { finish() }) =
        bar.addLeftView(Ui.titleIcon(this, "widget.titlebar.back", CGlyph.Kind.BACK, 0xFF8A8A8A.toInt(), click))

    protected fun closeIcon(click: () -> Unit = { finish() }) =
        bar.addLeftView(Ui.titleIcon(this, "app.dialer.title.cancel", CGlyph.Kind.CANCEL, 0xFF8A8A8A.toInt(), click))

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState) }
}

/** Centered text row with the blue pressed state (bottom bars). */
class PressText(ctx: Context) : TextView(ctx) {
    var pressedBg = MC.PRESSED
    var enabledColor = MC.NAME
    init {
        setDesignPx(45f); gravity = Gravity.CENTER; includeFontPadding = false
        setWeight(Fonts.WEIGHT_REGULAR); setBackgroundColor(Color.WHITE)
        isClickable = true
    }
    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        if (isEnabled) { setBackgroundColor(if (pressed) pressedBg else Color.WHITE); setTextColor(if (pressed) Color.WHITE else enabledColor) }
    }
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled); setTextColor(if (enabled) enabledColor else 0x1A000000)
    }
    override fun dispatchSetPressed(pressed: Boolean) {}
}

fun Context.dpx(v: Float) = cpx(v)
fun Context.dpxF(v: Float) = cpxF(v)

/** Round avatar for rows and bubbles: contact photo, initials of a named contact, else the silhouette (CAP-01/17). */
class SmallAvatar(context: Context, private val size: Float) : View(context) {
    private var text: String? = null
    private var photo: android.graphics.Bitmap? = null
    private var token: String? = null
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val tp = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = android.graphics.Paint.Align.CENTER
        typeface = Fonts.typeface(context, Fonts.WEIGHT_BOLD); textSize = context.cpxF(size * 0.36f)
    }
    private val dflt = ContactsTheme.drawable(context, ContactsTheme.AVATAR_DEFAULT)
    private val glyph = CGlyph(CGlyph.Kind.PERSON, 0xFFFFFFFF.toInt())

    fun bind(name: String?, photoUri: String?) {
        text = if (name == null || name.all { it.isDigit() || it in "+-() 　" }) null else org.smartiscan.contacts.common.NameAvatar.text(name)
        token = photoUri; photo = null
        if (photoUri != null) {
            org.smartiscan.contacts.common.PhotoLoader.cached(photoUri)?.let { photo = it } ?: org.smartiscan.contacts.common.PhotoLoader.load(context, photoUri) { b ->
                if (token == photoUri && b != null) { photo = b; invalidate() }
            }
        }
        invalidate()
    }

    override fun onMeasure(wm: Int, hm: Int) = setMeasuredDimension(context.cpx(size), context.cpx(size))

    override fun onDraw(c: Canvas) {
        val r = width / 2f
        c.save()
        c.clipPath(android.graphics.Path().apply { addCircle(r, r, r, android.graphics.Path.Direction.CW) })
        val ph = photo
        if (ph != null) c.drawBitmap(ph, android.graphics.Rect(0, 0, ph.width, ph.height), android.graphics.Rect(0, 0, width, height), p)
        else {
            p.color = 0xFF8CA3D8.toInt(); c.drawCircle(r, r, r, p)
            val t = text
            if (t == null) {
                val d = dflt
                if (d != null) { d.setBounds(0, 0, width, height); d.draw(c) } else { glyph.setBounds(width / 5, height / 6, width * 4 / 5, height * 5 / 6); glyph.draw(c) }
            } else c.drawText(t, r, r - (tp.descent() + tp.ascent()) / 2, tp)
        }
        c.restore()
    }
}
