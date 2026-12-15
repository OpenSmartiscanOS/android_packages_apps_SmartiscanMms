package org.smartiscan.mms.popup

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.contacts.common.cpx
import org.smartiscan.contacts.common.cpxF
import org.smartiscan.contacts.common.setDesignPx
import org.smartiscan.mms.MmsApp
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.ComposeActivity
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.transaction.Notifier
import org.smartiscan.mms.transaction.SendCoordinator
import org.smartiscan.mms.ui.MC
import org.smartiscan.mms.ui.Ui
import org.smartiscan.mms.ui.round

/** Decides whether a new message opens the pop-up (A11 PopupHelper, spec-a 9.3). Lock screen pop-ups are SystemUI's. */
object PopupCoordinator {
    private var waiting = false

    fun onNewMessage(ctx: Context, thread: Long, address: String, body: String, code: Pair<Long, Long>? = null) {
        val mode = Prefs.popupMode(ctx)
        if (mode == 0) return
        if (Settings.Global.getInt(ctx.contentResolver, Settings.Global.DEVICE_PROVISIONED, 0) == 0) return
        if (MmsApp.listFront || MmsApp.frontThread == thread) return
        val km = ctx.getSystemService(KeyguardManager::class.java)
        if (km.isKeyguardLocked) return // SystemUI draws the lock screen pop-up from our notification
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        if (tm.callState != TelephonyManager.CALL_STATE_IDLE) { afterCall(ctx, thread, address, body, code); return }
        if (mode == 2) return // lock screen only
        start(ctx, thread, address, body, code)
    }

    private fun afterCall(ctx: Context, thread: Long, address: String, body: String, code: Pair<Long, Long>?) {
        if (waiting) return
        waiting = true
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                if (state == TelephonyManager.CALL_STATE_IDLE) {
                    tm.unregisterTelephonyCallback(this); waiting = false
                    Ui.main.postDelayed({ if (Prefs.popupMode(ctx) == 1) start(ctx, thread, address, body, code) }, 2500)
                }
            }
        }
        try { tm.registerTelephonyCallback(ctx.mainExecutor, cb) } catch (e: Exception) { waiting = false }
    }

    private fun start(ctx: Context, thread: Long, address: String, body: String, code: Pair<Long, Long>?) {
        Ui.main.post {
            ctx.startActivity(Intent(ctx, PopupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra("thread_id", thread).putExtra("address", address).putExtra("body", body)
                .putExtra("code_id", code?.first ?: 0L).putExtra("code_date", code?.second ?: 0L))
        }
    }
}

/** Panel with name, text and reply / close (A11 SMPopActivity; sizes from spec-a 9.3.2). */
class PopupActivity : Activity() {
    private lateinit var address: String
    private var thread = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTurnScreenOn(true)
        address = intent.getStringExtra("address").orEmpty().take(64)
        thread = intent.getLongExtra("thread_id", 0)
        val body = intent.getStringExtra("body").orEmpty().take(2000)
        getSystemService(PowerManager::class.java)
        val root = FrameLayout(this).apply { setBackgroundColor(0x99000000.toInt()); setOnClickListener { finish() } }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = round(Color.WHITE, cpxF(40f)); setPadding(cpx(50f), cpx(50f), cpx(50f), cpx(40f)); isClickable = true
        }
        val title = Ui.text(this, "", 50f, MC.RED, true)
        Thread { val n = Names.displayName(this, address); runOnUiThread { title.text = n } }.start()
        panel.addView(title)
        panel.addView(Ui.text(this, body, 45f, MC.NAME).apply { maxLines = 6; setLineSpacing(0f, 1.2f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(30f); bottomMargin = cpx(40f) })
        val edit = EditText(this).apply { setDesignPx(40f); hint = getString(R.string.type_message); visibility = View.GONE; background = round(0xFFF5F5F5.toInt(), cpxF(20f)); setPadding(cpx(30f), cpx(20f), cpx(30f), cpx(20f)) }
        panel.addView(edit, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = cpx(30f) })
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(t: Int, bg: Int, fg: Int, click: () -> Unit) = Ui.text(this, getString(t), 42f, fg, true).apply {
            gravity = Gravity.CENTER; background = round(bg, cpxF(20f)); setOnClickListener { click() }
        }
        val reply = button(R.string.reply, 0xFFE9EEFA.toInt(), MC.PRESSED) {
            if (edit.visibility == View.GONE) { edit.visibility = View.VISIBLE; edit.requestFocus() }
            else { val t = edit.text.toString().trim(); if (t.isNotEmpty()) { SendCoordinator.submit(this, listOf(address), t, -1, useWindow = false); Repo.markRead(this, thread); Notifier.update(this); finish() } }
        }
        val open = button(R.string.open_conversation, 0xFFF0F0F0.toInt(), MC.NAME) {
            startActivity(Notifier.openThread(this, thread, address)); finish()
        }
        val close = button(R.string.close, 0xFFF0F0F0.toInt(), MC.NAME) { finish() }
        // spec B 6.4: "copy" + code label, only for a message with a verification code
        val codeId = intent.getLongExtra("code_id", 0); val codeDate = intent.getLongExtra("code_date", 0)
        val copy = if (codeId > 0) button(R.string.copy_verification_code, 0xFFE9EEFA.toInt(), MC.PRESSED) {
            Thread {
                val c = org.smartiscan.mms.parse.ParseCache.get(this, codeId, codeDate)?.code
                if (c != null) org.smartiscan.mms.parse.CodeClipboard.copy(this, c.label, c.value)
                runOnUiThread { finish() }
            }.start()
        } else null
        for (b in listOfNotNull(copy, reply, open, close)) btns.addView(b, LinearLayout.LayoutParams(0, cpx(120f), 1f).apply { marginStart = cpx(8f); marginEnd = cpx(8f) })
        panel.addView(btns)
        root.addView(panel, FrameLayout.LayoutParams(cpx(1027f), -2, Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL).apply { topMargin = cpx(200f) })
        setContentView(root)
        window.setLayout(-1, -1)
    }
}

/** Class 0 flash message (spec-a 6.5): shown, not stored; "save" stores it. */
class ClassZeroActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        val address = intent.getStringExtra("address").orEmpty().take(64)
        val body = intent.getStringExtra("body").orEmpty().take(2000)
        val sub = intent.getIntExtra("sub", -1)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = round(Color.WHITE, cpxF(30f)); setPadding(cpx(45f), cpx(45f), cpx(45f), cpx(30f)) }
        col.addView(Ui.text(this, getString(R.string.class_zero_title), 50f, MC.NAME, true).apply { gravity = Gravity.CENTER })
        col.addView(Ui.text(this, address, 40f, 0xFF666666.toInt()).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(20f) })
        col.addView(Ui.text(this, body, 42f, 0xFF666666.toInt()).apply { setLineSpacing(cpxF(14.75f), 1f) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(30f) })
        col.addView(Ui.text(this, getString(R.string.class_zero_hint), 25f, 0x66000000).apply { }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(30f) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Ui.text(this, getString(android.R.string.cancel), 45f, MC.NAME).apply { gravity = Gravity.CENTER; setOnClickListener { finish() } }, LinearLayout.LayoutParams(0, cpx(120f), 1f))
        row.addView(Ui.text(this, getString(R.string.save), 45f, MC.PRESSED, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                SendCoordinator.background {
                    val v = android.content.ContentValues().apply {
                        put("address", address); put("body", body); put("date", System.currentTimeMillis()); put("read", 0); put("seen", 0); put("type", 1)
                        put("sub_id", sub); put("thread_id", Repo.threadIdFor(this@ClassZeroActivity, listOf(address)))
                    }
                    contentResolver.insert(android.provider.Telephony.Sms.Inbox.CONTENT_URI, v); Notifier.update(this@ClassZeroActivity)
                }
                finish()
            }
        }, LinearLayout.LayoutParams(0, cpx(120f), 1f))
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = cpx(20f) })
        val root = FrameLayout(this).apply { setBackgroundColor(0x66000000) }
        root.addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { leftMargin = cpx(45f); rightMargin = cpx(45f) })
        setContentView(root)
    }
}

/** "About to send many messages. Are you sure?" (A11 ConfirmRateLimitActivity, spec-a 6.2). */
class ConfirmRateLimitActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val addresses = intent.getStringArrayListExtra("addresses") ?: arrayListOf()
        val body = intent.getStringExtra("body").orEmpty()
        val sub = intent.getIntExtra("sub", -1)
        val d = org.smartiscan.ui.app.AlertDialog.Builder(this).setMessage(R.string.confirm_rate_limit)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setPositiveButton(R.string.rate_limit_confirm) { _, _ ->
                SendCoordinator.submit(this, addresses, body, sub, bypassLimit = true, useWindow = false); finish()
            }.create()
        d.setOnCancelListener { finish() }
        d.show()
    }
}
