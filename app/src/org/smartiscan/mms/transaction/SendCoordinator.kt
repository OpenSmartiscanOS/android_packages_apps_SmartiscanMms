package org.smartiscan.mms.transaction

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Send state machine (spec-a 6.1): UI submit -> [4 s window, only when "cancel send" is on] -> insert sms ->
 * sendMultipartTextMessage -> sent / delivery callbacks. Also timed messages (6.3), group sends (6.2) and the
 * rate check (6.2). Telephony standard `Sms.type` values only.
 */
object SendCoordinator {
    private const val TAG = "SmtMmsSend"
    const val WINDOW_MS = 4000L
    const val MAX_RECIPIENTS = 100
    const val ACTION_SCHEDULED = "org.smartiscan.mms.action.SCHEDULED_FIRE"
    private const val RATE_WINDOW_MS = 60_000L
    private const val RATE_LIMIT = 30

    // window states (send_window.state)
    const val W_WAITING = 0
    const val W_SENT = 1
    const val W_CANCELED = 2
    const val W_ABANDONED = 3

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val pendingFire = HashMap<Long, Runnable>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun changed() { main.post { for (l in listeners) l() } }

    fun background(r: () -> Unit) { io.execute { try { r() } catch (e: Exception) { Log.w(TAG, "background", e) } } }

    class Result(val windowId: Long = 0, val limited: Boolean = false)

    private fun clean(addresses: List<String>): List<String> =
        addresses.map { it.trim().take(64) }.filter { it.isNotEmpty() }.distinct().take(MAX_RECIPIENTS)

    // ---- rate limit (A11 C2158M / ConfirmRateLimitActivity) ----

    private fun recentCount(ctx: Context): Int {
        val now = System.currentTimeMillis()
        val log = Prefs.sp(ctx).getString(Prefs.RATE_LOG, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < RATE_WINDOW_MS }
        return log.size
    }

    private fun noteSent(ctx: Context, n: Int) {
        val now = System.currentTimeMillis()
        val log = Prefs.sp(ctx).getString(Prefs.RATE_LOG, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.filter { now - it < RATE_WINDOW_MS }.toMutableList()
        repeat(n) { log += now }
        Prefs.sp(ctx).edit().putString(Prefs.RATE_LOG, log.takeLast(200).joinToString(",")).apply()
    }

    // ---- submit from the compose page ----

    /** SMS from the compose page: opens the cancel window when the setting is on. */
    fun submit(ctx: Context, addresses0: List<String>, body: String, subId: Int, bypassLimit: Boolean = false, useWindow: Boolean = true): Result {
        val addresses = clean(addresses0)
        if (addresses.isEmpty() || body.isEmpty()) return Result()
        if (!bypassLimit && recentCount(ctx) + addresses.size > RATE_LIMIT) {
            ctx.startActivity(Intent(ctx, org.smartiscan.mms.popup.ConfirmRateLimitActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putStringArrayListExtra("addresses", ArrayList(addresses)).putExtra("body", body).putExtra("sub", subId))
            return Result(limited = true)
        }
        if (!useWindow || !Prefs.bool(ctx, Prefs.CANCEL_SEND, true)) {
            background { sendNow(ctx, addresses, body, subId) }
            return Result()
        }
        val now = System.currentTimeMillis()
        val db = MmsDb.get(ctx).writableDatabase
        val id = db.insert("send_window", null, ContentValues().apply {
            put("thread_id", 0); put("addresses", Repo.toJson(addresses)); put("body", body); put("sub_id", subId)
            put("created_at", now); put("due_at", now + WINDOW_MS); put("state", W_WAITING)
        })
        val r = Runnable { synchronized(pendingFire) { pendingFire.remove(id) }; background { fire(ctx, id) } }
        synchronized(pendingFire) { pendingFire[id] = r }
        main.postDelayed(r, WINDOW_MS)
        changed()
        return Result(windowId = id)
    }

    private fun fire(ctx: Context, id: Long) {
        val db = MmsDb.get(ctx).writableDatabase
        var addresses = emptyList<String>(); var body = ""; var sub = -1
        db.rawQuery("SELECT addresses, body, sub_id, state FROM send_window WHERE id=?", arrayOf(id.toString())).use {
            if (!it.moveToFirst() || it.getInt(3) != W_WAITING) return
            addresses = Repo.fromJson(it.getString(0)); body = it.getString(1) ?: ""; sub = it.getInt(2)
        }
        db.execSQL("UPDATE send_window SET state=$W_SENT WHERE id=$id")
        sendNow(ctx, addresses, body, sub)
        db.execSQL("DELETE FROM send_window WHERE id=$id")
        changed()
    }

    /** Cancel inside the window; false when it already went out. */
    fun cancelWindow(ctx: Context, id: Long): Boolean {
        val r = synchronized(pendingFire) { pendingFire.remove(id) } ?: return false
        main.removeCallbacks(r)
        MmsDb.get(ctx).writableDatabase.execSQL("UPDATE send_window SET state=$W_CANCELED WHERE id=$id AND state=$W_WAITING")
        changed()
        return true
    }

    /** Cancelled rows live until the page is left (spec-a 10). */
    fun clearCanceled(ctx: Context) {
        MmsDb.get(ctx).writableDatabase.execSQL("DELETE FROM send_window WHERE state=$W_CANCELED OR state=$W_ABANDONED")
    }

    /** App start: a window cut short by a process death is lost; A11 marks it failed (spec-a 4.5, 17 #3). */
    fun recover(ctx: Context) {
        background {
            val db = MmsDb.get(ctx).writableDatabase
            val now = System.currentTimeMillis()
            db.rawQuery("SELECT id, addresses, body, sub_id FROM send_window WHERE state=$W_WAITING", null).use {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    if (synchronized(pendingFire) { pendingFire.containsKey(id) }) continue
                    for (a in Repo.fromJson(it.getString(1))) insertSms(ctx, a, it.getString(2) ?: "", it.getInt(3), Telephony.Sms.MESSAGE_TYPE_FAILED, now)
                    db.execSQL("UPDATE send_window SET state=$W_ABANDONED WHERE id=$id")
                }
            }
            db.execSQL("DELETE FROM send_window WHERE state=$W_CANCELED OR state=$W_ABANDONED")
            rearmAlarms(ctx)
        }
    }

    // ---- sending ----

    /** Writes and sends; blocking, off the main thread. Returns the provider row of a single send. */
    fun sendNow(ctx: Context, addresses0: List<String>, body: String, subId: Int): Uri? {
        val addresses = clean(addresses0)
        if (addresses.isEmpty() || body.isEmpty()) return null
        noteSent(ctx, addresses.size)
        val r = if (addresses.size == 1) sendOne(ctx, addresses[0], body, subId, 0L) else sendGroup(ctx, addresses, body, subId)
        changed()
        return r
    }

    private fun insertSms(ctx: Context, address: String, body: String, subId: Int, type: Int, date: Long, threadId: Long = 0): Uri? {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address); put(Telephony.Sms.BODY, body); put(Telephony.Sms.DATE, date)
            put(Telephony.Sms.READ, 1); put(Telephony.Sms.SEEN, 1); put(Telephony.Sms.TYPE, type)
            put(Telephony.Sms.THREAD_ID, if (threadId != 0L) threadId else Repo.threadIdFor(ctx, listOf(address)))
            if (subId >= 0) put(Telephony.Sms.SUBSCRIPTION_ID, subId)
        }
        return try { ctx.contentResolver.insert(Telephony.Sms.CONTENT_URI, values) } catch (e: Exception) { Log.w(TAG, "insert", e); null }
    }

    private fun smsManager(ctx: Context, subId: Int): SmsManager =
        if (subId >= 0) ctx.getSystemService(SmsManager::class.java).createForSubscriptionId(subId) else ctx.getSystemService(SmsManager::class.java)

    private fun sendOne(ctx: Context, address: String, body: String, subId: Int, groupId: Long): Uri? {
        val uri = insertSms(ctx, address, body, subId, Telephony.Sms.MESSAGE_TYPE_OUTBOX, System.currentTimeMillis()) ?: return null
        dispatch(ctx, uri, address, body, subId, groupId)
        return uri
    }

    /** Hands the text to the radio (one multipart send), callbacks carry [uri]. */
    private fun dispatch(ctx: Context, uri: Uri, address: String, body: String, subId: Int, groupId: Long) {
        val sm = smsManager(ctx, subId)
        val parts = sm.divideMessage(body)
        val report = Prefs.bool(ctx, Prefs.DELIVERY_REPORT, false)
        val sent = ArrayList<PendingIntent>(); val delivered = ArrayList<PendingIntent>()
        for (i in parts.indices) {
            val last = i == parts.size - 1
            sent += PendingIntent.getBroadcast(ctx, (uri.hashCode() * 31 + i * 2 + groupId.toInt()),
                Intent(SmsSentReceiver.ACTION_SENT, uri, ctx, SmsSentReceiver::class.java)
                    .putExtra(SmsSentReceiver.EXTRA_LAST, last).putExtra(SmsSentReceiver.EXTRA_GROUP, groupId).putExtra(SmsSentReceiver.EXTRA_ADDR, address),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (report) delivered += PendingIntent.getBroadcast(ctx, (uri.hashCode() * 31 + i * 2 + 1),
                Intent(StatusReceiver.ACTION_DELIVERED, uri, ctx, StatusReceiver::class.java)
                    .putExtra(SmsSentReceiver.EXTRA_GROUP, groupId).putExtra(SmsSentReceiver.EXTRA_ADDR, address),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        try {
            sm.sendMultipartTextMessage(address, null, parts, sent, if (report) delivered else null)
        } catch (e: Exception) {
            Log.w(TAG, "send", e)
            setType(ctx, uri, Telephony.Sms.MESSAGE_TYPE_FAILED)
            Notifier.failed(ctx, uri)
        }
    }

    /** Group send (spec-a 6.2): one provider message in the multi person thread, one radio send per member. */
    private fun sendGroup(ctx: Context, addresses: List<String>, body: String, subId: Int): Uri? {
        val thread = Repo.threadIdFor(ctx, addresses)
        val now = System.currentTimeMillis()
        val uri = insertSms(ctx, addresses.joinToString(";"), body, subId, Telephony.Sms.MESSAGE_TYPE_SENT, now, thread) ?: return null
        val db = MmsDb.get(ctx).writableDatabase
        val gid = db.insert("group_send", null, ContentValues().apply {
            put("thread_id", thread); put("body", body); put("created_at", now); put("sub_id", subId)
            put("total", addresses.size); put("ok", 0); put("failed", 0); put("sms_id", android.content.ContentUris.parseId(uri))
        })
        for (a in addresses) db.insert("group_member", null, ContentValues().apply {
            put("group_id", gid); put("address", a); put("status", 0); put("error_code", 0); put("updated_at", now)
        })
        for (a in addresses) {
            // the member copy only goes to the radio; the thread keeps the single message
            val member = Uri.parse("content://sms/group/$gid")
            dispatch(ctx, Uri.withAppendedPath(member, Uri.encode(a)), a, body, subId, gid)
            Thread.sleep(150) // spread the sends a little
        }
        return uri
    }

    fun setType(ctx: Context, uri: Uri, type: Int) {
        try { ctx.contentResolver.update(uri, ContentValues().apply { put(Telephony.Sms.TYPE, type) }, null, null) } catch (e: Exception) { }
    }

    /** "Send again" of a failed bubble (spec-a 6.1): the old row goes, a new one is written and sent. */
    fun resend(ctx: Context, smsId: Long) {
        background {
            val u = android.content.ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, smsId)
            var addr: String? = null; var body: String? = null; var sub = -1
            ctx.contentResolver.query(u, arrayOf("address", "body", "sub_id"), null, null, null)?.use {
                if (it.moveToFirst()) { addr = it.getString(0); body = it.getString(1); sub = it.getInt(2) }
            }
            val a = addr; val b = body
            if (a != null && b != null) {
                ctx.contentResolver.delete(u, null, null)
                sendNow(ctx, a.split(';').filter { it.isNotBlank() }, b, sub)
            }
        }
    }

    // ---- timed messages (spec-a 6.3) ----

    fun schedule(ctx: Context, addresses0: List<String>, body: String, subId: Int, fireAt: Long, existingId: Long = 0): Long {
        val addresses = clean(addresses0)
        if (addresses.isEmpty() || body.isEmpty()) return 0
        val db = MmsDb.get(ctx).writableDatabase
        val now = System.currentTimeMillis()
        val id = if (existingId > 0) {
            db.execSQL("UPDATE scheduled SET fire_at=?, edited_at=? WHERE id=?", arrayOf(fireAt, now, existingId)); existingId
        } else db.insert("scheduled", null, ContentValues().apply {
            put("thread_id", 0); put("thread_key", MmsDb.threadKey(addresses)); put("addresses", Repo.toJson(addresses)); put("body", body)
            put("sub_id", subId); put("fire_at", fireAt); put("created_at", now); put("state", 0)
        })
        arm(ctx, id, fireAt)
        changed()
        return id
    }

    private fun alarmIntent(ctx: Context, id: Long) = PendingIntent.getBroadcast(ctx, id.toInt(),
        Intent(ACTION_SCHEDULED, Uri.parse("smtmms://scheduled/$id"), ctx, ScheduledReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun arm(ctx: Context, id: Long, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(ctx, id)
        try {
            if (am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun disarm(ctx: Context, id: Long) { ctx.getSystemService(AlarmManager::class.java).cancel(alarmIntent(ctx, id)) }

    /** Boot or app start: rebuild the alarms; what is overdue goes out at once. */
    fun rearmAlarms(ctx: Context) {
        val db = MmsDb.get(ctx).writableDatabase
        val now = System.currentTimeMillis()
        db.rawQuery("SELECT id, fire_at FROM scheduled WHERE state=0", null).use {
            while (it.moveToNext()) if (it.getLong(1) <= now) background { sendScheduled(ctx, it.getLong(0)) } else arm(ctx, it.getLong(0), it.getLong(1))
        }
    }

    fun sendScheduled(ctx: Context, id: Long) {
        val db = MmsDb.get(ctx).writableDatabase
        var addresses = emptyList<String>(); var body = ""; var sub = -1
        db.rawQuery("SELECT addresses, body, sub_id, state FROM scheduled WHERE id=?", arrayOf(id.toString())).use {
            if (!it.moveToFirst() || it.getInt(3) != 0) return
            addresses = Repo.fromJson(it.getString(0)); body = it.getString(1) ?: ""; sub = it.getInt(2)
        }
        db.execSQL("UPDATE scheduled SET state=1 WHERE id=$id")
        val uri = sendNow(ctx, addresses, body, sub)
        if (uri != null) db.execSQL("UPDATE scheduled SET sms_id=${android.content.ContentUris.parseId(uri)} WHERE id=$id")
        else db.execSQL("UPDATE scheduled SET state=3 WHERE id=$id")
        changed()
    }

    fun cancelScheduled(ctx: Context, id: Long) {
        disarm(ctx, id)
        MmsDb.get(ctx).writableDatabase.execSQL("UPDATE scheduled SET state=2 WHERE id=$id AND state=0")
        changed()
    }
}
