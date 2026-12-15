package org.smartiscan.mms.compose

import android.animation.ValueAnimator
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.SmsMessage
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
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
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.ContactMatcher
import org.smartiscan.contacts.common.ContactsIntents
import org.smartiscan.contacts.common.ContactsLoader
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.MmsApp
import org.smartiscan.mms.R
import org.smartiscan.mms.card.CardActions
import org.smartiscan.mms.card.Parsed
import org.smartiscan.mms.data.Blocklist
import org.smartiscan.mms.data.Flags
import org.smartiscan.mms.intercept.InterceptDb
import org.smartiscan.mms.intercept.InterceptDecider
import org.smartiscan.mms.parse.CardAction
import org.smartiscan.mms.parse.CodeClipboard
import org.smartiscan.mms.parse.ParseCache
import org.smartiscan.ui.app.AlertDialog
import org.smartiscan.mms.data.Fmt
import org.smartiscan.mms.data.Kind
import org.smartiscan.mms.data.Messages
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Msg
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.data.Part
import org.smartiscan.mms.data.PersonInfo
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.popup.PopupCoordinator
import org.smartiscan.mms.sim.GroupDeliveryReportActivity
import org.smartiscan.mms.sim.QuickReplyActivity
import org.smartiscan.mms.sim.SlideshowActivity
import org.smartiscan.mms.transaction.Attachment
import org.smartiscan.mms.transaction.MmsFileProvider
import org.smartiscan.mms.transaction.MmsStore
import org.smartiscan.mms.transaction.MmsTransaction
import org.smartiscan.mms.transaction.Notifier
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PressText
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.mmsDrawable
import org.smartiscan.mms.ui.round
import org.smartiscan.ui.app.MenuDialog
import org.smartiscan.ui.widget.TitleBar
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors

/** Circle button: white face, grey ring, glyph (the "+" / X switch of the input bar). */
private class RoundGlyph(ctx: android.content.Context) : View(ctx) {
    var kind = CGlyph.Kind.ADD
        set(v) { field = v; invalidate() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFD8D8D8.toInt(); strokeWidth = ctx.cpxF(2f) }
    private val face = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val g = CGlyph(CGlyph.Kind.ADD, 0xFF6E6E6E.toInt())
    override fun onDraw(c: Canvas) {
        val r = width / 2f - 2
        c.drawCircle(width / 2f, height / 2f, r, face); c.drawCircle(width / 2f, height / 2f, r, ring)
        val gl = CGlyph(kind, 0xFF6E6E6E.toInt()); val p = (width * 0.28f).toInt()
        gl.setBounds(p, p, width - p, height - p); gl.draw(c)
    }
}

/** Send button: green plane, pale when there is nothing to send (CAP-07 / 09). */
private class SendButton(ctx: android.content.Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var active = false
        set(v) { field = v; invalidate() }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.style = Paint.Style.FILL; p.color = if (active) 0xFFE8F5D8.toInt() else 0xFFF3F8EE.toInt(); c.drawCircle(w / 2, h / 2, w / 2 - 2, p)
        p.color = if (active) 0xFF79AD31.toInt() else 0x6679AD31
        val path = android.graphics.Path().apply { moveTo(w * .26f, h * .30f); lineTo(w * .76f, h * .5f); lineTo(w * .26f, h * .70f); lineTo(w * .36f, h * .5f); close() }
        c.drawPath(path, p)
    }
}

/** Thin bar of the cancel window: fills in 4 s, linear (spec-a 4.5). */
private class SendProgress(ctx: android.content.Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = ctx.mmsDrawable("progress.bar_bg")
    private val bar = ctx.mmsDrawable("progress.bar")
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        if (track != null) { track.setBounds(0, 0, width, height); track.draw(c) } else { p.color = 0xFFE3E3E3.toInt(); c.drawRoundRect(RectF(0f, 0f, w, h), h / 2, h / 2, p) }
        val fw = (w * fraction).coerceIn(0f, w)
        if (fw > 0) {
            if (bar != null) { bar.setBounds(0, 0, fw.toInt().coerceAtLeast(height), height); bar.draw(c) }
            else { p.color = 0xFF5A8DEE.toInt(); c.drawRoundRect(RectF(0f, 0f, fw.coerceAtLeast(h), h), h / 2, h / 2, p) }
        }
    }
}

/** A11 ComposeMessageActivity: new message and conversation in one page (spec-a 3, 4, 5, 6). */
class ComposeActivity : Activity(), BubbleRow.Host, PlusPanel.Host {
    private lateinit var root: LinearLayout
    private lateinit var bar: TitleBar
    private lateinit var recipientsBox: FrameLayout
    private lateinit var chips: ChipFlow
    private lateinit var quickBar: LinearLayout
    private lateinit var history: ListView
    private lateinit var suggest: ListView
    private lateinit var attachBox: LinearLayout
    private lateinit var input: EditText
    private lateinit var counter: TextView
    private lateinit var plusBtn: RoundGlyph
    private lateinit var sendBtn: SendButton
    private lateinit var panelHost: FrameLayout
    private lateinit var panel: PlusPanel
    private lateinit var editBar: LinearLayout
    private lateinit var btnDelete: PressText
    private lateinit var btnShare: PressText
    private lateinit var btnCopy: PressText
    private lateinit var sendCenter: LinearLayout
    private lateinit var sendLabel: TextView
    private lateinit var sendProgress: SendProgress
    private var callBtn: TextView? = null
    private var contactBtn: TextView? = null
    private var blockBtn: TextView? = null

    private val io = Executors.newSingleThreadExecutor()
    private var threadId = 0L
    private var addresses: List<String> = emptyList()
    private var newMode = true
    private var items: List<Msg> = emptyList()
    private var infos: Map<String, PersonInfo> = emptyMap()
    private var title = ""
    private var gen = 0
    private val attachments = ArrayList<Attachment>()
    private var panelOpen = false
    private var selecting = false
    private val selected = HashSet<String>()
    private var windowShown = 0L
    private var anim: ValueAnimator? = null
    private var blocked = false
    private var contactId = 0L
    private var subject: String? = null
    private var sentOrCanceled = false
    private var nowMs = System.currentTimeMillis()
    private var pop: PopupWindow? = null
    private var camFile: File? = null

    private val observer = object : android.database.ContentObserver(Ui.main) {
        override fun onChange(selfChange: Boolean) { Ui.main.removeCallbacks(reloadRun); Ui.main.postDelayed(reloadRun, 120) }
    }
    private val reloadRun = Runnable { reload() }
    private val sendListener = { reload() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, org.smartiscan.contacts.common.R.anim.smt_slide_in_from_right, org.smartiscan.contacts.common.R.anim.smt_slide_out_to_left)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, org.smartiscan.contacts.common.R.anim.smt_slide_in_from_left, org.smartiscan.contacts.common.R.anim.smt_slide_out_to_right)
        build()
        handleIntent(intent, true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        saveDraft(false)
        handleIntent(intent, false)
    }

    // ---- layout ----

    private fun build() {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        bar = TitleBar(this).apply { setBackgroundColor(Color.WHITE) }
        root.addView(bar, LinearLayout.LayoutParams(-1, cpx(120f)))
        // recipients (new message)
        chips = ChipFlow(this)
        val scroll = ScrollView(this).apply { addView(chips, FrameLayout.LayoutParams(-1, -2)); isVerticalScrollBarEnabled = false }
        recipientsBox = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        val pill = FrameLayout(this).apply { background = round(0xFFF5F5F5.toInt(), cpxF(40f), cpx(2f), 0xFFE4E4E4.toInt()) }
        pill.addView(scroll, FrameLayout.LayoutParams(-1, -2).apply { rightMargin = cpx(100f); leftMargin = cpx(8f) })
        pill.addView(Ui.glyph(this, "compose.contact_add", CGlyph.Kind.PLUS_ROUND, 0xFF50B855.toInt(), 0f).apply { setOnClickListener { pickRecipients() } },
            FrameLayout.LayoutParams(cpx(90f), cpx(90f), Gravity.END or Gravity.TOP).apply { rightMargin = cpx(6f); topMargin = cpx(15f) })
        recipientsBox.addView(pill, FrameLayout.LayoutParams(-1, -2).apply { leftMargin = cpx(15f); rightMargin = cpx(15f); topMargin = cpx(15f); bottomMargin = cpx(15f) })
        root.addView(recipientsBox, LinearLayout.LayoutParams(-1, -2))
        scroll.layoutParams.height = -2
        // quick bar (conversation)
        quickBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE); setPadding(cpx(15f), cpx(22f), cpx(15f), cpx(22f)) }
        fun qb(t: Int, click: () -> Unit): TextView = Ui.text(this, getString(t), 40f, MC.TOPBAR, true).apply {
            gravity = Gravity.CENTER; background = round(0xFFFAFAFA.toInt(), cpxF(14f), cpx(2f), 0xFFDDDDDD.toInt()); isClickable = true
            setOnClickListener { if (!selecting) click() }
        }
        callBtn = qb(R.string.call) { call() }; contactBtn = qb(R.string.add_to_contact) { addContact() }; blockBtn = qb(R.string.add_to_blacklist) { blockAction() }
        for (b in listOf(callBtn!!, contactBtn!!, blockBtn!!)) quickBar.addView(b, LinearLayout.LayoutParams(0, cpx(76f), 1f).apply { marginStart = cpx(9f); marginEnd = cpx(9f) })
        root.addView(quickBar, LinearLayout.LayoutParams(-1, cpx(120f)))
        root.addView(View(this).apply { setBackgroundColor(0x14000000) }, LinearLayout.LayoutParams(-1, cpx(2f)))
        // history
        val mid = FrameLayout(this)
        history = ListView(this).apply {
            divider = null; setBackgroundColor(Color.WHITE); isVerticalScrollBarEnabled = false; cacheColorHint = 0
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT); transcriptMode = ListView.TRANSCRIPT_MODE_NORMAL
            setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_DOWN) { if (panelOpen) setPanel(false); hideIme() }; false }
        }
        history.adapter = adapter
        mid.addView(history, FrameLayout.LayoutParams(-1, -1))
        suggest = ListView(this).apply { divider = null; setBackgroundColor(Color.WHITE); visibility = View.GONE; selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) }
        mid.addView(suggest, FrameLayout.LayoutParams(-1, -1))
        root.addView(mid, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(View(this).apply { setBackgroundColor(0xFFE6E6E6.toInt()) }, LinearLayout.LayoutParams(-1, cpx(2f)))
        // attachment area
        attachBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(cpx(30f), cpx(15f), cpx(30f), cpx(10f)) }
        root.addView(attachBox, LinearLayout.LayoutParams(-1, -2))
        // input bar
        val inputBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(cpx(15f), cpx(15f), cpx(15f), cpx(15f)); setBackgroundColor(Color.WHITE) }
        plusBtn = RoundGlyph(this).apply { setOnClickListener { setPanel(!panelOpen) } }
        inputBar.addView(plusBtn, LinearLayout.LayoutParams(cpx(75f), cpx(75f)).apply { gravity = Gravity.BOTTOM; bottomMargin = cpx(7f); marginStart = cpx(7f); marginEnd = cpx(7f) })
        val box = FrameLayout(this).apply {
            background = mmsDrawable("compose.input_bg") ?: round(0xFFF5F5F5.toInt(), cpxF(45f), cpx(2f), 0xFFE0E0E0.toInt())
        }
        input = EditText(this).apply {
            background = null; setDesignPx(37.5f); setTextColor(MC.EDITOR); setHintTextColor(MC.HINT); hint = getString(R.string.type_message)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5; includeFontPadding = false; setPadding(cpx(36f), cpx(21f), cpx(36f), cpx(21f)); minHeight = cpx(90f)
            setOnClickListener { if (panelOpen) setPanel(false) }
            setOnFocusChangeListener { _, f -> if (f && panelOpen) setPanel(false) }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { updateSend() }
            })
        }
        box.addView(input, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        inputBar.addView(box, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = cpx(4f); marginEnd = cpx(4f) })
        val sendHolder = FrameLayout(this)
        counter = Ui.text(this, null, 25f, 0xFF8C919B.toInt(), true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        sendBtn = SendButton(this).apply {
            setOnClickListener { onSend() }
            setOnLongClickListener { showSchedulePopup(); true }
        }
        sendHolder.addView(sendBtn, FrameLayout.LayoutParams(cpx(75f), cpx(75f), Gravity.BOTTOM))
        sendHolder.addView(counter, FrameLayout.LayoutParams(cpx(90f), -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = -cpx(18f) })
        inputBar.addView(sendHolder, LinearLayout.LayoutParams(cpx(80f), -2).apply { gravity = Gravity.BOTTOM; bottomMargin = cpx(7f); marginStart = cpx(7f); marginEnd = cpx(7f) })
        root.addView(inputBar, LinearLayout.LayoutParams(-1, -2))
        // plus panel + edit bar
        panelHost = FrameLayout(this).apply { clipChildren = true }
        panel = PlusPanel(this, this)
        panelHost.addView(panel, FrameLayout.LayoutParams(-1, cpx(630f)))
        panelHost.visibility = View.GONE
        root.addView(panelHost, LinearLayout.LayoutParams(-1, 0))
        editBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(Color.WHITE); elevation = cpxF(6f); visibility = View.GONE }
        btnDelete = PressText(this).apply { enabledColor = MC.RED; setOnClickListener { deleteSelected() } }
        btnShare = PressText(this).apply { setOnClickListener { shareSelected() } }
        btnCopy = PressText(this).apply { setOnClickListener { copySelected() } }
        for (b in listOf(btnDelete, btnShare, btnCopy)) editBar.addView(b, LinearLayout.LayoutParams(0, cpx(127.5f), 1f))
        root.addView(editBar, LinearLayout.LayoutParams(-1, -2))
        // title center during the cancel window
        sendCenter = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        sendLabel = Ui.text(this, null, 26.25f, MC.TOPBAR).apply { gravity = Gravity.CENTER; setSingleLine() }
        sendProgress = SendProgress(this)
        sendCenter.addView(sendLabel, LinearLayout.LayoutParams(-2, -2))
        sendCenter.addView(sendProgress, LinearLayout.LayoutParams(cpx(300f), cpx(16f)).apply { topMargin = cpx(10f) })
        sendCenter.layoutParams = android.widget.RelativeLayout.LayoutParams(-2, -2).apply { addRule(android.widget.RelativeLayout.CENTER_IN_PARENT) }
        root.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = i.getInsets(WindowInsets.Type.ime()).bottom
            v.setPadding(0, b.top, 0, maxOf(b.bottom, ime)); WindowInsets.CONSUMED
        }
        setContentView(root)
        chips.onChanged = { updateSend(); updateTitle() }
        chips.onQuery = { q -> query(q) }
        updateSend()
    }

    private fun styleTitle() { bar.getTitleView()?.let { it.setDesignPx(50f); it.setTextColor(MC.TOPBAR); it.typeface = org.smartiscan.ui.Fonts.typeface(this, 700); it.setSingleLine(); it.ellipsize = android.text.TextUtils.TruncateAt.END } }

    private fun updateBar() {
        bar.removeAllLeftViews(); bar.removeAllRightViews()
        val cancelWin = windowShown != 0L
        if (newMode) bar.addLeftView(Ui.titleIcon(this, "widget.titlebar.back", CGlyph.Kind.BACK) { finish() })
        else bar.addLeftView(Ui.titleIcon(this, "app.dialer.title.cancel", CGlyph.Kind.CANCEL) { finish() })
        if (cancelWin) bar.addRightView(Ui.titleIcon(this, "title.cancel_red", CGlyph.Kind.CANCEL, MC.RED) { cancelWindow() }.also { if (mmsDrawable("title.cancel_red") == null) it.background = round(0xFFFBE3E3.toInt(), cpxF(16f)) })
        else if (selecting) bar.addRightView(Ui.titleIcon(this, "app.dialer.title.cancel", CGlyph.Kind.CANCEL) { setSelecting(false) })
        else if (!newMode && items.isNotEmpty()) bar.addRightView(Ui.titleIcon(this, "app.dialer.title.select", CGlyph.Kind.SELECT) { setSelecting(true) })
        if (cancelWin) bar.setCenterView(sendCenter) else { bar.setTitle(title); styleTitle() }
    }

    private fun updateTitle() {
        title = if (newMode) { val a = chips.addresses(); if (a.isEmpty()) getString(R.string.new_message) else chips.chips.joinToString("、") { it.text } }
                else if (addresses.size > 1) getString(R.string.group_title) else if (addresses.isEmpty()) "" else infos[addresses[0]]?.name ?: Names.formatNumber(addresses[0])
        if (windowShown == 0L) { bar.setTitle(title); styleTitle() }
    }

    // ---- intent ----

    private fun handleIntent(i: Intent, first: Boolean) {
        val tid = i.getLongExtra("thread_id", 0).takeIf { it != 0L } ?: i.data?.let { u -> if (u.toString().startsWith("content://mms-sms/conversations/")) u.lastPathSegment?.toLongOrNull() else null } ?: 0L
        var addrs = ArrayList<String>()
        i.data?.let { u ->
            if (u.scheme in listOf("sms", "smsto", "mms", "mmsto")) u.schemeSpecificPart.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { addrs += it.take(64) }
        }
        i.getStringExtra("address")?.takeIf { tid == 0L }?.split(',', ';')?.forEach { if (it.isNotBlank()) addrs += it.trim().take(64) }
        i.getStringExtra("sms_body")?.let { input.setText(it.take(20000)) }
        i.getStringExtra(Intent.EXTRA_TEXT)?.let { input.setText(it.take(20000)) }
        subject = i.getStringExtra("subject")?.take(200)
        @Suppress("DEPRECATION")
        val streams = ArrayList<Uri>().also { l ->
            i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { l += it }
            i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { l += it }
        }
        if (streams.isNotEmpty()) addAttachments(streams, i.type)
        io.execute {
            val resolvedTid: Long; val resolvedAddrs: List<String>
            if (tid != 0L) { resolvedTid = tid; resolvedAddrs = Repo.addressesOfThread(this, tid) }
            else if (addrs.isNotEmpty()) {
                val t = Repo.threadIdFor(this, addrs)
                val count = if (t != 0L) Repo.conversationOf(this, t)?.count ?: 0 else 0
                resolvedTid = if (count > 0) t else 0L; resolvedAddrs = addrs
            } else { resolvedTid = 0; resolvedAddrs = emptyList() }
            runOnUiThread {
                if (resolvedTid != 0L) enterConversation(resolvedTid, resolvedAddrs) else enterNew(resolvedAddrs)
            }
        }
        if (first) { enterNew(emptyList()) }
    }

    private fun enterNew(prefill: List<String>) {
        newMode = true; threadId = 0; addresses = emptyList()
        recipientsBox.visibility = View.VISIBLE; quickBar.visibility = View.GONE
        chips.clear(); prefill.forEach { chips.add(it, null) }
        items = emptyList(); adapter.notifyDataSetChanged()
        title = getString(R.string.new_message); updateTitle(); updateBar(); updateSend()
        if (prefill.isNotEmpty()) io.execute { val inf = prefill.associateWith { Names.lookup(this, it) }; runOnUiThread { inf.forEach { (a, p) -> chips.chips.firstOrNull { it.address == a }?.text = p.name ?: Names.formatNumber(a) }; updateTitle() } }
        if (prefill.isEmpty()) chips.edit.requestFocus()
        MmsApp.frontThread = 0
    }

    private fun enterConversation(tid: Long, addrs: List<String>) {
        newMode = false; threadId = tid; addresses = addrs
        recipientsBox.visibility = View.GONE
        quickBar.visibility = if (addrs.size == 1) View.VISIBLE else View.GONE
        if (addrs.size > 1) { contactBtn?.text = getString(R.string.add_contact_group) }
        hideSuggest()
        MmsApp.frontThread = tid
        if (tid != 0L) {
            io.execute {
                Repo.markRead(this, tid); Notifier.update(this)
                // draft of this thread comes back into the input box
                contentResolver.query(Uri.parse("content://sms/draft"), arrayOf("_id", "body"), "thread_id=?", arrayOf(tid.toString()), null)?.use {
                    if (it.moveToFirst()) {
                        val b = it.getString(1).orEmpty(); val id = it.getLong(0)
                        contentResolver.delete(Uri.parse("content://sms/$id"), null, null)
                        runOnUiThread { if (input.text.isEmpty()) input.setText(b) }
                    }
                }
            }
        }
        if (addrs.size == 1) io.execute {
            val b = Blocklist.isBlocked(this, addrs[0]); val p = Names.lookup(this, addrs[0])
            runOnUiThread { blocked = b; contactId = p.contactId; refreshQuickBar() }
        }
        title = ""; updateTitle(); updateBar(); reload(); updateSend()
    }

    private fun refreshQuickBar() {
        blockBtn?.text = getString(if (blocked) R.string.remove_from_blacklist else R.string.add_to_blacklist)
        contactBtn?.text = getString(if (contactId != 0L) R.string.contact else R.string.add_to_contact)
    }

    // ---- data ----

    override fun onResume() {
        super.onResume()
        contentResolver.registerContentObserver(Uri.parse("content://mms-sms/"), true, observer)
        SendCoordinator.addListener(sendListener)
        MmsApp.frontThread = threadId
        if (threadId != 0L) io.execute { Repo.markRead(this, threadId); Notifier.update(this) }
        reload()
    }

    override fun onPause() {
        super.onPause()
        contentResolver.unregisterContentObserver(observer)
        SendCoordinator.removeListener(sendListener)
        MmsApp.frontThread = 0
        if (isFinishing) { saveDraft(true); SendCoordinator.clearCanceled(this) }
        pop?.dismiss()
    }

    private fun saveDraft(toast: Boolean) {
        val text = input.text.toString()
        if (newMode || threadId == 0L || (text.isBlank() && attachments.isEmpty()) || sentOrCanceled) return
        val tid = threadId; val a = addresses.firstOrNull() ?: return
        io.execute {
            try {
                contentResolver.delete(Uri.parse("content://sms/draft"), "thread_id=?", arrayOf(tid.toString()))
                if (text.isNotBlank()) contentResolver.insert(Telephony.Sms.Draft.CONTENT_URI, android.content.ContentValues().apply {
                    put("thread_id", tid); put("address", a); put("body", text.take(20000)); put("date", System.currentTimeMillis()); put("type", 3); put("read", 1)
                })
            } catch (e: Exception) { }
        }
        if (toast) Ui.toast(this, R.string.saved_as_draft)
    }

    private fun reload() {
        val g = ++gen
        val tid = threadId; val addrs = addresses
        if (newMode) return
        io.execute {
            val msgs = ArrayList<Msg>()
            if (tid != 0L) msgs += Messages.load(this, tid)
            val db = MmsDb.get(this).readableDatabase
            val key = MmsDb.threadKey(addrs)
            // group sends
            val groups = HashMap<Long, IntArray>()
            if (tid != 0L) db.rawQuery("SELECT sms_id, group_id, ok, total, failed FROM group_send WHERE thread_id=$tid", null).use {
                while (it.moveToNext()) groups[it.getLong(0)] = intArrayOf(it.getInt(1), it.getInt(2), it.getInt(3), it.getInt(4))
            }
            val list = ArrayList<Msg>()
            for (m in msgs) { val gr = if (m.kind == Kind.SMS) groups[m.id] else null; list += if (gr != null) m.withGroup(gr[0].toLong(), gr[1], gr[2], gr[3]) else m }
            var activeWindow = 0L; var winStart = 0L; var winDue = 0L; var winAddr = ""
            db.rawQuery("SELECT id, addresses, body, created_at, due_at, state FROM send_window WHERE state IN (0,2)", null).use {
                while (it.moveToNext()) {
                    val a = Repo.fromJson(it.getString(1))
                    if (MmsDb.threadKey(a) != key) continue
                    val st = it.getInt(5)
                    list += Msg(if (st == 0) Kind.WINDOW else Kind.CANCELED, it.getLong(0), it.getLong(3), 4, it.getString(2), a.firstOrNull(), windowId = it.getLong(0))
                    if (st == 0) { activeWindow = it.getLong(0); winStart = it.getLong(3); winDue = it.getLong(4); winAddr = a.joinToString(",") }
                }
            }
            db.rawQuery("SELECT id, addresses, body, fire_at, created_at, edited_at FROM scheduled WHERE state=0", null).use {
                while (it.moveToNext()) {
                    val a = Repo.fromJson(it.getString(1))
                    if (MmsDb.threadKey(a) != key) continue
                    list += Msg(Kind.SCHEDULED, it.getLong(0), it.getLong(4), 4, it.getString(2), a.firstOrNull(), windowId = it.getLong(0), fireAt = it.getLong(3), editedAt = it.getLong(5))
                }
            }
            list.sortBy { if (it.kind == Kind.SCHEDULED) it.fireAt else it.date }
            val inf = HashMap<String, PersonInfo>()
            for (a in addrs) inf[a] = Names.lookup(this, a)
            for (m in list) m.address?.let { a -> if (a !in inf) inf[a] = Names.lookup(this, a) }
            val dl = HashMap<Long, Boolean>()
            runOnUiThread {
                if (g != gen || isDestroyed) return@runOnUiThread
                val first = items.isEmpty()
                val grew = list.size > items.size
                items = list; infos = inf; nowMs = System.currentTimeMillis()
                adapter.notifyDataSetChanged()
                if (first || grew) history.post { history.setSelection(adapter.count - 1) }
                if (windowShown != activeWindow) { windowShown = activeWindow; startWindowUi(winStart, winDue, winAddr) }
                if (!sentOrCanceled) {}
                updateTitle(); updateBar()
            }
        }
    }

    private fun startWindowUi(start: Long, due: Long, addr: String) {
        anim?.cancel()
        if (windowShown == 0L) { updateBar(); return }
        sendLabel.text = getString(R.string.preparing_to_send, addr.split(',').joinToString("、") { Names.formatNumber(it) })
        updateBar()
        val remain = (due - System.currentTimeMillis()).coerceAtLeast(0)
        anim = ValueAnimator.ofFloat(((SendCoordinator.WINDOW_MS - remain).toFloat() / SendCoordinator.WINDOW_MS).coerceIn(0f, 1f), 1f).apply {
            duration = remain; interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { sendProgress.fraction = it.animatedValue as Float }
            start()
        }
    }

    private fun cancelWindow() {
        val id = windowShown
        if (id == 0L) return
        io.execute { val ok = SendCoordinator.cancelWindow(this, id); runOnUiThread { if (ok) sentOrCanceled = false } }
    }

    // ---- adapter ----

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(p: Int): Any = items[p]
        override fun getItemId(p: Int) = items[p].id
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val v = (cv as? BubbleRow) ?: BubbleRow(this@ComposeActivity, this@ComposeActivity)
            val m = items[p]
            val a = m.address ?: addresses.firstOrNull()
            val pi = a?.let { infos[it] }
            v.bind(m, pi?.name ?: a?.let { Names.formatNumber(it) }, pi?.photoUri, nowMs)
            return v
        }
    }

    private fun key(m: Msg) = "${m.kind}:${if (m.windowId != 0L) m.windowId else m.id}"

    // ---- card messages, verification codes, intercept button (spec B) ----

    private val parsedMap = HashMap<Long, Parsed?>()
    private val parseRequested = HashSet<Long>()
    private val refreshParsed = Runnable { adapter.notifyDataSetChanged() }

    override fun parsed(m: Msg): Parsed? {
        if (m.kind != Kind.SMS || m.outgoing || m.id <= 0) return null
        if (parsedMap.containsKey(m.id)) return parsedMap[m.id]
        if (parseRequested.add(m.id)) io.execute { loadParsed(m) }
        return null
    }

    /** Cached parse or a new one (also for old messages, D16), card mode of this message, intercept offer; then one refresh. */
    private fun loadParsed(m: Msg) {
        var p: Parsed? = null
        try {
            val r = ParseCache.getOrParse(this, m.id, m.date, m.address.orEmpty(), m.body.orEmpty())
            if (r != null) {
                val card = r.card
                val cardMode = when (ParseCache.mode(this, m.id, m.date)) { 2 -> true; 1 -> false; else -> card != null && card.conf >= Parsed.DEFAULT_CARD_CONF }
                val td = r.td
                val addr = m.address.orEmpty()
                val offer = td != null && td.conf >= 75 && !Flags.tdIntercept(this) && !InterceptDb.get(this).tdBlackContains(InterceptDb.norm(addr)) && !InterceptDecider.inContacts(this, addr)
                p = Parsed(r, cardMode, ParseCache.calendarAdded(this, m.id, m.date), offer)
            }
        } catch (e: Exception) { }
        runOnUiThread { parsedMap[m.id] = p; Ui.main.removeCallbacks(refreshParsed); Ui.main.postDelayed(refreshParsed, 40) }
    }

    override fun setCardMode(m: Msg, card: Boolean) {
        parsedMap[m.id]?.cardMode = card
        io.execute { ParseCache.setMode(this, m.id, m.date, if (card) 2 else 1) }
        adapter.notifyDataSetChanged()
    }

    override fun cardEnabled(a: CardAction) = CardActions.enabled(this, a)

    override fun cardAction(m: Msg, a: CardAction) {
        val p = parsedMap[m.id] ?: return
        CardActions.run(this, CardActions.Env(m.id, m.date, m.body.orEmpty(), p.result), a)
        if (a.id == "calendar") { p.calendarAdded = true; Ui.main.postDelayed({ adapter.notifyDataSetChanged() }, 300) }
    }

    override fun copyCode(m: Msg) {
        val c = parsedMap[m.id]?.code ?: return
        CodeClipboard.copy(this, c.label, c.value)
    }

    override fun tdBlock(m: Msg) {
        val p = parsedMap[m.id] ?: return
        val cmd = p.result.td?.cmd.orEmpty()
        AlertDialog.Builder(this).setTitle(R.string.td_block).setMessage(getString(R.string.td_block_text, cmd, cmd, cmd, cmd))
            .setNegativeButton(R.string.no, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                io.execute { val ok = InterceptDb.get(this).tdBlackAdd(m.address.orEmpty()); runOnUiThread { if (ok) { p.tdDone = true; adapter.notifyDataSetChanged() } else Ui.toast(this, R.string.kw_limit) } }
            }.show()
    }

    // BubbleRow.Host
    override fun selecting() = selecting
    override fun selected(m: Msg) = key(m) in selected
    override fun toggle(m: Msg) { if (!selected.add(key(m))) selected.remove(key(m)); updateEditBar(); adapter.notifyDataSetChanged() }
    override fun downloading(m: Msg) = MmsTransaction.downloading(this, m.id)
    override fun delivery(m: Msg) = Prefs.bool(this, Prefs.DELIVERY_REPORT, false)

    override fun retry(m: Msg) {
        if (m.kind == Kind.SMS) SendCoordinator.resend(this, m.id) else if (m.kind == Kind.MMS) MmsTransaction.resend(this, m.id)
    }

    override fun download(m: Msg) {
        if (MmsTransaction.downloading(this, m.id)) { MmsTransaction.setDownloading(this, android.content.ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, m.id), false); return }
        SendCoordinator.background { MmsTransaction.download(this, android.content.ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, m.id)); runOnUiThread { adapter.notifyDataSetChanged() } }
    }

    override fun slideshow(m: Msg) { startActivity(Intent(this, SlideshowActivity::class.java).putExtra("mms_id", m.id)) }

    override fun groupReport(m: Msg) { startActivity(Intent(this, GroupDeliveryReportActivity::class.java).putExtra("group_id", m.groupId)) }

    override fun openPart(m: Msg, p: Part) {
        io.execute {
            try {
                val f = File(MmsFileProvider.dir(this), "view_${p.id}_" + (p.name ?: "x").replace(Regex("[^A-Za-z0-9._-]"), "_"))
                contentResolver.openInputStream(p.uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
                val u = MmsFileProvider.uriOf(f)
                runOnUiThread {
                    try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, p.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    catch (e: Exception) { Ui.toast(this, R.string.no_app_for_action) }
                }
            } catch (e: Exception) { }
        }
    }

    override fun scheduled(m: Msg) {
        val d = MenuDialog(this)
        d.titleView.text = getString(R.string.regular_dialog_title, Fmt.stamp(this, m.fireAt))
        d.setItems(arrayOf<CharSequence>(getString(R.string.modify_regular_time), getString(R.string.send_now), getString(R.string.cancel_send))) { _, i ->
            when (i) {
                0 -> pickTime(m.fireAt) { t -> io.execute { SendCoordinator.schedule(this, addresses, m.body.orEmpty(), -1, t, m.windowId) } }
                1 -> io.execute { SendCoordinator.cancelScheduled(this, m.windowId); SendCoordinator.submit(this, addresses, m.body.orEmpty(), -1, bypassLimit = true, useWindow = false) }
                2 -> io.execute { SendCoordinator.cancelScheduled(this, m.windowId) }
            }
        }
        d.show()
    }

    // ---- sending ----

    private fun updateSend() {
        val has = input.text.isNotBlank() || attachments.isNotEmpty()
        val ok = has && (!newMode || chips.addresses().isNotEmpty())
        sendBtn.active = ok
        val t = input.text.toString()
        if (t.isNotEmpty() && attachments.isEmpty()) {
            val l = try { SmsMessage.calculateLength(t, false) } catch (e: Exception) { null }
            if (l != null && (l[0] >= 2 || l[2] < 30)) { counter.text = "${l[2]}/${l[0]}"; counter.visibility = View.VISIBLE } else counter.visibility = View.GONE
        } else counter.visibility = View.GONE
    }

    private fun onSend() {
        val text = input.text.toString()
        if (text.isBlank() && attachments.isEmpty()) return
        val to: List<String> = if (newMode) { chips.commit(); chips.addresses() } else addresses
        if (to.isEmpty()) { Ui.toast(this, R.string.no_recipient); return }
        if (to.size > SendCoordinator.MAX_RECIPIENTS) { Ui.toast(this, getString(R.string.too_many_recipients, to.size, SendCoordinator.MAX_RECIPIENTS)); return }
        if (pop != null) pop?.dismiss()
        sentOrCanceled = false
        if (attachments.isNotEmpty() || !subject.isNullOrEmpty()) {
            val atts = ArrayList(attachments); val subj = subject
            attachments.clear(); renderAttachments(); input.setText("")
            if (newMode) switchToConversation(to)
            io.execute { MmsTransaction.send(this, to, subj, text, atts, -1); SendCoordinator.changed() }
            subject = null
            return
        }
        val r = SendCoordinator.submit(this, to, text, -1)
        if (r.limited) return
        input.setText("")
        if (newMode) switchToConversation(to)
        reload()
    }

    private fun switchToConversation(to: List<String>) {
        newMode = false; addresses = to
        recipientsBox.visibility = View.GONE
        quickBar.visibility = if (to.size == 1) View.VISIBLE else View.GONE
        hideSuggest()
        io.execute {
            val t = if (to.size == 1) Repo.threadIdFor(this, to) else Repo.threadIdFor(this, to)
            runOnUiThread { threadId = t; MmsApp.frontThread = t; enterConversationLight(to) }
        }
        title = ""; updateTitle(); updateBar()
    }

    private fun enterConversationLight(to: List<String>) {
        if (to.size == 1) io.execute { val b = Blocklist.isBlocked(this, to[0]); val p = Names.lookup(this, to[0]); runOnUiThread { blocked = b; contactId = p.contactId; refreshQuickBar() } }
        reload()
    }

    // ---- timed message ----

    private fun showSchedulePopup() {
        if (!Prefs.scheduledEnabled(this) || !sendBtn.active || attachments.isNotEmpty()) return
        val btn = Ui.text(this, getString(R.string.timing_send), 34f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER; background = mmsDrawable("regular.btn") ?: round(MC.GREEN_BTN, cpxF(30f))
            setPadding(cpx(30f), cpx(18f), cpx(30f), cpx(18f))
        }
        val pw = PopupWindow(btn, -2, -2, true)
        pw.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)); pw.isOutsideTouchable = true
        btn.setOnClickListener {
            pw.dismiss()
            val to = if (newMode) { chips.commit(); chips.addresses() } else addresses
            if (to.isEmpty()) { Ui.toast(this, R.string.no_recipient); return@setOnClickListener }
            val body = input.text.toString()
            pickTime(System.currentTimeMillis() + 3600_000L) { t ->
                input.setText("")
                if (newMode) switchToConversation(to)
                io.execute { SendCoordinator.schedule(this, to, body, -1, t); }
            }
        }
        pop = pw
        pw.showAsDropDown(sendBtn, -cpx(140f), -cpx(75f) - cpx(150f))
    }

    private fun pickTime(initial: Long, done: (Long) -> Unit) {
        // initial: the next whole hour after [initial] (spec-a 6.3)
        val c = Calendar.getInstance().apply { timeInMillis = initial.coerceAtLeast(System.currentTimeMillis() + 60_000); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        hideIme(); input.clearFocus()
        ScheduleSheet(this, c.timeInMillis, done).show()
    }

    // ---- recipients ----

    private fun pickRecipients() {
        val i = Intent("org.smartiscan.contacts.action.GET_PHONE_NUMBERS").putExtra("org.smartiscan.contacts.extra.TITLE", getString(R.string.phone_title))
            .putExtra("org.smartiscan.contacts.extra.ONLY_WITH_PHONES", true)
        try { startActivityForResult(i, REQ_PICK) } catch (e: Exception) { Ui.toast(this, R.string.no_app_for_action) }
    }

    private fun query(q: String) {
        if (!newMode) return
        if (q.isEmpty()) { hideSuggest(); return }
        val g = ++gen
        io.execute {
            val hits = try { ContactsLoader.search(this, q, true).take(20) } catch (e: Exception) { emptyList() }
            runOnUiThread {
                if (g != gen) return@runOnUiThread
                if (hits.isEmpty()) { hideSuggest(); return@runOnUiThread }
                suggest.visibility = View.VISIBLE
                suggest.adapter = object : BaseAdapter() {
                    override fun getCount() = hits.size
                    override fun getItem(p: Int) = hits[p]
                    override fun getItemId(p: Int) = p.toLong()
                    override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                        val h = hits[p]
                        val row = LinearLayout(this@ComposeActivity).apply {
                            gravity = Gravity.CENTER_VERTICAL; setPadding(cpx(25f), 0, cpx(30f), 0)
                            layoutParams = android.widget.AbsListView.LayoutParams(-1, cpx(150f))
                            val av = org.smartiscan.mms.ui.SmallAvatar(context, 95f).apply { bind(h.item.name, h.item.photoUri) }
                            addView(av)
                            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                            col.addView(Ui.text(context, h.item.name, 40f, MC.NAME).apply { setSingleLine() })
                            col.addView(Ui.text(context, h.number.orEmpty(), 33.75f, MC.SUBJECT).apply { setSingleLine() })
                            addView(col, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = cpx(30f) })
                            setBackgroundColor(Color.WHITE)
                        }
                        return row
                    }
                }
                suggest.setOnItemClickListener { _, _, p, _ ->
                    val h = hits[p]
                    h.number?.let { chips.add(it, h.item.name) }
                    chips.edit.setText(""); hideSuggest()
                }
            }
        }
    }

    private fun hideSuggest() { suggest.visibility = View.GONE }

    // ---- quick bar ----

    private fun call() { val a = addresses.firstOrNull() ?: return; try { startActivity(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", a, null))) } catch (e: Exception) { startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", a, null))) } }

    private fun addContact() {
        val a = addresses.firstOrNull() ?: return
        if (contactId != 0L) { ContactsIntents.start(this, ContactsIntents.view(contactId)); return }
        ContactsIntents.start(this, ContactsIntents.insert(a))
    }

    private fun blockAction() {
        val a = addresses.firstOrNull() ?: return
        if (blocked) { io.execute { Blocklist.remove(this, a); runOnUiThread { blocked = false; refreshQuickBar(); Ui.toast(this, R.string.toast_remove_blacklist_done) } }; return }
        val d = MenuDialog(this); d.titleView.text = getString(R.string.add_blacklist_title)
        d.setPositiveButton(getString(R.string.add_to_blacklist)) { io.execute { val ok = Blocklist.add(this, a); runOnUiThread { if (ok) { blocked = true; refreshQuickBar(); Ui.toast(this, R.string.toast_join_blacklist_done) } } } }
        d.show()
    }

    // ---- plus panel ----

    private fun hideIme() { getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0) }

    private fun setPanel(open: Boolean) {
        if (open == panelOpen) return
        panelOpen = open
        plusBtn.kind = if (open) CGlyph.Kind.CANCEL else CGlyph.Kind.ADD
        if (open) { hideIme(); input.clearFocus() }
        val target = if (open) cpx(630f) else 0
        panelHost.visibility = View.VISIBLE
        ValueAnimator.ofInt((panelHost.layoutParams as LinearLayout.LayoutParams).height, target).apply {
            duration = 250; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { panelHost.layoutParams = (panelHost.layoutParams as LinearLayout.LayoutParams).also { lp -> lp.height = it.animatedValue as Int }; }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(a: android.animation.Animator) { if (!open) panelHost.visibility = View.GONE } })
            start()
        }
        if (!open) { input.requestFocus(); getSystemService(InputMethodManager::class.java).showSoftInput(input, 0) }
    }

    override fun insertEmoji(s: String) { val st = input.selectionStart.coerceAtLeast(0); val en = input.selectionEnd.coerceAtLeast(0); input.text.replace(minOf(st, en), maxOf(st, en), s) }

    override fun backspace() {
        val st = input.selectionStart; val en = input.selectionEnd
        if (st != en) input.text.delete(minOf(st, en), maxOf(st, en))
        else if (st > 0) { val prev = Character.offsetByCodePoints(input.text, st, -1).coerceAtLeast(0); input.text.delete(prev, st) }
    }

    override fun quickReply() { startActivityForResult(Intent(this, QuickReplyActivity::class.java), REQ_QUICK) }

    override fun shareContact() {
        val i = Intent("org.smartiscan.action.PICK_MULTIPLE_CONTACTS").putExtra("org.smartiscan.contacts.extra.TITLE", getString(R.string.phone_title))
            .putExtra("org.smartiscan.contacts.extra.ONLY_WITH_PHONES", true)
        try { startActivityForResult(i, REQ_SHARE) } catch (e: Exception) { Ui.toast(this, R.string.no_app_for_action) }
    }

    override fun pickMedia() {
        val items = ArrayList<Pair<String, () -> Unit>>()
        val cam = Intent(MediaStoreCaptureImage)
        if (cam.resolveActivity(packageManager) != null) items += getString(R.string.take_photo) to { takePhoto(false) }
        if (Intent(MediaStoreCaptureVideo).resolveActivity(packageManager) != null) items += getString(R.string.take_video) to { takePhoto(true) }
        fun pick(type: String) = Intent(Intent.ACTION_GET_CONTENT).setType(type).addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        for ((label, type) in listOf(R.string.pick_image to "image/*", R.string.pick_video to "video/*", R.string.pick_audio to "audio/*")) {
            val i = pick(type)
            if (i.resolveActivity(packageManager) != null) items += getString(label) to { try { startActivityForResult(i, REQ_PICK_MEDIA) } catch (e: Exception) { } }
        }
        if (items.isEmpty()) { Ui.toast(this, R.string.no_app_for_action); return }
        val d = MenuDialog(this)
        d.setItems(items.map { it.first as CharSequence }.toTypedArray()) { _, i -> items[i].second() }
        d.show()
    }

    private fun takePhoto(video: Boolean) {
        val f = File(MmsFileProvider.dir(this), (if (video) "cap_" else "cap_") + System.nanoTime() + (if (video) ".mp4" else ".jpg"))
        f.createNewFile(); camFile = f
        val u = MmsFileProvider.uriOf(f)
        val i = Intent(if (video) MediaStoreCaptureVideo else MediaStoreCaptureImage).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, u)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        try { startActivityForResult(i, if (video) REQ_VIDEO else REQ_PHOTO) } catch (e: Exception) { Ui.toast(this, R.string.no_app_for_action) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_PICK -> {
                val ids = data?.getLongArrayExtra("com.android.contacts.extra.PHONE_IDS") ?: return
                io.execute {
                    val numbers = ArrayList<Pair<String, String?>>()
                    if (ids.isNotEmpty()) contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                        "_id IN (" + ids.take(200).joinToString(",") + ")", null, null)?.use { while (it.moveToNext()) numbers += (it.getString(0) ?: "") to it.getString(1) }
                    runOnUiThread { numbers.forEach { (n, name) -> if (n.isNotBlank()) chips.add(n, name) } }
                }
            }
            REQ_QUICK -> data?.getStringExtra("text")?.let { insertEmoji(it); setPanel(false) }
            REQ_SHARE -> {
                val ids = data?.getLongArrayExtra("org.smartiscan.contacts.extra.CONTACT_IDS") ?: return
                if (ids.size > 10) { Ui.toast(this, R.string.share_contacts_exceed); return }
                io.execute {
                    for (cid in ids) {
                        var lookup: String? = null; var name = "contact"
                        contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts.LOOKUP_KEY, ContactsContract.Contacts.DISPLAY_NAME), "_id=?", arrayOf(cid.toString()), null)?.use { if (it.moveToFirst()) { lookup = it.getString(0); name = it.getString(1) ?: name } }
                        val lk = lookup ?: continue
                        val a = MmsStore.prepare(this, Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, lk), "text/x-vcard", MmsStore.DEFAULT_MAX_SIZE)
                        if (a != null) runOnUiThread { addAttachment(Attachment(a.file, "text/x-vcard", name.take(30) + ".vcf", a.size)) }
                    }
                }
            }
            REQ_PICK_MEDIA -> {
                val l = ArrayList<Uri>()
                data?.clipData?.let { c -> for (k in 0 until minOf(c.itemCount, MmsStore.MAX_ATTACHMENTS)) l += c.getItemAt(k).uri }
                data?.data?.let { l += it }
                addAttachments(l, null)
            }
            REQ_PHOTO, REQ_VIDEO -> camFile?.let { f ->
                if (f.length() > 0) addAttachments(listOf(MmsFileProvider.uriOf(f)), if (requestCode == REQ_VIDEO) "video/mp4" else "image/jpeg")
            }
        }
    }

    // ---- attachments ----

    private fun addAttachments(uris: List<Uri>, type: String?) {
        io.execute {
            for (u in uris.take(MmsStore.MAX_ATTACHMENTS)) {
                val limit = MmsStore.maxMessageSize(this, -1)
                val a = MmsStore.prepare(this, u, if (type != null && !type.endsWith("/*")) type else null, limit) ?: continue
                runOnUiThread { addAttachment(a) }
            }
        }
    }

    private fun addAttachment(a: Attachment) {
        if (attachments.size >= MmsStore.MAX_ATTACHMENTS) { Ui.toast(this, getString(R.string.too_many_attachments, MmsStore.MAX_ATTACHMENTS, MmsStore.MAX_ATTACHMENTS)); return }
        if (attachments.sumOf { it.size } + a.size > MmsStore.maxMessageSize(this, -1)) { Ui.toast(this, R.string.exceed_message_size); a.file.delete(); return }
        attachments += a; renderAttachments(); updateSend()
    }

    private fun renderAttachments() {
        attachBox.removeAllViews()
        attachBox.visibility = if (attachments.isEmpty()) View.GONE else View.VISIBLE
        for (a in attachments.toList()) {
            val fl = FrameLayout(this).apply { background = mmsDrawable("mms.overlay") ?: round(0xFFEFEFEF.toInt(), cpxF(24f)); setPadding(cpx(15f), cpx(15f), cpx(15f), cpx(15f)) }
            if (a.isImage) {
                val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                fl.addView(iv, FrameLayout.LayoutParams(-1, cpx(225f)))
                Thumbs.load(this, MmsFileProvider.uriOf(a.file), 480) { b -> if (b != null) iv.setImageBitmap(b) }
            } else fl.addView(Ui.text(this, a.name, 37.5f, MC.NAME).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.MIDDLE; setPadding(cpx(70f), cpx(20f), cpx(70f), cpx(20f)) })
            fl.addView(Ui.glyph(this, "title.cancel_red", CGlyph.Kind.CANCEL, MC.RED, 14f).apply { setOnClickListener { attachments.remove(a); a.file.delete(); renderAttachments(); updateSend() } },
                FrameLayout.LayoutParams(cpx(60f), cpx(60f), Gravity.TOP or Gravity.START))
            val sz = Ui.text(this, android.text.format.Formatter.formatShortFileSize(this, a.size), 30f, 0xFF8C919B.toInt(), true).apply { gravity = Gravity.CENTER }
            attachBox.addView(fl, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = cpx(8f) })
            attachBox.addView(sz, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = cpx(10f) })
        }
    }

    // ---- message multi select ----

    private fun setSelecting(on: Boolean) {
        selecting = on; selected.clear()
        editBar.visibility = if (on) View.VISIBLE else View.GONE
        quickBar.alpha = if (on) 0.4f else 1f
        updateEditBar(); updateBar(); adapter.notifyDataSetChanged()
    }

    private fun updateEditBar() {
        val n = selected.size
        btnDelete.text = getString(R.string.delete_n, n); btnShare.text = getString(R.string.share_n, n); btnCopy.text = getString(R.string.copy_n, n)
        for (b in listOf(btnDelete, btnShare, btnCopy)) b.isEnabled = n > 0
    }

    private fun selectedMsgs() = items.filter { key(it) in selected }

    private fun joinedText() = selectedMsgs().sortedBy { it.date }.joinToString("\n") { it.text }

    private fun copySelected() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("sms", joinedText()))
        Ui.toast(this, R.string.copy_message_done); setSelecting(false)
    }

    private fun shareSelected() {
        val t = joinedText()
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null))
        setSelecting(false)
    }

    private fun deleteSelected() {
        val ms = selectedMsgs()
        val d = MenuDialog(this)
        d.titleView.text = getString(if (ms.any { it.locked }) R.string.confirm_delete_locked else R.string.confirm_delete_message)
        d.setPositiveButton(getString(R.string.confirm_delete)) {
            io.execute {
                for (m in ms) when (m.kind) {
                    Kind.SMS, Kind.MMS -> Messages.deleteMessage(this, m)
                    Kind.SCHEDULED -> SendCoordinator.cancelScheduled(this, m.windowId)
                    Kind.CANCELED -> MmsDb.get(this).writableDatabase.execSQL("DELETE FROM send_window WHERE id=${m.windowId}")
                    else -> {}
                }
                runOnUiThread { setSelecting(false); reload() }
            }
        }
        d.show()
    }

    override fun onBackPressed() {
        when {
            panelOpen -> setPanel(false)
            selecting -> setSelecting(false)
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() { anim?.cancel(); super.onDestroy() }

    companion object {
        private const val REQ_PICK = 1
        private const val REQ_QUICK = 2
        private const val REQ_SHARE = 3
        private const val REQ_PICK_MEDIA = 4
        private const val REQ_PHOTO = 5
        private const val REQ_VIDEO = 6
        private const val MediaStoreCaptureImage = "android.media.action.IMAGE_CAPTURE"
        private const val MediaStoreCaptureVideo = "android.media.action.VIDEO_CAPTURE"
    }
}
