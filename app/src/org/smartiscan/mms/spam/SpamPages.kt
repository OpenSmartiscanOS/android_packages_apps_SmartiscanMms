package org.smartiscan.mms.spam

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.BubbleDrawable
import org.smartiscan.mms.data.ConvRow
import org.smartiscan.mms.data.Flags
import org.smartiscan.mms.data.Fmt
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.intercept.InterceptDb
import org.smartiscan.mms.intercept.InterceptDecider
import org.smartiscan.mms.list.ConversationRowView
import org.smartiscan.mms.settings.CardColumn
import org.smartiscan.mms.settings.SettingRow
import org.smartiscan.mms.ui.Clicks
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PageActivity
import org.smartiscan.mms.ui.PressText
import org.smartiscan.mms.ui.Popover
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.AlertDialog
import org.smartiscan.ui.app.MenuDialog
import org.smartiscan.ui.widget.TextField
import java.util.concurrent.Executors

private val spamIo = Executors.newSingleThreadExecutor()

/** Intercept box (A11 SpamConversationList, spec B 8.5.2): one row per number, newest first, edit mode to delete / mark. */
class SpamListActivity : PageActivity() {
    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var footer: TextView
    private lateinit var bottomBar: LinearLayout
    private lateinit var btnDelete: PressText
    private lateinit var btnRead: PressText
    private var groups: List<InterceptDb.Group> = emptyList()
    private var names = HashMap<String, Pair<String, String?>>()
    private var editing = false
    private val selected = HashSet<String>()
    private var pop: Popover? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = buildPage(getString(R.string.spam_title), Ui.pageBackground())
        backIcon()
        list = ListView(this).apply { divider = null; setBackgroundColor(Color.WHITE); isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) }
        footer = Ui.text(this, null, 50f, 0x4D000000).apply { gravity = Gravity.CENTER; layoutParams = android.widget.AbsListView.LayoutParams(-1, cpx(150f)) }
        list.addFooterView(footer, null, false)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> if (p < groups.size) click(groups[p]) }
        list.setOnItemLongClickListener { _, v, p, _ -> if (p < groups.size && !editing) menu(v, groups[p]); true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        bottomBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE); elevation = cpxF(6f); visibility = View.GONE }
        btnDelete = PressText(this).apply { text = getString(R.string.delete); enabledColor = MC.RED; setOnClickListener { confirmDelete(selected.toList()) } }
        btnRead = PressText(this).apply { text = getString(R.string.mark_read); setOnClickListener { markSelected() } }
        bottomBar.addView(btnDelete, LinearLayout.LayoutParams(0, cpx(127.5f), 1f)); bottomBar.addView(btnRead, LinearLayout.LayoutParams(0, cpx(127.5f), 1f))
        col.addView(bottomBar, LinearLayout.LayoutParams(-1, -2))
        c.addView(col, FrameLayout.LayoutParams(-1, -1))
        empty = emptyView(this, getString(R.string.spam_empty), getString(R.string.spam_empty_sub))
        c.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { bottomMargin = cpx(150f) })
        applyBar()
    }

    override fun onResume() { super.onResume(); load() }
    override fun onPause() { super.onPause(); pop?.dismiss() }

    private fun load() {
        spamIo.execute {
            val g = InterceptDb.get(this).groups()
            val nm = HashMap<String, Pair<String, String?>>()
            for (x in g) { val p = Names.lookup(this, x.address); nm[x.key] = (p.name ?: Names.formatNumber(x.address)) to p.photoUri }
            runOnUiThread { if (!isDestroyed) { groups = g; names = nm; selected.retainAll(g.map { it.key }.toSet()); refresh() } }
        }
    }

    private fun refresh() {
        empty.visibility = if (groups.isEmpty()) View.VISIBLE else View.GONE
        footer.text = if (groups.isEmpty()) "" else getString(R.string.conversation_count, groups.size)
        footer.visibility = if (groups.isEmpty()) View.GONE else View.VISIBLE
        btnDelete.isEnabled = selected.isNotEmpty(); btnRead.isEnabled = selected.isNotEmpty()
        applyBar(); adapter.notifyDataSetChanged()
    }

    private fun applyBar() {
        bar.removeAllLeftViews(); bar.removeAllRightViews()
        if (editing) {
            bar.setTitle(getString(R.string.spam_selected, selected.size, groups.size))
            bar.addLeftView(Ui.text(this, getString(R.string.cancel_btn), 40f, MC.PRESSED, true).apply { setPadding(cpx(20f), 0, cpx(20f), 0); gravity = Gravity.CENTER; layoutParams = android.widget.RelativeLayout.LayoutParams(-2, cpx(90f)); setOnClickListener { editing = false; selected.clear(); bottomBar.visibility = View.GONE; refresh() } })
        } else {
            bar.setTitle(getString(R.string.spam_title)); backIcon()
            if (groups.isNotEmpty()) bar.addRightView(Ui.text(this, getString(R.string.edit), 40f, MC.PRESSED, true).apply { setPadding(cpx(20f), 0, cpx(20f), 0); gravity = Gravity.CENTER; layoutParams = android.widget.RelativeLayout.LayoutParams(-2, cpx(90f)); setOnClickListener { editing = true; bottomBar.visibility = View.VISIBLE; refresh() } })
        }
    }

    private fun click(g: InterceptDb.Group) {
        if (editing) { if (!selected.add(g.key)) selected.remove(g.key); refresh(); return }
        startActivity(Intent(this, SpamThreadActivity::class.java).putExtra("key", g.key))
    }

    private fun menu(v: View, g: InterceptDb.Group) {
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        val items = ArrayList<Popover.Item>()
        items += Popover.Item(getString(R.string.delete), "delete", CGlyph.Kind.TRASH) { confirmDelete(listOf(g.key)) }
        items += if (g.unread > 0) Popover.Item(getString(R.string.mark_read), "read", CGlyph.Kind.CHECK_MARK) { spamIo.execute { InterceptDb.get(this).setRead(g.key, true); runOnUiThread { load() } } }
                 else Popover.Item(getString(R.string.mark_unread), "unread", CGlyph.Kind.CHECK_MARK) { spamIo.execute { InterceptDb.get(this).setRead(g.key, false); runOnUiThread { load() } } }
        spamIo.execute {
            val blocked = SpamActions.isBlocked(this, g.address)
            runOnUiThread {
                items += if (g.type == InterceptDb.TYPE_BLACKLIST || blocked) Popover.Item(getString(R.string.remove_from_blacklist), "unblock", CGlyph.Kind.CANCEL) { spamIo.execute { SpamActions.unblockAndRestore(this, g.address, g.key); runOnUiThread { load() } } }
                         else Popover.Item(getString(R.string.add_to_blacklist), "block", CGlyph.Kind.CANCEL) { spamIo.execute { org.smartiscan.mms.data.Blocklist.add(this, g.address); runOnUiThread { load() } } }
                pop = Popover(this).also { it.show(v, items, loc[1], loc[1] + v.height) { } }
            }
        }
    }

    private fun confirmDelete(keys: List<String>) {
        if (keys.isEmpty()) return
        val d = MenuDialog(this)
        d.titleView.text = if (keys.size == 1) getString(R.string.delete_one_title) else getString(R.string.delete_many_title, keys.size)
        d.setPositiveButton(getString(R.string.confirm_delete)) {
            spamIo.execute { keys.forEach { InterceptDb.get(this).deleteGroup(it) }; runOnUiThread { editing = false; selected.clear(); bottomBar.visibility = View.GONE; load() } }
        }
        d.show()
    }

    private fun markSelected() {
        val keys = selected.toList()
        spamIo.execute { keys.forEach { InterceptDb.get(this).setRead(it, true) }; runOnUiThread { load() } }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = groups.size
        override fun getItem(p: Int): Any = groups[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val g = groups[p]
            val v = (cv as? ConversationRowView) ?: ConversationRowView(this@SpamListActivity)
            val n = names[g.key]
            val row = ConvRow(g.key.hashCode().toLong(), listOf(g.address), n?.first ?: Names.formatNumber(g.address), n?.second,
                if (g.isMms) getString(R.string.mms_snippet) else g.body.orEmpty(), g.date, g.unread > 0, false, null, 0, g.key, g.count)
            v.setEditing(editing, g.key in selected); v.hold = false
            v.bind(row, row.snippet, Fmt.listDate(this@SpamListActivity, g.date))
            return v
        }
    }
}

/** Conversation of one blocked number (A11 SpamComposeMessageActivity, spec B 8.5.3): read only, "stop intercepting" at the top right. */
class SpamThreadActivity : PageActivity() {
    private lateinit var col: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var key: String
    private var address = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        key = intent.getStringExtra("key").orEmpty().take(64)
        val c = buildPage("", Ui.pageBackground().also { }); backIcon()
        root.setBackgroundColor(Color.WHITE)
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(cpx(30f), cpx(20f), cpx(30f), cpx(40f)) }
        scroll.addView(col)
        c.addView(scroll, FrameLayout.LayoutParams(-1, -1))
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        spamIo.execute {
            val db = InterceptDb.get(this)
            val msgs = db.messages(key)
            if (msgs.isEmpty()) { runOnUiThread { finish() }; return@execute }
            db.setRead(key, true)
            address = msgs.last().address
            val name = Names.displayName(this, address)
            val td = msgs.all { it.type == InterceptDb.TYPE_TD }
            runOnUiThread { if (!isDestroyed) render(msgs, if (td) getString(R.string.spam_td_title) else name) }
        }
    }

    private fun render(msgs: List<InterceptDb.Blocked>, title: String) {
        bar.setTitle(title)
        bar.removeAllRightViews()
        bar.addRightView(Ui.text(this, getString(R.string.spam_unblock), 40f, MC.PRESSED, true).apply {
            setPadding(cpx(20f), 0, cpx(20f), 0); gravity = Gravity.CENTER; layoutParams = android.widget.RelativeLayout.LayoutParams(-2, cpx(90f))
            setOnClickListener { if (!Clicks.just()) unblock() }
        })
        col.removeAllViews()
        val now = System.currentTimeMillis()
        for (m in msgs) {
            col.addView(Ui.text(this, Fmt.stamp(this, m.date, now), 26.25f, MC.GREY, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(20f); bottomMargin = cpx(11f) })
            val bd = BubbleDrawable(this, false)
            val t = Ui.text(this, if (m.isMms) getString(R.string.mms_snippet) else m.body.orEmpty(), 37.5f, MC.RECV_TEXT).apply { setLineSpacing(0f, 1.2f); maxWidth = cpx(764f); background = bd }
            val pad = android.graphics.Rect(); bd.pad(pad); t.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            if (m.isMms) t.setOnClickListener { Ui.toast(this, R.string.spam_mms_toast) }
            col.addView(t, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = cpx(10f) })
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun unblock() {
        val d = MenuDialog(this)
        d.titleView.text = getString(R.string.unblock_number_confirm)
        spamIo.execute {
            val inContacts = InterceptDecider.inContacts(this, address)
            runOnUiThread {
                val items = ArrayList<CharSequence>()
                items += getString(R.string.unblock_number)
                if (!inContacts) items += getString(R.string.unblock_and_add_number)
                d.setItems(items.toTypedArray()) { _, i -> restore(i == 1) }
                d.show()
            }
        }
    }

    private fun restore(addContact: Boolean) {
        val dlg = AlertDialog.Builder(this).setMessage(R.string.restoring_sms).setCancelable(false).show()
        spamIo.execute {
            SpamActions.unblockAndRestore(this, address, key)
            runOnUiThread {
                dlg.dismiss(); Ui.toast(this, R.string.restore_sms_completed)
                if (addContact) try { startActivity(Intent(Intent.ACTION_INSERT_OR_EDIT).setType(android.provider.ContactsContract.Contacts.CONTENT_ITEM_TYPE).putExtra(android.provider.ContactsContract.Intents.Insert.PHONE, address)) } catch (e: Exception) { }
                finish()
            }
        }
    }
}

/** "Intercept unsubscribe messages" (A11 TdSmsSettingsActivity, spec B 8.5.4) with the keyword group [新]. */
class TdSettingsActivity : PageActivity() {
    private lateinit var cc: CardColumn
    private lateinit var blackRow: SettingRow
    private lateinit var whiteRow: SettingRow
    private lateinit var kwRow: SettingRow
    private lateinit var boxRow: SettingRow

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.td_title)); backIcon()
        cc = CardColumn(this)
        content.addView(cc.scroll, FrameLayout.LayoutParams(-1, -1))
        build()
    }

    private fun build() {
        boxRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.spam_title) }) { startActivity(Intent(this, SpamListActivity::class.java)) }
        cc.end()
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.td_auto) }.asSwitch(Flags.tdIntercept(this)) { if (!Flags.set(this, Flags.TD_INTERCEPT, it)) Ui.toast(this, R.string.set_failed) })
        cc.note(getString(R.string.td_auto_note))
        blackRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.td_black_title) }) { startActivity(Intent(this, TdBlackListActivity::class.java)) }
        cc.note(getString(R.string.td_black_note))
        whiteRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.td_white_title) }) { startActivity(Intent(this, TdWhiteListActivity::class.java)) }
        cc.note(getString(R.string.td_white_tips)); cc.end()
        cc.newCard()
        cc.row(SettingRow(this).apply { title.text = getString(R.string.kw_switch) }.asSwitch(Flags.keywordIntercept(this)) { if (!Flags.set(this, Flags.KEYWORD_INTERCEPT, it)) Ui.toast(this, R.string.set_failed) })
        cc.note(getString(R.string.kw_switch_note))
        kwRow = cc.row(SettingRow(this).apply { title.text = getString(R.string.kw_title) }) { startActivity(Intent(this, KeywordListActivity::class.java)) }
        cc.end()
    }

    override fun onResume() {
        super.onResume()
        spamIo.execute {
            val db = InterceptDb.get(this)
            val b = db.tdBlackList().size; val w = db.whiteList().size; val k = db.keywords().size; val n = db.blockedCount()
            runOnUiThread {
                blackRow.value.text = getString(R.string.td_count, b); whiteRow.value.text = getString(R.string.td_count, w); kwRow.value.text = getString(R.string.td_count, k)
                boxRow.value.text = n.toString()
            }
        }
    }
}

/** Base of the three simple list pages. */
abstract class ListPage : PageActivity() {
    protected lateinit var list: ListView
    protected lateinit var emptyBox: FrameLayout
    protected var editing = false

    protected fun buildList(title: String, emptyMain: String, emptySub: String?): FrameLayout {
        val c = buildPage(title); backIcon()
        list = ListView(this).apply { divider = null; setBackgroundColor(Color.WHITE); isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) }
        c.addView(list, FrameLayout.LayoutParams(-1, -1))
        emptyBox = FrameLayout(this).apply { addView(emptyView(this@ListPage, emptyMain, emptySub), FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { bottomMargin = cpx(150f) }); visibility = View.GONE }
        c.addView(emptyBox, FrameLayout.LayoutParams(-1, -1))
        return c
    }

    /** Extra title bar buttons (right of the edit text), added after the edit button. */
    protected open fun addRightExtras() {}

    /** "Edit" / "Done" at the top right while the list has rows; [a] is notified when the mode flips. */
    protected fun refreshEdit(a: BaseAdapter, has: Boolean) {
        bar.removeAllRightViews()
        if (!has) editing = false
        if (has) bar.addRightView(Ui.text(this, getString(if (editing) R.string.done else R.string.edit), 40f, MC.PRESSED, true).apply {
            setPadding(cpx(20f), 0, cpx(20f), 0); gravity = Gravity.CENTER; layoutParams = android.widget.RelativeLayout.LayoutParams(-2, cpx(90f))
            setOnClickListener { editing = !editing; a.notifyDataSetChanged(); refreshEdit(a, true) }
        })
        addRightExtras()
    }
}

/** Intercept blacklist (A11 TdAddressBlackListActivity, spec B 8.5.5): swipe left to delete. */
class TdBlackListActivity : ListPage() {
    private var items: List<InterceptDb.Entry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildList(getString(R.string.td_black_title), getString(R.string.td_black_empty), getString(R.string.td_black_note))
        list.adapter = adapter
    }

    override fun onResume() { super.onResume(); load() }

    private fun removeKey(key: String) { spamIo.execute { InterceptDb.get(this).tdBlackRemove(key); load() } }

    private fun load() = spamIo.execute {
        val l = InterceptDb.get(this).tdBlackList()
        runOnUiThread { items = l; emptyBox.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE; adapter.notifyDataSetChanged() }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int): Any = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val e = items[p]
            val row: SwipeRow = SwipeRow(this@TdBlackListActivity) { removeKey(e.key) }
            row.bind(e.key, e.hits, getString(R.string.td_black_count, e.hits))
            return row
        }
    }
}

/** Numbers that are never intercepted (A11 TdAddressWhiteListActivity, spec B 8.5.6). */
class TdWhiteListActivity : ListPage() {
    private var items: List<InterceptDb.Entry> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildList(getString(R.string.td_white_title), getString(R.string.td_white_empty), getString(R.string.td_white_tips))
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> if (editing && p < items.size) remove(items[p].key) }
    }

    override fun onResume() { super.onResume(); load() }

    private fun remove(key: String) = spamIo.execute { InterceptDb.get(this).whiteRemove(key); load() }

    private fun load() = spamIo.execute {
        val l = InterceptDb.get(this).whiteList()
        runOnUiThread { items = l; emptyBox.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE; adapter.notifyDataSetChanged(); refreshEdit(adapter, l.isNotEmpty()) }
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int): Any = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val v = (cv as? TextRow) ?: TextRow(this@TdWhiteListActivity)
            v.text.text = Names.formatNumber(items[p].key); v.setEditing(editing)
            return v
        }
    }
}

/** Keyword library [新] (spec B 8.5.7): up to 200 keywords of up to 32 characters. */
class KeywordListActivity : ListPage() {
    private var items: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildList(getString(R.string.kw_title), getString(R.string.kw_empty), null)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> if (editing && p < items.size) remove(items[p]) }
    }

    override fun onResume() { super.onResume(); load() }

    private fun remove(kw: String) = spamIo.execute { InterceptDb.get(this).keywordRemove(kw); InterceptDecider.loadKeywords(this); load() }

    private fun load() = spamIo.execute {
        val l = InterceptDb.get(this).keywords()
        runOnUiThread { items = l; emptyBox.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE; adapter.notifyDataSetChanged(); refreshEdit(adapter, l.isNotEmpty()) }
    }

    override fun addRightExtras() { bar.addRightView(Ui.titleIcon(this, "app.mms.title.write", CGlyph.Kind.PLUS_ROUND) { add() }) }

    private fun add() {
        val f = TextField(this).apply { setSingleLine(); hint = getString(R.string.kw_hint); filters = arrayOf(android.text.InputFilter.LengthFilter(InterceptDb.MAX_KEYWORD)) }
        val box = FrameLayout(this).apply { setPadding(cpx(45f), 0, cpx(45f), 0); addView(f, FrameLayout.LayoutParams(-1, -2)) }
        AlertDialog.Builder(this).setTitle(R.string.kw_add).setView(box).setNegativeButton(R.string.cancel_btn, null)
            .setPositiveButton(R.string.set_btn) { _, _ ->
                val kw = f.text.toString().trim()
                spamIo.execute {
                    val ok = InterceptDb.get(this).keywordAdd(kw)
                    InterceptDecider.loadKeywords(this)
                    runOnUiThread { if (!ok && kw.isNotEmpty()) Ui.toast(this, R.string.kw_limit); load() }
                }
            }.show()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int): Any = items[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val v = (cv as? TextRow) ?: TextRow(this@KeywordListActivity)
            v.text.text = items[p]; v.setEditing(editing)
            return v
        }
    }
}
