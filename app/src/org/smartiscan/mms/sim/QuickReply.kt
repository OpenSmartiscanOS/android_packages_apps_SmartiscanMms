package org.smartiscan.mms.sim

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.mms.R
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PageActivity
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.AlertDialog
import org.smartiscan.ui.widget.TextField

/** Private quick reply library (spec-a 3.5, table `quick_reply`). */
object QuickStore {
    const val MAX = 50
    class Item(val id: Long, var text: String)

    fun load(ctx: Context): List<Item> {
        val out = ArrayList<Item>()
        MmsDb.get(ctx).readableDatabase.rawQuery("SELECT id, text FROM quick_reply ORDER BY position, id", null).use { while (it.moveToNext()) out += Item(it.getLong(0), it.getString(1)) }
        return out
    }

    fun add(ctx: Context, text: String): Boolean {
        val db = MmsDb.get(ctx).writableDatabase
        if (load(ctx).size >= MAX) return false
        db.insert("quick_reply", null, ContentValues().apply { put("text", text.take(500)); put("position", Int.MAX_VALUE / 2); put("is_preset", 0); put("created_at", System.currentTimeMillis()) })
        renumber(ctx, load(ctx)); return true
    }

    fun update(ctx: Context, id: Long, text: String) { MmsDb.get(ctx).writableDatabase.execSQL("UPDATE quick_reply SET text=? WHERE id=?", arrayOf<Any?>(text.take(500), id)) }
    fun delete(ctx: Context, id: Long) { MmsDb.get(ctx).writableDatabase.execSQL("DELETE FROM quick_reply WHERE id=?", arrayOf<Any?>(id)) }
    fun renumber(ctx: Context, list: List<Item>) {
        val db = MmsDb.get(ctx).writableDatabase
        list.forEachIndexed { i, it -> db.execSQL("UPDATE quick_reply SET position=$i WHERE id=${it.id}") }
    }
}

/** A11 ComposeMessageQuickText: list of cards, edit mode with delete / pencil / drag (spec-a 3.5). */
class QuickReplyActivity : PageActivity() {
    private lateinit var col: LinearLayout
    private var items = ArrayList<QuickStore.Item>()
    private var editing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.quick_title))
        val sc = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(cpx(30f), cpx(50f), cpx(30f), cpx(40f)); clipToPadding = false }
        sc.addView(col)
        content.addView(sc, FrameLayout.LayoutParams(-1, -1))
        items = ArrayList(QuickStore.load(this))
        render(); applyBar()
    }

    private fun applyBar() {
        bar.removeAllLeftViews(); bar.removeAllRightViews()
        closeIcon { setResult(RESULT_CANCELED); finish() }
        if (editing) bar.addRightView(Ui.text(this, getString(R.string.done), 40f, MC.PRESSED, true).apply {
            setPadding(cpx(20f), 0, cpx(20f), 0); gravity = Gravity.CENTER; layoutParams = android.widget.RelativeLayout.LayoutParams(-2, cpx(90f)); setOnClickListener { editing = false; QuickStore.renumber(this@QuickReplyActivity, items); render(); applyBar() } })
        else bar.addRightView(Ui.titleIcon(this, "app.contacts.edit", CGlyph.Kind.EDIT) { editing = true; render(); applyBar() })
    }

    private fun render() {
        col.removeAllViews()
        for (it in items) col.addView(card(it), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = cpx(18f) })
        val add = FrameLayout(this).apply {
            isClickable = true
            background = mmsDrawable("quick.card_bg") ?: round(Color.WHITE, cpxF(14f), cpx(2f), 0xFFE4E4E4.toInt())
            elevation = cpxF(3f)
            addView(Ui.glyph(context, "quick.add", CGlyph.Kind.PLUS_ROUND, 0xFF8BC34A.toInt(), 12f), FrameLayout.LayoutParams(cpx(80f), cpx(80f), Gravity.CENTER_VERTICAL).apply { leftMargin = cpx(20f) })
            addView(Ui.text(context, getString(R.string.quick_add), 40f, MC.NAME), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            setOnClickListener { edit(null) }
        }
        col.addView(add, LinearLayout.LayoutParams(-1, cpx(135f)))
    }

    private fun card(q: QuickStore.Item): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; isClickable = true
            background = mmsDrawable("quick.card_bg") ?: round(Color.WHITE, cpxF(14f), cpx(2f), 0xFFE4E4E4.toInt())
            elevation = cpxF(3f); minimumHeight = cpx(135f)
            setPadding(cpx(45f), cpx(34f), cpx(45f), cpx(34f))
        }
        if (editing) row.addView(Ui.glyph(this, "quick.remove", CGlyph.Kind.MINUS, 0xFFE8493F.toInt(), 0f).apply {
            setOnClickListener { QuickStore.delete(this@QuickReplyActivity, q.id); items.remove(q); render() }
        }, LinearLayout.LayoutParams(cpx(80f), cpx(80f)).apply { marginEnd = cpx(20f) })
        row.addView(Ui.text(this, q.text, 40f, MC.NAME).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, -2, 1f))
        if (editing) {
            row.addView(Ui.glyph(this, "app.contacts.edit", CGlyph.Kind.EDIT, 0xFF8A8A8A.toInt(), 22f).apply { setOnClickListener { _ -> edit(q) } }, LinearLayout.LayoutParams(cpx(80f), cpx(80f)))
            val h = Ui.glyph(this, "quick.move", CGlyph.Kind.DRAG, 0xFFB0B0B0.toInt(), 22f)
            var lastY = 0f
            h.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { lastY = e.rawY; row.elevation = cpxF(10f); true }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = e.rawY - lastY
                        val idx = col.indexOfChild(row)
                        if (dy > row.height * 0.6f && idx < items.size - 1) { swap(idx, idx + 1, row); lastY = e.rawY }
                        else if (dy < -row.height * 0.6f && idx > 0) { swap(idx, idx - 1, row); lastY = e.rawY }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { row.elevation = 0f; true }
                    else -> false
                }
            }
            row.addView(h, LinearLayout.LayoutParams(cpx(75f), cpx(120f)))
        } else row.setOnClickListener { _ -> setResult(RESULT_OK, Intent().putExtra("text", q.text)); finish() }
        return row
    }

    private fun swap(a: Int, b: Int, row: View) {
        val t = items.removeAt(a); items.add(b, t)
        col.removeView(row); col.addView(row, b, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = cpx(18f) })
    }

    private fun edit(item: QuickStore.Item?) {
        if (item == null && items.size >= QuickStore.MAX) { Ui.toast(this, R.string.quick_max); return }
        val f = TextField(this).apply { setText(item?.text.orEmpty()); hint = getString(R.string.quick_hint); filters = arrayOf(InputFilter.LengthFilter(500)); minLines = 3; gravity = Gravity.TOP }
        val box = FrameLayout(this).apply { setPadding(cpx(45f), 0, cpx(45f), 0); addView(f, FrameLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle(if (item == null) R.string.quick_add else R.string.quick_edit).setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val t = f.text.toString().trim()
                if (t.isNotEmpty()) {
                    if (item == null) QuickStore.add(this, t) else QuickStore.update(this, item.id, t)
                    items = ArrayList(QuickStore.load(this)); render()
                }
            }.show()
    }
}
