package org.smartiscan.mms.compose

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.ContactsTheme
import org.smartiscan.contacts.common.cpx
import org.smartiscan.mms.R
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.ui.widget.NumberPicker
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * "指定发送时间" sheet (A11 data_dialog_item + SmartisanTimePicker, spec-a 6.3): title bar with cancel and the
 * send icon, four wheels date : hour : minute : am/pm with weights 7:2:2:2, 520 high, 2.5 px lines between.
 * 24 hour devices drop the am/pm wheel.
 */
class ScheduleSheet(ctx: Context, initial: Long, private val onPick: (Long) -> Unit) : Dialog(ctx, android.R.style.Theme_DeviceDefault_Light_Dialog_NoActionBar) {
    private val is24 = DateFormat.is24HourFormat(ctx)
    private val day = NumberPicker(ctx)
    private val hour = NumberPicker(ctx)
    private val minute = NumberPicker(ctx)
    private val ampm = NumberPicker(ctx)
    private val base = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
    private val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }

    init {
        val c = context
        val title = FrameLayout(c)
        title.addView(Ui.titleIcon(c, "widget.menu.cancel", CGlyph.Kind.CANCEL) { dismiss() }, FrameLayout.LayoutParams(c.cpx(90f), c.cpx(90f), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = c.cpx(15f) })
        title.addView(Ui.text(c, c.getString(R.string.chose_time), 33.75f, MC.TOPBAR, true).apply { gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val send = Ui.titleIcon(c, "app.mms.regular.titlebar_send", CGlyph.Kind.CHECK_MARK) { confirm() }
        title.addView(send, FrameLayout.LayoutParams(c.cpx(90f), c.cpx(90f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = c.cpx(15f) })
        root.addView(title, LinearLayout.LayoutParams(-1, c.cpx(120f)))
        root.addView(Ui.line(c, 0x14000000, 2f))
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; setPadding(c.cpx(37.5f), 0, c.cpx(31.3f), 0) }
        val fmt = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMdEEE"), Locale.getDefault())
        day.minValue = 0; day.maxValue = 364; day.wrapSelectorWheel = false
        day.displayedValues = Array(365) { i -> fmt.format(Calendar.getInstance().apply { timeInMillis = base.timeInMillis; add(Calendar.DAY_OF_YEAR, i) }.time) }
        hour.minValue = 0; hour.maxValue = if (is24) 23 else 11
        if (!is24) hour.displayedValues = Array(12) { if (it == 0) "12" else it.toString() }
        hour.wrapSelectorWheel = true
        minute.minValue = 0; minute.maxValue = 59; minute.setTwoDigitFormat(); minute.wrapSelectorWheel = true
        ampm.minValue = 0; ampm.maxValue = 1; ampm.displayedValues = java.text.DateFormatSymbols().amPmStrings
        val cols = if (is24) listOf(day to 7f, hour to 2f, minute to 2f) else listOf(day to 7f, hour to 2f, minute to 2f, ampm to 2f)
        cols.forEachIndexed { i, (p, w) ->
            if (i > 0) row.addView(View(c).apply { setBackgroundColor(0x0C000000) }, LinearLayout.LayoutParams(c.cpx(2.5f).coerceAtLeast(1), -1))
            row.addView(p, LinearLayout.LayoutParams(0, -1, w))
        }
        root.addView(row, LinearLayout.LayoutParams(-1, c.cpx(520f)))
        set(initial)
        setContentView(root, ViewGroup.LayoutParams(-1, -2))
        setCanceledOnTouchOutside(true)
    }

    private fun set(t: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = t }
        val d = ((Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis - base.timeInMillis + 3600_000L) / 86_400_000L).toInt()
        day.setValue(d.coerceIn(0, 364))
        val h = cal.get(Calendar.HOUR_OF_DAY)
        if (is24) hour.setValue(h) else { hour.setValue(h % 12); ampm.setValue(if (h < 12) 0 else 1) }
        minute.setValue(cal.get(Calendar.MINUTE))
    }

    fun pickedTime(): Long {
        val cal = Calendar.getInstance().apply { timeInMillis = base.timeInMillis; add(Calendar.DAY_OF_YEAR, day.getValue()) }
        val h = if (is24) hour.getValue() else hour.getValue() + if (ampm.getValue() == 1) 12 else 0
        cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, minute.getValue())
        return cal.timeInMillis
    }

    private fun confirm() {
        val t = pickedTime()
        if (t <= System.currentTimeMillis()) { Ui.toast(context, R.string.regular_time_error); return }
        dismiss(); onPick(t)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val w = window ?: return
        w.setBackgroundDrawable(ColorDrawable(0))
        w.setWindowAnimations(android.R.style.Animation_InputMethod)
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND); w.setDimAmount(0.5f)
        w.setGravity(Gravity.BOTTOM); w.setLayout(-1, -2)
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        w.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        w.setDecorFitsSystemWindows(false)
        w.attributes = w.attributes.apply { fitInsetsTypes = WindowInsets.Type.statusBars() }
        root.setOnApplyWindowInsetsListener { v, insets -> v.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.tappableElement()).bottom); insets }
    }
}
