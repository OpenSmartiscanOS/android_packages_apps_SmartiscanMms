package org.smartiscan.mms.compose

import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.TextView
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round

/** Recipient chips and the text being typed, wrapping lines (A11 ChipsView, spec-a 3.1). */
class ChipFlow(ctx: Context) : ViewGroup(ctx) {
    class Chip(ctx: Context, val address: String, label: String) : TextView(ctx) {
        val valid = isValid(address)
        var marked = false
            set(v) { field = v; refresh() }
        init {
            text = label; setDesignPx(40f); setSingleLine(); ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(ctx.cpx(36f), 0, ctx.cpx(36f), 0); refresh()
        }
        fun refresh() {
            setTextColor(if (marked) Color.WHITE else if (valid) 0x99000000.toInt() else 0x33000000)
            background = ctx2().mmsDrawable("compose.chip")?.takeIf { !marked }
                ?: round(if (marked) MC.PRESSED else Color.WHITE, ctx2().cpxF(38f), ctx2().cpx(2f), 0xFFD0D0D0.toInt())
        }
        private fun ctx2() = context
        companion object {
            fun isValid(a: String): Boolean {
                val t = a.trim()
                return t.any { it.isDigit() } && t.all { it.isDigit() || it in "+-() *#" } || t.contains('@') || (t.any { it.isLetter() } && t.length in 3..11)
            }
        }
    }

    val edit = EditText(ctx).apply {
        background = null; setDesignPx(40f); setTextColor(MC.NAME); setHintTextColor(MC.HINT)
        hint = ctx.getString(R.string.to_hint); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_NEXT; setSingleLine(); includeFontPadding = false
        setPadding(ctx.cpx(10f), 0, ctx.cpx(10f), 0)
    }
    val chips = ArrayList<Chip>()
    var onChanged: (() -> Unit)? = null
    var onQuery: ((String) -> Unit)? = null
    private val gap = ctx.cpx(12f)
    private val chipH = ctx.cpx(76f)
    private val lineH = ctx.cpx(90f)

    init {
        addView(edit)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val t = s?.toString().orEmpty()
                if (t.any { it == ',' || it == ';' || it == '\n' }) {
                    t.split(',', ';', '\n').filter { it.isNotBlank() }.forEach { add(it.trim(), null) }
                    edit.setText("")
                    return
                }
                markNone(); onChanged?.invoke(); onQuery?.invoke(t.trim())
            }
        })
        edit.setOnEditorActionListener { _, _, _ -> commit(); true }
        edit.setOnKeyListener { _, code, ev ->
            if (code == KeyEvent.KEYCODE_DEL && ev.action == KeyEvent.ACTION_DOWN && edit.text.isEmpty() && chips.isNotEmpty()) {
                val m = chips.firstOrNull { it.marked }
                if (m != null) remove(m) else chips.last().marked = true
                true
            } else false
        }
        edit.setOnFocusChangeListener { _, f -> if (!f) commit() }
        setOnClickListener { edit.requestFocus() }
    }

    private fun markNone() { chips.forEach { it.marked = false } }

    fun add(address: String, label: String?) {
        val a = address.trim().take(64)
        if (a.isEmpty() || chips.any { org.smartiscan.mms.data.MmsDb.keyOf(it.address) == org.smartiscan.mms.data.MmsDb.keyOf(a) }) return
        val c = Chip(context, a, label ?: org.smartiscan.mms.data.Names.formatNumber(a))
        c.setOnClickListener { markNone(); c.marked = true }
        chips += c
        addView(c, childCount - 1)
        onChanged?.invoke()
    }

    fun remove(c: Chip) { chips.remove(c); removeView(c); onChanged?.invoke(); requestLayout() }

    fun commit() {
        val t = edit.text.toString().trim()
        if (t.isNotEmpty() && Chip.isValid(t)) { add(t, null); edit.setText("") }
    }

    /** Typed text counts as the last recipient. */
    fun addresses(): List<String> {
        val l = chips.filter { it.valid }.map { it.address }.toMutableList()
        val t = edit.text.toString().trim()
        if (t.isNotEmpty() && Chip.isValid(t)) l += t
        return l.distinct()
    }

    fun clear() { chips.toList().forEach { removeView(it) }; chips.clear(); edit.setText("") }

    override fun onMeasure(wm: Int, hm: Int) {
        val w = MeasureSpec.getSize(wm)
        val avail = w - paddingLeft - paddingRight
        var x = 0; var y = 0
        val maxChip = avail - gap
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v === edit) continue
            v.measure(MeasureSpec.makeMeasureSpec(maxChip, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
            if (x > 0 && x + v.measuredWidth > avail) { x = 0; y += lineH }
            x += v.measuredWidth + gap
        }
        val minEdit = context.cpx(280f)
        if (x > 0 && avail - x < minEdit) { x = 0; y += lineH }
        edit.measure(MeasureSpec.makeMeasureSpec(maxOf(minEdit, avail - x), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(chipH, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, maxOf(context.cpx(120f), y + lineH + context.cpx(30f)))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val avail = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0
        val top = context.cpx(15f)
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v === edit) continue
            if (x > 0 && x + v.measuredWidth > avail) { x = 0; y += lineH }
            v.layout(paddingLeft + x, top + y + (lineH - chipH) / 2, paddingLeft + x + v.measuredWidth, top + y + (lineH - chipH) / 2 + chipH)
            x += v.measuredWidth + gap
        }
        if (x > 0 && avail - x < context.cpx(280f)) { x = 0; y += lineH }
        edit.layout(paddingLeft + x, top + y + (lineH - chipH) / 2, paddingLeft + x + edit.measuredWidth, top + y + (lineH - chipH) / 2 + chipH)
    }
}
