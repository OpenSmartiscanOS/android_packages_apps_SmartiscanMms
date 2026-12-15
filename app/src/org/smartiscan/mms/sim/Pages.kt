package org.smartiscan.mms.sim

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SmsManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.VideoView
import org.smartiscan.contacts.common.CGlyph
import org.smartiscan.contacts.common.CheckCircle
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.Thumbs
import org.smartiscan.mms.data.Fmt
import org.smartiscan.mms.data.Messages
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.PageActivity
import org.smartiscan.mms.ui.PressText
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.round
import java.util.concurrent.Executors

/** Plays a received multi page MMS (A11 SlideshowActivity, spec-a 5.4): page by SMIL `dur`, prev / pause / next. */
class SlideshowActivity : PageActivity() {
    private class Page(val dur: Long, val srcs: List<String>)
    private var pages = emptyList<Page>()
    private var parts = emptyList<org.smartiscan.mms.data.Part>()
    private var index = 0
    private var paused = false
    private lateinit var stage: FrameLayout
    private var mp: MediaPlayer? = null
    private val next = Runnable { if (!paused) go(index + 1) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.slideshow_title), android.graphics.drawable.ColorDrawable(Color.BLACK))
        backIcon()
        val id = intent.getLongExtra("mms_id", 0)
        stage = FrameLayout(this)
        content.addView(stage, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = cpx(130f) })
        val ctl = LinearLayout(this).apply { gravity = Gravity.CENTER; setBackgroundColor(0xFF111111.toInt()) }
        fun b(t: Int, c: () -> Unit) = Ui.text(this, getString(t), 40f, Color.WHITE).apply { gravity = Gravity.CENTER; setOnClickListener { c() } }
        val pause = b(R.string.pause) {}
        pause.setOnClickListener { paused = !paused; pause.text = getString(if (paused) R.string.play else R.string.pause); if (!paused) schedule() else Ui.main.removeCallbacks(next) }
        ctl.addView(b(R.string.prev_page) { go(index - 1) }, LinearLayout.LayoutParams(0, -1, 1f)); ctl.addView(pause, LinearLayout.LayoutParams(0, -1, 1f)); ctl.addView(b(R.string.next_page) { go(index + 1) }, LinearLayout.LayoutParams(0, -1, 1f))
        content.addView(ctl, FrameLayout.LayoutParams(-1, cpx(130f), Gravity.BOTTOM))
        Thread {
            val m = Messages.load(this, intent.getLongExtra("thread_id", 0).takeIf { it != 0L } ?: threadOf(id)).firstOrNull { it.id == id && it.isMms }
            val smil = m?.parts?.firstOrNull { it.isSmil }?.text.orEmpty()
            val ps = Regex("<par\\b([^>]*)>(.*?)</par>", RegexOption.DOT_MATCHES_ALL).findAll(smil).map { r ->
                val dur = Regex("dur=\"(\\d+)ms\"").find(r.groupValues[1])?.groupValues?.get(1)?.toLongOrNull() ?: 5000L
                Page(dur.coerceIn(1000, 60000), Regex("src=\"([^\"]+)\"").findAll(r.groupValues[2]).map { it.groupValues[1] }.toList())
            }.toList().take(100)
            runOnUiThread { parts = m?.parts ?: emptyList(); pages = ps; if (ps.isEmpty()) finish() else go(0) }
        }.start()
    }

    private fun threadOf(id: Long): Long {
        contentResolver.query(Uri.parse("content://mms/$id"), arrayOf("thread_id"), null, null, null)?.use { if (it.moveToFirst()) return it.getLong(0) }
        return 0
    }

    private fun go(i: Int) {
        if (i < 0 || i >= pages.size) { if (i >= pages.size) { paused = true }; return }
        index = i
        Ui.main.removeCallbacks(next)
        mp?.release(); mp = null
        stage.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        for (src in pages[i].srcs) {
            val p = parts.firstOrNull { (it.name ?: "") == src || it.name?.endsWith(src) == true } ?: continue
            when {
                p.isImage -> col.addView(ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; Thumbs.load(this@SlideshowActivity, p.uri, 1080) { b -> if (b != null) setImageBitmap(b) } }, LinearLayout.LayoutParams(-1, 0, 1f))
                p.isVideo -> col.addView(VideoView(this).apply { setVideoURI(p.uri); setOnPreparedListener { start() } }, LinearLayout.LayoutParams(-1, 0, 1f))
                p.isAudio -> try { mp = MediaPlayer().apply { setDataSource(this@SlideshowActivity, p.uri); prepare(); start() } } catch (e: Exception) { }
                p.isText -> col.addView(Ui.text(this, p.text.orEmpty(), 45f, Color.WHITE).apply { gravity = Gravity.CENTER; setPadding(cpx(40f), cpx(30f), cpx(40f), cpx(30f)) }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        stage.addView(col, FrameLayout.LayoutParams(-1, -1))
        schedule()
    }

    private fun schedule() { Ui.main.postDelayed(next, pages.getOrNull(index)?.dur ?: 5000L) }

    override fun onDestroy() { Ui.main.removeCallbacks(next); mp?.release(); super.onDestroy() }
}

/** Per person state of a group send (A11 GroupDeliveryReportActivity, spec-a 6.2). */
class GroupDeliveryReportActivity : PageActivity() {
    private class Row(val address: String, val status: Int, val at: Long)
    private var body = ""
    private var rows = emptyList<Row>()
    private lateinit var list: ListView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.delivery_report_title)); backIcon()
        list = ListView(this).apply { divider = null; setBackgroundColor(Color.WHITE) }
        content.addView(list, FrameLayout.LayoutParams(-1, -1))
        val gid = intent.getLongExtra("group_id", 0)
        Thread {
            val db = MmsDb.get(this).readableDatabase
            db.rawQuery("SELECT body FROM group_send WHERE group_id=$gid", null).use { if (it.moveToFirst()) body = it.getString(0) ?: "" }
            val l = ArrayList<Row>()
            db.rawQuery("SELECT address, status, updated_at FROM group_member WHERE group_id=$gid", null).use { while (it.moveToNext()) l += Row(it.getString(0), it.getInt(1), it.getLong(2)) }
            val names = l.associate { it.address to Names.displayName(this, it.address) }
            runOnUiThread { rows = l; list.adapter = adapter(names) }
        }.start()
    }

    private fun adapter(names: Map<String, String>) = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(p: Int) = rows[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
            val r = rows[p]
            val v = LinearLayout(this@GroupDeliveryReportActivity).apply {
                orientation = LinearLayout.VERTICAL; setPadding(cpx(45f), 0, cpx(45f), 0); gravity = Gravity.CENTER_VERTICAL
                layoutParams = AbsListViewLp(cpx(150f))
            }
            v.addView(Ui.text(v.context, names[r.address] ?: r.address, 40f, MC.NAME))
            val (txt, col) = when (r.status) { 3 -> getString(R.string.status_failed) to MC.REPORT_FAIL; 2 -> getString(R.string.status_delivered) to MC.REPORT_OK; 1 -> getString(R.string.group_sent) to MC.REPORT_OK; else -> getString(R.string.status_sending) to 0xFFBABABA.toInt() }
            v.addView(Ui.text(v.context, txt + if (r.status == 3) "  " + getString(R.string.tap_retry) else "", 33.75f, col))
            if (r.status == 3) v.setOnClickListener {
                SendCoordinator.background { SendCoordinator.sendNow(this@GroupDeliveryReportActivity, listOf(r.address), body, -1) }
                Ui.toast(this@GroupDeliveryReportActivity, R.string.resending)
            }
            return v
        }
    }

    private fun AbsListViewLp(h: Int) = android.widget.AbsListView.LayoutParams(-1, h)
}

/** SIM card messages (A11 ManageSimMessages, spec-a 7.2): `content://sms/icc`, delete and copy to phone. */
class SimMessagesActivity : PageActivity() {
    private class Row(val index: Int, val address: String, val body: String, val date: Long)
    private var rows = emptyList<Row>()
    private val sel = HashSet<Int>()
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var bottom: LinearLayout
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage(getString(R.string.sim_title)); closeIcon()
        list = ListView(this).apply { divider = null; setBackgroundColor(Color.WHITE) }
        empty = Ui.text(this, getString(R.string.sim_empty), 50f, 0x33000000, true).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        content.addView(list, FrameLayout.LayoutParams(-1, -1).apply { bottomMargin = cpx(127.5f) })
        content.addView(empty, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        bottom = LinearLayout(this).apply { setBackgroundColor(Color.WHITE); elevation = cpxF(6f) }
        val del = PressText(this).apply { text = getString(R.string.delete); enabledColor = MC.RED; setOnClickListener { act(true) } }
        val copy = PressText(this).apply { text = getString(R.string.copy_to_phone); setOnClickListener { act(false) } }
        bottom.addView(del, LinearLayout.LayoutParams(0, cpx(127.5f), 1f)); bottom.addView(copy, LinearLayout.LayoutParams(0, cpx(127.5f), 1f))
        content.addView(bottom, FrameLayout.LayoutParams(-1, cpx(127.5f), Gravity.BOTTOM))
        list.setOnItemClickListener { _, _, p, _ -> if (!sel.add(rows[p].index)) sel.remove(rows[p].index); (list.adapter as BaseAdapter).notifyDataSetChanged() }
        load()
    }

    private fun load() {
        io.execute {
            val l = ArrayList<Row>()
            try {
                contentResolver.query(Uri.parse("content://sms/icc"), null, null, null, null)?.use {
                    val ia = it.getColumnIndex("address"); val ib = it.getColumnIndex("body"); val id = it.getColumnIndex("date"); val ix = it.getColumnIndex("index_on_icc")
                    while (it.moveToNext()) l += Row(if (ix >= 0) it.getInt(ix) else l.size + 1, it.getString(ia) ?: "", it.getString(ib) ?: "", it.getLong(id))
                }
            } catch (e: Exception) { }
            runOnUiThread {
                rows = l; sel.clear(); empty.visibility = if (l.isEmpty()) View.VISIBLE else View.GONE
                list.adapter = object : BaseAdapter() {
                    override fun getCount() = rows.size
                    override fun getItem(p: Int) = rows[p]
                    override fun getItemId(p: Int) = p.toLong()
                    override fun getView(p: Int, cv: View?, parent: ViewGroup): View {
                        val r = rows[p]
                        return LinearLayout(this@SimMessagesActivity).apply {
                            gravity = Gravity.CENTER_VERTICAL; setPadding(cpx(30f), 0, cpx(45f), 0); layoutParams = android.widget.AbsListView.LayoutParams(-1, cpx(150f))
                            addView(CheckCircle(context).apply { checked = r.index in sel }, LinearLayout.LayoutParams(cpx(90f), cpx(90f)))
                            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                            col.addView(Ui.text(context, Names.formatNumber(r.address), 40f, MC.NAME).apply { setSingleLine() })
                            col.addView(Ui.text(context, r.body.replace('\n', ' '), 33.75f, MC.SUBJECT).apply { setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END })
                            addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = cpx(20f) })
                            addView(Ui.text(context, Fmt.listDate(context, r.date), 33.75f, MC.DATE))
                        }
                    }
                }
            }
        }
    }

    private fun act(delete: Boolean) {
        val chosen = rows.filter { it.index in sel }
        io.execute {
            for (r in chosen) {
                if (!delete) contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
                    put("address", r.address); put("body", r.body); put("date", r.date); put("read", 1); put("type", 1)
                    put("thread_id", org.smartiscan.mms.data.Repo.threadIdFor(this@SimMessagesActivity, listOf(r.address)))
                }) else try { contentResolver.delete(Uri.parse("content://sms/icc/${r.index}"), null, null) } catch (e: Exception) { }
            }
            runOnUiThread { Ui.toast(this, if (delete) R.string.deleted else R.string.copy_success); load() }
        }
    }
}
