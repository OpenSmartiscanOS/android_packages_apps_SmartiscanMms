package org.smartiscan.mms.transaction

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.telephony.TelephonyManager
import org.smartiscan.contacts.common.NameAvatar
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.ComposeActivity
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.list.ConversationListActivity
import org.smartiscan.mms.parse.CopyCodeReceiver
import org.smartiscan.mms.parse.NotificationText
import org.smartiscan.mms.parse.ParseCache

/** New message and failure notifications (spec-a 9.1). The card style belongs to SystemUI. */
object Notifier {
    const val CH_NEW = "sms_new"
    const val CH_IN_CALL = "sms_in_call"
    const val CH_QUIET = "sms_quiet"
    const val CH_FAILED = "sms_failed"
    /** Verification code messages only: HIGH so A16 shows them heads-up for the A11 20 s stay (user 2026-12-15). */
    const val CH_CODE = "sms_code"
    const val GROUP = "group_key_mms"
    const val TAG = "mms_new"
    const val ID_NEW = 1
    const val ID_FAILED = 2
    const val ACTION_REPLY = "org.smartiscan.mms.action.REPLY"
    const val ACTION_MARK_READ = "org.smartiscan.mms.action.MARK_READ"
    const val ACTION_DELETED = "org.smartiscan.mms.action.NOTIFICATION_DELETED"
    const val KEY_REPLY = "reply_text"
    const val EXTRA_THREAD = "org.smartiscan.extra.SMS_THREAD_ID"
    const val EXTRA_ADDRESS = "org.smartiscan.extra.SMS_ADDRESS"
    private const val MAX_LINES = 8

    fun createChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("messages")
        val enabled = Prefs.bool(ctx, Prefs.NOTIFICATION_ENABLED, true)
        fun ch(id: String, name: Int, imp: Int, cfg: NotificationChannel.() -> Unit = {}) {
            if (nm.getNotificationChannel(id) != null) return
            nm.createNotificationChannel(NotificationChannel(id, ctx.getString(name), if (enabled) imp else NotificationManager.IMPORTANCE_NONE).apply {
                setShowBadge(true); cfg()
            })
        }
        ch(CH_NEW, R.string.channel_new, NotificationManager.IMPORTANCE_DEFAULT) { enableVibration(true); enableLights(true) }
        ch(CH_IN_CALL, R.string.channel_in_call, NotificationManager.IMPORTANCE_DEFAULT) {
            setSound(android.provider.Settings.System.DEFAULT_NOTIFICATION_URI, android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING).build())
            vibrationPattern = longArrayOf(0, 120)
        }
        ch(CH_QUIET, R.string.channel_quiet, NotificationManager.IMPORTANCE_LOW) { setSound(null, null) }
        ch(CH_FAILED, R.string.channel_failed, NotificationManager.IMPORTANCE_DEFAULT)
        ch(CH_CODE, R.string.channel_code, NotificationManager.IMPORTANCE_HIGH) { enableVibration(true); enableLights(true) }
    }

    /** S02: all channels follow the switch (importance NONE when off). */
    fun setEnabled(ctx: Context, on: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        for (id in listOf(CH_NEW, CH_IN_CALL, CH_QUIET, CH_FAILED, CH_CODE)) {
            nm.deleteNotificationChannel(id)
        }
        Prefs.setBool(ctx, Prefs.NOTIFICATION_ENABLED, on)
        createChannels(ctx)
    }

    private fun privacy(ctx: Context): Boolean =
        Prefs.int(ctx, Prefs.NOTIFICATION_DETAIL, 0) == 1 && ctx.getSystemService(KeyguardManager::class.java).isDeviceSecure

    private class Unread(val thread: Long, val address: String, val body: String, val date: Long, val mms: Boolean, val id: Long = 0)

    private fun unread(ctx: Context): List<Unread> {
        val out = ArrayList<Unread>()
        try {
            ctx.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, arrayOf("thread_id", "address", "body", "date", "_id"),
                "read=0", null, "date DESC LIMIT 50")?.use {
                while (it.moveToNext()) out += Unread(it.getLong(0), it.getString(1) ?: "", it.getString(2) ?: "", it.getLong(3), false, it.getLong(4))
            }
            ctx.contentResolver.query(Telephony.Mms.Inbox.CONTENT_URI, arrayOf("_id", "thread_id", "date", "m_type"),
                "read=0 AND m_type IN (130,132)", null, "date DESC LIMIT 20")?.use {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    var from = ""; var text = ""
                    ctx.contentResolver.query(Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type=137", null, null)?.use { a -> if (a.moveToFirst()) from = a.getString(0) ?: "" }
                    ctx.contentResolver.query(Uri.parse("content://mms/part"), arrayOf("text"), "mid=$id AND ct='text/plain'", null, null)?.use { a -> if (a.moveToFirst()) text = a.getString(0) ?: "" }
                    out += Unread(it.getLong(1), from, text.ifEmpty { ctx.getString(R.string.mms_snippet) }, it.getLong(2) * 1000, true)
                }
            }
        } catch (e: Exception) { }
        return out.sortedByDescending { it.date }
    }

    /** Rebuilds the one new-message notification from the unread rows (A11 MessagingNotification.updateNotification). */
    /** Notification text of one unread message: code in bold, salary hidden (spec B 6.2, 7), parsed on a worker thread. */
    private fun shown(ctx: Context, u: Unread): CharSequence {
        val r = if (u.mms || u.id <= 0) null else ParseCache.getOrParse(ctx, u.id, u.date, u.address, u.body)
        return NotificationText.build(ctx, u.body, r).text
    }

    fun update(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val list = unread(ctx)
        if (list.isEmpty()) { nm.cancel(TAG, ID_NEW); return }
        val threads = list.map { it.thread }.distinct()
        val priv = privacy(ctx)
        val inCall = ctx.getSystemService(TelephonyManager::class.java).callState != TelephonyManager.CALL_STATE_IDLE
        val b = Notification.Builder(ctx, if (inCall) CH_IN_CALL else CH_NEW)
            .setSmallIcon(R.drawable.ic_stat_message).setCategory(Notification.CATEGORY_MESSAGE)
            .setWhen(list[0].date).setShowWhen(true).setAutoCancel(true).setOnlyAlertOnce(false)
            .setGroup(GROUP).setVisibility(if (priv) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setDeleteIntent(PendingIntent.getBroadcast(ctx, 7, Intent(ACTION_DELETED, null, ctx, NotificationActionReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
        val extras = Bundle()
        if (threads.size == 1) {
            val thread = threads[0]
            val first = list[0]
            val name = Names.displayName(ctx, first.address)
            val info = Names.lookup(ctx, first.address)
            val firstParse = if (first.mms || first.id <= 0) null else ParseCache.getOrParse(ctx, first.id, first.date, first.address, first.body)
            val shown = NotificationText.build(ctx, first.body, firstParse).text
            b.setContentTitle(if (priv) ctx.getString(R.string.notif_privacy_title) else name)
            b.setContentText(if (priv) countText(ctx, list.size) else shown)
            b.setTicker(if (priv) ctx.getString(R.string.notif_privacy_ticker) else shown)
            if (!priv) {
                b.setLargeIcon(avatar(ctx, info.name, info.photoUri))
                if (list.size > 1) b.setStyle(Notification.BigTextStyle().bigText(android.text.SpannableStringBuilder().also { sb -> list.forEachIndexed { i, u -> if (i > 0) sb.append("\n"); sb.append(shown(ctx, u)) } })
                    .setSummaryText(ctx.getString(R.string.new_messages_count, list.size)))
                else b.setStyle(Notification.BigTextStyle().bigText(shown))
            } else b.setPublicVersion(publicVersion(ctx, list.size))
            b.setContentIntent(PendingIntent.getActivity(ctx, thread.toInt(), openThread(ctx, thread, first.address), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            val reply = Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_message), ctx.getString(R.string.reply),
                PendingIntent.getBroadcast(ctx, thread.toInt(), Intent(ACTION_REPLY, null, ctx, NotificationActionReceiver::class.java)
                    .putExtra(EXTRA_THREAD, thread).putExtra(EXTRA_ADDRESS, first.address), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel(ctx.getString(R.string.reply)).build()).setAllowGeneratedReplies(true).build()
            val mark = Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_message), ctx.getString(R.string.mark_read),
                PendingIntent.getBroadcast(ctx, thread.toInt() + 1, Intent(ACTION_MARK_READ, null, ctx, NotificationActionReceiver::class.java)
                    .putExtra(EXTRA_THREAD, thread), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
            b.addAction(reply).addAction(mark)
            val code = NotificationText.copyableCode(ctx, firstParse)
            if (code != null && !priv) {
                b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat_message), ctx.getString(R.string.copy_verification_code),
                    PendingIntent.getBroadcast(ctx, first.id.toInt(), Intent(CopyCodeReceiver.ACTION, null, ctx, CopyCodeReceiver::class.java)
                        .putExtra(CopyCodeReceiver.EXTRA_ID, first.id).putExtra(CopyCodeReceiver.EXTRA_DATE, first.date), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
            }
            extras.putLong(EXTRA_THREAD, thread); extras.putString(EXTRA_ADDRESS, first.address)
        } else {
            val title = ctx.getString(R.string.new_messages_count, list.size)
            b.setContentTitle(if (priv) ctx.getString(R.string.notif_privacy_title) else title)
            b.setContentText(if (priv) countText(ctx, list.size) else ctx.getString(R.string.notif_multi_text, threads.size))
            b.setTicker(if (priv) ctx.getString(R.string.notif_privacy_ticker) else title)
            if (!priv) {
                val st = Notification.InboxStyle().setSummaryText(title)
                for (u in list.take(MAX_LINES)) st.addLine(android.text.SpannableStringBuilder(Names.displayName(ctx, u.address) + " ").append(shown(ctx, u)))
                b.setStyle(st)
            } else b.setPublicVersion(publicVersion(ctx, list.size))
            b.setContentIntent(PendingIntent.getActivity(ctx, 3, Intent(Intent.ACTION_MAIN).setType("vnd.android-dir/mms-sms")
                .setClass(ctx, ConversationListActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE))
        }
        // Newest message is a verification code (single or several conversations): A11 keeps it heads-up 20 s;
        // its own HIGH channel, the other messages stay on the DEFAULT channel (user 2026-12-15)
        val newest = list[0]
        val newestParse = if (newest.mms || newest.id <= 0) null else ParseCache.getOrParse(ctx, newest.id, newest.date, newest.address, newest.body)
        if (!priv && NotificationText.copyableCode(ctx, newestParse) != null) {
            extras.putLong("org.smartiscan.extra.HEADS_UP_STAY_MS", 20000L)
            if (!inCall) b.setChannelId(CH_CODE)
        }
        b.addExtras(extras)
        nm.notify(TAG, ID_NEW, b.build())
    }

    private fun countText(ctx: Context, n: Int) = ctx.getString(R.string.notif_privacy_text, n)

    private fun publicVersion(ctx: Context, n: Int): Notification = Notification.Builder(ctx, CH_NEW)
        .setSmallIcon(R.drawable.ic_stat_message).setContentTitle(ctx.getString(R.string.notif_privacy_title))
        .setContentText(countText(ctx, n)).build()

    fun openThread(ctx: Context, thread: Long, address: String): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("content://mms-sms/conversations/$thread"), ctx, ComposeActivity::class.java)
            .putExtra("thread_id", thread).putExtra("address", address)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    /** Drops the notification of a thread that was read (opened, marked read, deleted). */
    fun threadRead(ctx: Context) { update(ctx) }

    /** "Message not sent" (spec-a 9.1, CAP-30). */
    fun failed(ctx: Context, smsUri: Uri?, mms: Boolean = false, download: Boolean = false) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        var thread = 0L; var address = ""
        if (smsUri != null && smsUri.authority == "sms") try {
            ctx.contentResolver.query(smsUri, arrayOf("thread_id", "address"), null, null, null)?.use {
                if (it.moveToFirst()) { thread = it.getLong(0); address = it.getString(1) ?: "" }
            }
        } catch (e: Exception) { }
        val title = ctx.getString(if (download) R.string.mms_download_failed_title else R.string.send_failed_title)
        val intent = if (thread != 0L) openThread(ctx, thread, address) else Intent(Intent.ACTION_MAIN).setClass(ctx, ConversationListActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        nm.notify("mms_failed", ID_FAILED, Notification.Builder(ctx, CH_FAILED)
            .setSmallIcon(R.drawable.ic_stat_message).setContentTitle(title).setContentText(ctx.getString(R.string.failed_body))
            .setTicker(title).setAutoCancel(true).setCategory(Notification.CATEGORY_ERROR)
            .setContentIntent(PendingIntent.getActivity(ctx, 9, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    /** Circle avatar of 160 px for the large icon: contact photo or the initials. */
    fun avatar(ctx: Context, name: String?, photoUri: String?): Bitmap {
        val size = 160
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.clipPath(Path().apply { addCircle(size / 2f, size / 2f, size / 2f, Path.Direction.CW) })
        var photo: Bitmap? = null
        if (photoUri != null) try { photo = ctx.contentResolver.openInputStream(Uri.parse(photoUri))?.use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { }
        if (photo != null) c.drawBitmap(photo, android.graphics.Rect(0, 0, photo.width, photo.height), android.graphics.Rect(0, 0, size, size), p)
        else {
            p.color = 0xFF8CA3D8.toInt(); c.drawCircle(size / 2f, size / 2f, size / 2f, p)
            val t = NameAvatar.text(name)
            if (t != null) {
                p.color = 0xFFFFFFFF.toInt(); p.textAlign = Paint.Align.CENTER; p.textSize = 64f
                c.drawText(t, size / 2f, size / 2f - (p.descent() + p.ascent()) / 2, p)
            }
        }
        return out
    }
}
