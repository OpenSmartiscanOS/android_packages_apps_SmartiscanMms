package org.smartiscan.mms.settings

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.telephony.SmsManager
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.transaction.Notifier
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.Clicks
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PageActivity
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.AlertDialog
import org.smartiscan.ui.widget.SwitchButton
import org.smartiscan.ui.widget.TextField

/** Settings row card (A11 selector_setting_sub_item_bg_*): title, optional value + arrow or switch, 150 high (spec-a 7). */
class SettingRow(ctx: Context) : FrameLayout(ctx) {
    val title = Ui.text(ctx, null, 40f, MC.NAME).apply { setSingleLine() }
    val value = Ui.text(ctx, null, 33.75f, MC.SECONDARY).apply { setSingleLine() }
    var switch: SwitchButton? = null
    private val arrow = Ui.glyph(ctx, null, CGlyph.Kind.CHEVRON, 0xFFB2B2B2.toInt())
    private val tick = Ui.glyph(ctx, null, CGlyph.Kind.CHECK_TICK, 0xFFD8170D.toInt()).apply { visibility = GONE }

    init {
        isClickable = true; minimumHeight = ctx.cpx(150f)
        setBackgroundColor(Color.WHITE)
        addView(title, LayoutParams(-2, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = ctx.cpx(45f); rightMargin = ctx.cpx(300f) })
        addView(value, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.cpx(100f) })
        addView(arrow, LayoutParams(ctx.cpx(40f), ctx.cpx(40f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.cpx(30f) })
        addView(tick, LayoutParams(ctx.cpx(50f), ctx.cpx(50f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = ctx.cpx(45f) })
    }

    fun plainArrow(): SettingRow { value.visibility = GONE; return this }
    fun asSwitch(on: Boolean, change: (Boolean) -> Unit): SettingRow {
        arrow.visibility = GONE; value.visibility = GONE; isClickable = false
        val sw = SwitchButton(context).also { switch = it }
        sw.isChecked = on; sw.setOnCheckedChangeListener { _, b -> change(b) }
        addView(sw, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = context.cpx(40f) })
        return this
    }
    fun asChoice(on: Boolean, enabled: Boolean = true): SettingRow {
        arrow.visibility = GONE; value.visibility = GONE; tick.visibility = if (on) VISIBLE else GONE
        title.setTextColor(if (enabled) MC.NAME else 0x33000000)
        return this
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        if (isClickable && switch == null) {
            setBackgroundColor(if (pressed) MC.PRESSED else Color.WHITE)
            title.setTextColor(if (pressed) Color.WHITE else MC.NAME)
            value.setTextColor(if (pressed) Color.WHITE else MC.SECONDARY)
        }
    }
    override fun dispatchSetPressed(pressed: Boolean) {}
}

/** Column of rounded cards with the page padding (spec-a 7: 30 side, 35 between groups). */
class CardColumn(val act: PageActivity) {
    val scroll = ScrollView(act).apply { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_ALWAYS }
    val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.cpx(30f), act.cpx(35f), act.cpx(30f), act.cpx(45f)) }
    private var card: LinearLayout? = null
    init { scroll.addView(col) }

    fun newCard(): LinearLayout {
        val c = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.WHITE, act.cpxF(24f), act.cpx(1f).coerceAtLeast(1), 0x14000000)
            clipToOutline = true; elevation = act.cpxF(2f)
        }
        col.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = act.cpx(if (col.childCount == 0) 0f else if (col.getChildAt(col.childCount - 1) is TextView) 22f else 35f) })
        card = c; return c
    }

    /** A11 settings: every item is its own card (selector_setting_sub_item_bg_single), 35 apart. */
    var single = true

    fun row(r: SettingRow, click: (() -> Unit)? = null): SettingRow {
        val c = if (single) newCard() else card ?: newCard()
        if (c.childCount > 0) c.addView(Ui.line(act, 0xFFF1F1F1.toInt(), 2f))
        c.addView(r, LinearLayout.LayoutParams(-1, -2))
        if (click != null) r.setOnClickListener { if (!Clicks.just()) click() }
        return r
    }

    fun note(text: CharSequence) {
        val t = Ui.text(act, text, 31.25f, MC.SECONDARY).apply { setLineSpacing(0f, 1.1f) }
        // one line notes are centred, longer ones start at the card text (CAP-31)
        t.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> val tv = v as TextView; val g = if (tv.lineCount <= 1) Gravity.CENTER_HORIZONTAL else Gravity.START; if (tv.gravity != g) tv.post { tv.gravity = g } }
        col.addView(t, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = act.cpx(45f); rightMargin = act.cpx(45f); topMargin = act.cpx(14f) })
    }

    fun end() { card = null }
}

/** A11 MessagingPreferenceActivity (spec-a 7, S01~S10). Entered from the system settings, not from the app. */
class SettingsActivity : PageActivity() {
    private lateinit var cc: CardColumn
    private lateinit var detailRow: SettingRow
    private lateinit var popupRow: SettingRow
    private lateinit var intercept: SettingRow

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.settings_title)); backIcon()
        bar.getTitleView()?.let { it.typeface = org.smartiscan.ui.Fonts.typeface(this, org.smartiscan.ui.Fonts.WEIGHT_MEDIUM); it.setDesignPx(45f) }
        cc = CardColumn(this)
        content.addView(cc.scroll, FrameLayout.LayoutParams(-1, -1))
        build()
    }

    override fun onResume() { super.onResume(); refreshValues() }

    private fun build() {
        // S01
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_cancel_send) }.asSwitch(Prefs.bool(this, Prefs.CANCEL_SEND, true)) { Prefs.setBool(this, Prefs.CANCEL_SEND, it) })
        cc.note(getString(R.string.set_cancel_send_note)); cc.end()
        // S02, S03
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_notify) }.asSwitch(Prefs.bool(this, Prefs.NOTIFICATION_ENABLED, true)) { Notifier.setEnabled(this, it) })
        cc.note(getString(R.string.set_notify_note))
        detailRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.set_notify_detail) }) { startActivity(Intent(this, NotifyDetailActivity::class.java)) }
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_notification_top) }.asSwitch(Prefs.secureInt(this, Prefs.NOTIFICATION_TOP, 0) == 1) {
            if (!Prefs.setSecureInt(this, Prefs.NOTIFICATION_TOP, if (it) 1 else 0)) Ui.toast(this, R.string.set_failed)
        })
        cc.end()
        // S05, S06
        cc.newCard()
        popupRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.set_popup) }) { startActivity(Intent(this, PopupModeActivity::class.java)) }
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_smsc) }.plainArrow()) { smsc() }
        cc.note(getString(R.string.set_smsc_note)); cc.end()
        // S07 (entry row, the page is spec B)
        cc.newCard()
        intercept = cc.row(SettingRow(this).apply { title.text = getString(R.string.set_td_intercept) }) {
            val i = Intent("org.smartiscan.mms.action.TD_SETTINGS").setPackage(packageName)
            if (i.resolveActivity(packageManager) != null) startActivity(i) else Ui.toast(this, R.string.not_available_yet)
        }
        cc.note(getString(R.string.set_td_note)); cc.end()
        // S08
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_hide_salary) }.asSwitch(Prefs.bool(this, Prefs.HIDE_SALARY, true)) { Prefs.setBool(this, Prefs.HIDE_SALARY, it) })
        cc.note(getString(R.string.set_hide_salary_note)); cc.end()
        // S09
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_auto_download) }.asSwitch(Prefs.bool(this, Prefs.AUTO_RETRIEVAL, true)) { Prefs.setBool(this, Prefs.AUTO_RETRIEVAL, it) }); cc.end()
        // S10
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.set_delivery_report) }.asSwitch(Prefs.bool(this, Prefs.DELIVERY_REPORT, false)) { Prefs.setBool(this, Prefs.DELIVERY_REPORT, it) })
        cc.note(getString(R.string.set_delivery_note)); cc.end()
    }

    private fun refreshValues() {
        detailRow.value.text = getString(if (Prefs.int(this, Prefs.NOTIFICATION_DETAIL, 0) == 1) R.string.notify_detail_unlock else R.string.notify_detail_always)
        popupRow.value.text = getString(when (Prefs.popupMode(this)) { 0 -> R.string.popup_off; 2 -> R.string.popup_lock_only; else -> R.string.popup_on })
        intercept.value.text = getString(if (Prefs.bool(this, Prefs.TD_INTERCEPT, false)) R.string.opened else R.string.closed)
    }

    private fun smsc() {
        val sm = getSystemService(SmsManager::class.java)
        Thread {
            val cur = try { sm.smscAddress.orEmpty() } catch (e: Exception) { "" }
            runOnUiThread {
                val f = TextField(this).apply { setText(cur); setSelection(cur.length); setSingleLine(); inputType = android.text.InputType.TYPE_CLASS_PHONE
                    filters = arrayOf(android.text.InputFilter.LengthFilter(20)) }
                val box = FrameLayout(this).apply { setPadding(cpx(45f), 0, cpx(45f), 0); addView(f, FrameLayout.LayoutParams(-1, -2)) }
                AlertDialog.Builder(this).setTitle(R.string.smsc_title).setView(box)
                    .setNegativeButton(R.string.cancel_btn, null)
                    .setPositiveButton(R.string.set_btn) { _, _ ->
                        val v = f.text.toString().trim()
                        if (!Regex("^\\+?[0-9]{1,19}$").matches(v)) { Ui.toast(this, R.string.setting_smsc_failed); return@setPositiveButton }
                        Thread {
                            val ok = try { sm.setSmscAddress(v) } catch (e: Exception) { false }
                            runOnUiThread { Ui.toast(this, if (ok) R.string.setting_smsc_succeeded else R.string.setting_smsc_failed) }
                        }.start()
                    }.show()
            }
        }.start()
    }
}

/** S03: always show / show after unlocking (spec-a 7). */
class NotifyDetailActivity : PageActivity() {
    private lateinit var cc: CardColumn
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.set_notify_detail)); backIcon()
        cc = CardColumn(this).also { it.single = false }; content.addView(cc.scroll, FrameLayout.LayoutParams(-1, -1)); render()
    }

    private fun render() {
        cc.col.removeAllViews()
        val secure = getSystemService(KeyguardManager::class.java).isDeviceSecure
        val cur = Prefs.int(this, Prefs.NOTIFICATION_DETAIL, 0)
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.notify_detail_always) }.asChoice(cur == 0)) { Prefs.setInt(this, Prefs.NOTIFICATION_DETAIL, 0); render() }
        cc.row(SettingRow(this).apply { title.text = getString(R.string.notify_detail_unlock); isClickable = secure }.asChoice(cur == 1 && secure, secure)) {
            if (secure) { Prefs.setInt(this, Prefs.NOTIFICATION_DETAIL, 1); render() }
        }
        if (!secure) cc.note(getString(R.string.notify_detail_note))
    }
}

/** S05: three choices (A11 PopupSettings choice list). */
class PopupModeActivity : PageActivity() {
    private lateinit var cc: CardColumn
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.set_popup)); backIcon()
        cc = CardColumn(this).also { it.single = false }; content.addView(cc.scroll, FrameLayout.LayoutParams(-1, -1)); render()
    }

    private fun render() {
        cc.col.removeAllViews()
        val cur = Prefs.popupMode(this)
        cc.newCard()
        for ((mode, label) in listOf(1 to R.string.popup_on, 2 to R.string.popup_lock_only, 0 to R.string.popup_off))
            cc.row(SettingRow(this).apply { title.text = getString(label) }.asChoice(cur == mode)) {
                if (!Prefs.setSecureInt(this, Prefs.POPUP_MODE, mode)) Ui.toast(this, R.string.set_failed)
                render()
            }
    }
}
