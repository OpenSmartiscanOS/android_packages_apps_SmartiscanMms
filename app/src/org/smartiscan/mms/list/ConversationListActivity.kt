package org.smartiscan.mms.list

import android.app.Activity
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.ComposeActivity
import org.smartiscan.mms.data.Blocklist
import org.smartiscan.mms.data.ConvRow
import org.smartiscan.mms.data.Fmt
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.transaction.Notifier
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PressText
import org.smartiscan.mms.ui.Popover
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.MenuDialog
import org.smartiscan.mms.spam.SpamListActivity
import org.smartiscan.ui.widget.TitleBar
import java.util.concurrent.Executors

/** A11 ConversationList (MmsSmartisan-01): title bar, search, three tabs, list, edit mode (spec-a 2). */
class ConversationListActivity : Activity() {
    private lateinit var root: LinearLayout
    private lateinit var bar: TitleBar
    private lateinit var searchFake: SearchFake
    private lateinit var tabs: TabGroup
    private lateinit var list: ListView
    private lateinit var empty: View
    private lateinit var selectRow: LinearLayout
    private lateinit var selectAll: CheckCircle
    private lateinit var selectText: TextView
    private lateinit var bottom: LinearLayout
    private lateinit var btnDelete: PressText
    private lateinit var btnRead: PressText
    private lateinit var searchBar: FrameLayout
    private lateinit var searchEdit: EditText
    private lateinit var footer: TextView
    private lateinit var spamHead: FrameLayout
    private lateinit var spamRow: View
    private val io = Executors.newSingleThreadExecutor()

    private var all: List<ConvRow> = lastRows
    private var tab = 0
    private var editing = false
    private val selected = HashSet<Long>()
    private var searching = false
    private var results: List<Item> = emptyList()
    private var pop: Popover? = null
    private var gen = 0

    private class Item(val header: String?, val row: ConvRow?, val text: CharSequence?)

    private val observer = object : ContentObserver(Ui.main) {
        override fun onChange(selfChange: Boolean) { Ui.main.removeCallbacks(reload); Ui.main.postDelayed(reload, 150) }
    }
    private val reload = Runnable { load() }
    private val sendListener = { load() }

    private val visible: List<ConvRow> get() = when (tab) { 1 -> all.filter { it.cls == 1 }; 2 -> all.filter { it.cls == 0 }; else -> all }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, org.smartiscan.contacts.common.R.anim.smt_slide_in_from_right, org.smartiscan.contacts.common.R.anim.smt_slide_out_to_left)
        window.setBackgroundDrawable(Ui.pageBackground())
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val frame = FrameLayout(this)
        bar = TitleBar(this).apply { setTitle(R.string.app_title); setBackgroundColor(Color.WHITE) }
        bar.getTitleView()?.let { it.setDesignPx(50f); it.setTextColor(MC.TOPBAR); it.typeface = org.smartiscan.ui.Fonts.typeface(this, 700) }
        root.addView(bar, LinearLayout.LayoutParams(-1, cpx(120f)))
        searchBar = buildSearchBar()
        root.addView(searchBar, LinearLayout.LayoutParams(-1, cpx(120f)))
        searchBar.visibility = View.GONE

        searchFake = SearchFake(this, null).apply { setOnClickListener { enterSearch() } }
        tabs = TabGroup(this, listOf(getString(R.string.tab_all), getString(R.string.tab_notify), getString(R.string.tab_personal))) { tab = it; refresh() }
        selectRow = buildSelectRow()
        val head = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        head.addView(selectRow, LinearLayout.LayoutParams(-1, cpx(120f)))
        head.addView(searchFake, LinearLayout.LayoutParams(-1, cpx(120f)))
        head.addView(Ui.line(this, 0xFFE6E6E6.toInt(), 2f))
        head.addView(tabs, LinearLayout.LayoutParams(-1, cpx(120f)))
        selectRow.visibility = View.GONE
        root.addView(head)

        list = ListView(this).apply {
            divider = null; setBackgroundColor(Color.TRANSPARENT); cacheColorHint = 0; isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        footer = Ui.text(this, null, 50f, 0x4D000000.toInt()).apply { gravity = Gravity.CENTER; layoutParams = android.widget.AbsListView.LayoutParams(-1, cpx(150f)) }
        list.addFooterView(footer, null, false)
        // "Blocked messages" row above the conversations, only while the intercept box holds something (spec B 8.5.1, D11)
        spamHead = buildSpamHeader()
        list.addHeaderView(spamHead, null, true)
        list.adapter = adapter
        list.setOnItemClickListener { _, v, pos, _ -> if (pos == 0) { if (!editing && !searching) startActivity(Intent(this, SpamListActivity::class.java)) } else onRowClick(pos - 1) }
        list.setOnItemLongClickListener { _, v, pos, _ -> if (pos > 0) onRowLong(v, pos - 1); true }
        frame.addView(list, FrameLayout.LayoutParams(-1, -1))
        empty = buildEmpty()
        frame.addView(empty, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { bottomMargin = cpx(150f) })
        root.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))

        bottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE); elevation = cpxF(6f) }
        btnDelete = PressText(this).apply { text = getString(R.string.delete); enabledColor = MC.RED; setOnClickListener { deleteSelected() } }
        btnRead = PressText(this).apply { text = getString(R.string.mark_unread); setOnClickListener { markSelected() } }
        bottom.addView(btnDelete, LinearLayout.LayoutParams(0, cpx(127.5f), 1f)); bottom.addView(btnRead, LinearLayout.LayoutParams(0, cpx(127.5f), 1f))
        bottom.visibility = View.GONE
        root.addView(bottom, LinearLayout.LayoutParams(-1, -2))

        root.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = i.getInsets(WindowInsets.Type.ime()).bottom
            v.setPadding(0, b.top, 0, maxOf(b.bottom, ime)); WindowInsets.CONSUMED
        }
        root.setBackgroundColor(MC.PAGE)
        setContentView(root)
        applyBar()
        refresh()
    }

    private fun buildSelectRow() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setBackgroundColor(Color.WHITE)
        selectAll = CheckCircle(this@ConversationListActivity)
        addView(selectAll, LinearLayout.LayoutParams(cpx(90f), cpx(90f)).apply { leftMargin = cpx(30f) })
        addView(View(context).apply { setBackgroundColor(0xFFE0E0E0.toInt()) }, LinearLayout.LayoutParams(cpx(2f), cpx(47f)).apply { leftMargin = cpx(28f) })
        selectText = Ui.text(context, null, 33.75f, 0x80000000.toInt())
        addView(selectText, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = cpx(29f) })
        setOnClickListener {
            val rows = visible
            if (selected.size == rows.size) selected.clear() else { selected.clear(); rows.forEach { selected += it.threadId } }
            updateEditUi(); adapter.notifyDataSetChanged()
        }
    }

    private fun buildSearchBar() = FrameLayout(this).apply {
        setBackgroundColor(Color.WHITE)
        val pill = FrameLayout(context).apply { background = round(0xFFF5F5F5.toInt(), cpxF(38f), cpx(2f), 0xFFE4E4E4.toInt()) }
        addView(pill, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = cpx(15f); rightMargin = cpx(120f); topMargin = cpx(22f); bottomMargin = cpx(22f) })
        pill.addView(ImageView(context).apply { setImageDrawable(CGlyph(CGlyph.Kind.SEARCH, 0xFF8A8A8A.toInt())) },
            FrameLayout.LayoutParams(cpx(48f), cpx(48f), Gravity.CENTER_VERTICAL).apply { leftMargin = cpx(25f) })
        searchEdit = EditText(context).apply {
            background = null; setSingleLine(); hint = getString(R.string.search_hint); setHintTextColor(MC.HINT); setDesignPx(40f); setTextColor(MC.NAME)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH; setPadding(0, 0, cpx(60f), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { Ui.main.removeCallbacks(doSearch); Ui.main.postDelayed(doSearch, 250) }
            })
        }
        pill.addView(searchEdit, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = cpx(90f) })
        pill.addView(Ui.glyph(context, "search.clear", CGlyph.Kind.CLEAR, 0xFFC8C8C8.toInt(), 20f).apply { setOnClickListener { searchEdit.setText("") } },
            FrameLayout.LayoutParams(cpx(80f), cpx(80f), Gravity.END or Gravity.CENTER_VERTICAL))
        addView(Ui.titleIcon(context, "app.dialer.title.cancel", CGlyph.Kind.CANCEL) { exitSearch() }, FrameLayout.LayoutParams(cpx(90f), cpx(90f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = cpx(15f) })
    }

    private fun buildEmpty() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
        addView(Ui.glyph(context, "empty", CGlyph.Kind.MESSAGE, 0xFFD4D4D4.toInt(), 80f), LinearLayout.LayoutParams(cpx(350f), cpx(350f)))
        addView(Ui.text(context, getString(R.string.empty_title), 50f, 0x33000000, true).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = cpx(10f) })
        addView(Ui.text(context, getString(R.string.empty_sub), 37.5f, 0x26000000).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = cpx(12f) })
    }

    private fun applyBar() {
        bar.removeAllLeftViews(); bar.removeAllRightViews()
        if (editing) {
            bar.addLeftView(Ui.titleIcon(this, "app.dialer.title.cancel", CGlyph.Kind.CANCEL) { setEditing(false) })
        } else {
            if (visible.isNotEmpty() || all.isNotEmpty()) bar.addLeftView(Ui.titleIcon(this, "app.dialer.title.select", CGlyph.Kind.SELECT) { setEditing(true) })
            bar.addRightView(Ui.titleIcon(this, "app.mms.title.write", CGlyph.Kind.EDIT) { startActivity(Intent(this, ComposeActivity::class.java)) })
        }
    }

    private fun setEditing(on: Boolean) {
        editing = on; selected.clear()
        selectRow.visibility = if (on) View.VISIBLE else View.GONE
        searchFake.visibility = if (on) View.GONE else View.VISIBLE
        tabs.visibility = if (on) View.GONE else View.VISIBLE
        bottom.visibility = if (on) View.VISIBLE else View.GONE
        applyBar(); updateEditUi(); adapter.notifyDataSetChanged()
    }

    private fun updateEditUi() {
        val rows = visible
        selectText.text = getString(R.string.selected_conversations, selected.size, rows.size)
        selectAll.checked = rows.isNotEmpty() && selected.size == rows.size
        btnDelete.isEnabled = selected.isNotEmpty(); btnRead.isEnabled = selected.isNotEmpty()
        val allUnread = rows.filter { it.threadId in selected }.all { it.unread }
        btnRead.text = getString(if (selected.isNotEmpty() && allUnread) R.string.mark_read else R.string.mark_unread)
    }

    // ---- data ----

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Uri.parse("content://mms-sms/"), true, observer)
        SendCoordinator.addListener(sendListener)
        org.smartiscan.mms.MmsApp.listFront = true
        load()
    }

    override fun onPause() {
        super.onPause()
        org.smartiscan.mms.MmsApp.listFront = false
        contentResolver.unregisterContentObserver(observer)
        SendCoordinator.removeListener(sendListener)
        pop?.dismiss()
    }

    private fun buildSpamHeader(): FrameLayout {
        val h = FrameLayout(this)
        val row = FrameLayout(this).apply { setBackgroundColor(Color.WHITE); isClickable = false; visibility = View.GONE }
        val icon = Ui.glyph(this, "spam.avatar", CGlyph.Kind.CANCEL, 0xFFD44D44.toInt(), 22f)
        row.addView(icon, FrameLayout.LayoutParams(cpx(95f), cpx(95f), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = cpx(25f) })
        row.addView(Ui.text(this, getString(R.string.spam_title), 40f, MC.NAME).apply { setSingleLine() },
            FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL).apply { leftMargin = cpx(190f); rightMargin = cpx(20f) })
        row.addView(Ui.glyph(this, "conv.arrow", CGlyph.Kind.CHEVRON, 0xFFB2B2B2.toInt()), FrameLayout.LayoutParams(cpx(15f), cpx(25f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = cpx(30f) })
        row.addView(View(this).apply { setBackgroundColor(0xFFEAEAEA.toInt()) }, FrameLayout.LayoutParams(-1, 1, Gravity.BOTTOM).apply { leftMargin = cpx(150f) })
        h.addView(row, FrameLayout.LayoutParams(-1, cpx(150f)))
        spamRow = row
        return h
    }

    private fun updateSpamHeader() {
        io.execute {
            val n = try { org.smartiscan.mms.intercept.InterceptDb.get(this).blockedCount() } catch (e: Exception) { 0 }
            runOnUiThread {
                spamRow.visibility = if (n > 0 && !searching) View.VISIBLE else View.GONE
                spamRow.alpha = if (editing) 0.3f else 1f
            }
        }
    }

    private fun load() {
        updateSpamHeader()
        val g = ++gen
        io.execute {
            val rows = try { Repo.loadConversations(this) } catch (e: Exception) { return@execute }
            runOnUiThread { if (g == gen && !isDestroyed) { all = rows; lastRows = rows; refresh() } }
        }
    }

    private fun refresh() {
        val rows = visible
        if (::spamRow.isInitialized) { spamRow.alpha = if (editing) 0.3f else 1f; if (searching) spamRow.visibility = View.GONE else updateSpamHeader() }
        empty.visibility = if (rows.isEmpty() && !searching) View.VISIBLE else View.GONE
        footer.text = if (rows.isEmpty() || searching) "" else getString(R.string.conversation_count, rows.size)
        footer.visibility = if (rows.isEmpty() || searching) View.GONE else View.VISIBLE
        if (editing) { selected.retainAll(rows.map { it.threadId }.toSet()); updateEditUi() }
        applyBar()
        adapter.notifyDataSetChanged()
    }

    // ---- list ----

    private val adapter = object : BaseAdapter() {
        override fun getCount() = if (searching) results.size else visible.size
        override fun getItem(p: Int): Any = if (searching) results[p] else visible[p]
        override fun getItemId(p: Int) = if (searching) p.toLong() else visible[p].threadId
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (searching && results[p].header != null) 1 else 0
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            if (searching) {
                val it = results[p]
                if (it.header != null) {
                    val t = (cv as? TextView) ?: Ui.text(this@ConversationListActivity, null, 33.75f, 0x80000000.toInt()).apply {
                        gravity = Gravity.CENTER_VERTICAL; setPadding(cpx(30f), 0, cpx(30f), 0); setBackgroundColor(0xFFF5F5F5.toInt())
                        layoutParams = android.widget.AbsListView.LayoutParams(-1, cpx(75f))
                    }
                    t.text = it.header; return t
                }
                val v = (cv as? ConversationRowView) ?: ConversationRowView(this@ConversationListActivity)
                v.setEditing(false, false)
                v.bind(it.row!!, it.text ?: it.row.snippet, Fmt.listDate(this@ConversationListActivity, it.row.date))
                return v
            }
            val r = visible[p]
            val v = (cv as? ConversationRowView) ?: ConversationRowView(this@ConversationListActivity)
            v.setEditing(editing, r.threadId in selected); v.hold = false
            v.bind(r, summary(r), Fmt.listDate(this@ConversationListActivity, r.date))
            return v
        }
    }

    private fun summary(r: ConvRow): CharSequence = r.draft ?: r.snippet

    private fun onRowClick(pos: Int) {
        if (pos >= adapter.count) return
        if (searching) { results[pos].row?.let { open(it) }; return }
        val r = visible[pos]
        if (editing) {
            if (!selected.add(r.threadId)) selected.remove(r.threadId)
            updateEditUi(); adapter.notifyDataSetChanged()
        } else open(r)
    }

    private fun open(r: ConvRow) {
        if (searching) hideIme()
        startActivity(Intent(this, ComposeActivity::class.java).putExtra("thread_id", r.threadId))
    }

    private fun onRowLong(v: View, pos: Int) {
        if (editing || searching || pos >= visible.size) return
        val r = visible[pos]
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        (v as? ConversationRowView)?.hold = true
        val items = ArrayList<Popover.Item>()
        items += Popover.Item(getString(R.string.delete), "delete", CGlyph.Kind.TRASH) { confirmDelete(listOf(r)) }
        items += if (r.unread) Popover.Item(getString(R.string.mark_read), "read", CGlyph.Kind.CHECK_MARK) { markRead(r, true) }
                 else Popover.Item(getString(R.string.mark_unread), "unread", CGlyph.Kind.CHECK_MARK) { markRead(r, false) }
        items += if (r.favorite) Popover.Item(getString(R.string.unfavorite), "unfavorite", CGlyph.Kind.STAR_OFF) { favorite(r, false) }
                 else Popover.Item(getString(R.string.favorite), "favorite", CGlyph.Kind.STAR) { favorite(r, true) }
        if (r.addresses.size == 1) {
            io.execute {
                val blocked = Blocklist.isBlocked(this, r.addresses[0])
                runOnUiThread {
                    items += if (blocked) Popover.Item(getString(R.string.remove_from_blacklist), "unblock", CGlyph.Kind.CANCEL) { block(r, false) }
                             else Popover.Item(getString(R.string.add_to_blacklist), "block", CGlyph.Kind.CANCEL) { block(r, true) }
                    showPop(v, items, loc[1], loc[1] + v.height)
                }
            }
        } else showPop(v, items, loc[1], loc[1] + v.height)
    }

    private fun showPop(v: View, items: List<Popover.Item>, top: Int, bottomY: Int) {
        pop = Popover(this).also { it.show(v, items, top, bottomY) { (v as? ConversationRowView)?.hold = false } }
    }

    private fun confirmDelete(rows: List<ConvRow>) {
        val d = MenuDialog(this)
        d.titleView.text = if (rows.size == 1) getString(R.string.delete_one_title) else getString(R.string.delete_many_title, rows.size)
        d.setPositiveButton(getString(R.string.confirm_delete)) { doDelete(rows) }
        d.show()
    }

    private fun doDelete(rows: List<ConvRow>) {
        io.execute {
            val locked = rows.any { Repo.hasLocked(this, it.threadId) }
            runOnUiThread {
                if (locked) {
                    val d = MenuDialog(this); d.titleView.text = getString(R.string.confirm_delete_locked)
                    d.setPositiveButton(getString(R.string.confirm_delete)) { reallyDelete(rows) }; d.show()
                } else reallyDelete(rows)
            }
        }
    }

    private fun reallyDelete(rows: List<ConvRow>) {
        io.execute {
            rows.forEach { Repo.deleteConversation(this, it.threadId) }
            Notifier.update(this)
            runOnUiThread { all = all.filter { a -> rows.none { it.threadId == a.threadId } }; lastRows = all; if (editing) setEditing(false) else refresh(); load() }
        }
    }

    private fun markRead(r: ConvRow, read: Boolean) {
        io.execute {
            if (read) Repo.markRead(this, r.threadId) else Repo.setManualUnread(this, r.threadId, r.addresses, true)
            Notifier.update(this); load()
        }
    }

    private fun markSelected() {
        val rows = visible.filter { it.threadId in selected }
        val toRead = rows.all { it.unread }
        io.execute {
            rows.forEach { if (toRead) Repo.markRead(this, it.threadId) else Repo.setManualUnread(this, it.threadId, it.addresses, true) }
            Notifier.update(this)
            runOnUiThread { setEditing(false) }; load()
        }
    }

    private fun deleteSelected() { confirmDelete(visible.filter { it.threadId in selected }) }

    private fun favorite(r: ConvRow, on: Boolean) { io.execute { try { Repo.setFavorite(this, r.threadId, r.addresses, on) } catch (e: Exception) { android.util.Log.w("SmtMms", "favorite", e) }; runOnUiThread { load() } } }

    private fun block(r: ConvRow, on: Boolean) {
        io.execute {
            val ok = if (on) Blocklist.add(this, r.addresses[0]) else Blocklist.remove(this, r.addresses[0])
            runOnUiThread { if (ok) Ui.toast(this, if (on) R.string.toast_join_blacklist_done else R.string.toast_remove_blacklist_done) }
        }
    }

    // ---- search ----

    private fun enterSearch() {
        searching = true
        bar.visibility = View.GONE; searchBar.visibility = View.VISIBLE; searchFake.visibility = View.GONE
        results = emptyList(); refresh()
        searchEdit.requestFocus()
        searchEdit.post { getSystemService(InputMethodManager::class.java).showSoftInput(searchEdit, 0) }
    }

    private fun exitSearch() {
        hideIme()
        Ui.main.removeCallbacks(doSearch)
        searching = false
        searchEdit.setText("")
        bar.visibility = View.VISIBLE; searchBar.visibility = View.GONE; searchFake.visibility = View.VISIBLE
        refresh()
    }

    private fun hideIme() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(searchEdit.windowToken, 0) }

    private val doSearch = Runnable {
        val key = searchEdit.text.toString().trim().take(100)
        if (key.isEmpty()) { results = emptyList(); refresh(); return@Runnable }
        val g = ++gen
        io.execute {
            val k = key.lowercase()
            val byName = all.filter { r -> r.name.lowercase().contains(k) || r.addresses.any { org.smartiscan.contacts.common.ContactMatcher.digitsOf(it).contains(org.smartiscan.contacts.common.ContactMatcher.digitsOf(key).ifEmpty { "\u0000" }) } ||
                org.smartiscan.contacts.common.ContactMatcher.match(key, r.name, r.addresses) != null }
            val hits = LinkedHashMap<Long, String>()
            try {
                contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf("thread_id", "body"), "body LIKE ? ESCAPE '\\'",
                    arrayOf("%" + key.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"), "date DESC LIMIT 200")?.use {
                    while (it.moveToNext()) hits.putIfAbsent(it.getLong(0), it.getString(1) ?: "")
                }
            } catch (e: Exception) { }
            val out = ArrayList<Item>()
            if (byName.isNotEmpty()) { out += Item(getString(R.string.search_match_contact), null, null); byName.forEach { out += Item(null, it, null) } }
            val msgRows = hits.entries.mapNotNull { e -> all.firstOrNull { it.threadId == e.key }?.let { it to e.value } }
            if (msgRows.isNotEmpty()) {
                out += Item(getString(R.string.search_history, msgRows.size, key), null, null)
                for ((r, body) in msgRows) out += Item(null, r, highlight(body, key))
            }
            runOnUiThread { if (g == gen && searching) { results = out; adapter.notifyDataSetChanged(); empty.visibility = View.GONE
                footer.text = if (out.isEmpty()) getString(R.string.empty_search) else ""; footer.visibility = if (out.isEmpty()) View.VISIBLE else View.GONE } }
        }
    }

    private fun highlight(body: String, key: String): CharSequence {
        val s = SpannableString(body.replace('\n', ' ').take(200))
        var i = s.toString().lowercase().indexOf(key.lowercase())
        while (i >= 0 && i < s.length) {
            s.setSpan(ForegroundColorSpan(MC.HIGHLIGHT), i, minOf(s.length, i + key.length), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = s.toString().lowercase().indexOf(key.lowercase(), i + key.length)
        }
        return s
    }

    override fun onBackPressed() {
        when {
            searching -> exitSearch()
            editing -> setEditing(false)
            else -> super.onBackPressed()
        }
    }

    companion object { private var lastRows: List<ConvRow> = emptyList() }
}
