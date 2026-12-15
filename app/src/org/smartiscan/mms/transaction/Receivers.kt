package org.smartiscan.mms.transaction

import android.app.Activity
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.Telephony
import android.telephony.SmsMessage
import android.util.Log
import android.widget.Toast
import org.smartiscan.mms.R
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.popup.ClassZeroActivity
import org.smartiscan.mms.parse.CodeBroadcast
import org.smartiscan.mms.parse.NotificationText
import org.smartiscan.mms.parse.ParseCache
import org.smartiscan.mms.popup.PopupCoordinator

private const val TAG = "SmtMms"

/** Runs [work] off the main thread and finishes the broadcast after it. */
internal fun BroadcastReceiver.async(work: () -> Unit) {
    val pr = goAsync()
    Thread {
        try { work() } catch (e: Exception) { Log.w(TAG, "receiver", e) } finally { pr.finish() }
    }.start()
}

/** SMS_DELIVER: as the default SMS app we store the incoming message (spec-a 11, 6.5, 7.2). */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (msgs.isNullOrEmpty()) return
        val subId = intent.getIntExtra("subscription", -1)
        async {
            val first = msgs[0]
            val address = (first.displayOriginatingAddress ?: "").take(64)
            if (address.isEmpty()) return@async
            val body = msgs.joinToString("") { it.displayMessageBody ?: "" }.take(160 * 20)
            if (first.messageClass == SmsMessage.MessageClass.CLASS_0) {
                // flash message: not stored, shown in a dialog (A11 ClassZeroActivity)
                context.startActivity(Intent(context, ClassZeroActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    .putExtra("address", address).putExtra("body", body).putExtra("sub", subId).putExtra("date", first.timestampMillis))
                return@async
            }
            val values = ContentValues().apply {
                put(Telephony.Sms.ADDRESS, address); put(Telephony.Sms.BODY, body)
                put(Telephony.Sms.DATE, System.currentTimeMillis()); put(Telephony.Sms.DATE_SENT, first.timestampMillis)
                put(Telephony.Sms.READ, 0); put(Telephony.Sms.SEEN, 0); put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                put(Telephony.Sms.SUBSCRIPTION_ID, subId)
                put(Telephony.Sms.THREAD_ID, Repo.threadIdFor(context, listOf(address)))
                put(Telephony.Sms.PROTOCOL, first.protocolIdentifier)
                if (first.serviceCenterAddress != null) put(Telephony.Sms.SERVICE_CENTER, first.serviceCenterAddress)
                put(Telephony.Sms.STATUS, first.status)
            }
            val uri = context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
            if (uri != null && Prefs.int(context, Prefs.STORE_LOCATION, 0) == 1) {
                try { context.contentResolver.insert(Uri.parse("content://sms/icc"), values) } catch (e: Exception) { }
            }
            // recognise once on the receive path (spec B 6.1); the result is cached by sms _id
            val smsId = uri?.lastPathSegment?.toLongOrNull() ?: 0L
            val date = values.getAsLong(Telephony.Sms.DATE)
            val parse = if (smsId > 0) ParseCache.parse(context, smsId, date, address, body) else null
            CodeBroadcast.send(context, address, parse)
            Notifier.update(context)
            val thread = values.getAsLong(Telephony.Sms.THREAD_ID) ?: 0L
            val shown = NotificationText.build(context, body, parse)
            PopupCoordinator.onNewMessage(context, thread, address, shown.text.toString(), NotificationText.copyableCode(context, parse)?.let { smsId to date })
        }
    }
}

/** Sent status of outgoing SMS parts (and the members of a group send). */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val ok = resultCode == Activity.RESULT_OK
        val gid = intent.getLongExtra(EXTRA_GROUP, 0)
        val addr = intent.getStringExtra(EXTRA_ADDR) ?: ""
        val last = intent.getBooleanExtra(EXTRA_LAST, true)
        val code = resultCode
        async {
            if (gid > 0) {
                val db = MmsDb.get(context).writableDatabase
                if (!ok) {
                    db.execSQL("UPDATE group_member SET status=3, error_code=$code, updated_at=${System.currentTimeMillis()} WHERE group_id=$gid AND address=?", arrayOf(addr))
                } else if (last) {
                    db.execSQL("UPDATE group_member SET status=1, updated_at=${System.currentTimeMillis()} WHERE group_id=$gid AND address=? AND status<>3", arrayOf(addr))
                }
                db.execSQL("UPDATE group_send SET ok=(SELECT COUNT(*) FROM group_member WHERE group_id=$gid AND status IN (1,2)), failed=(SELECT COUNT(*) FROM group_member WHERE group_id=$gid AND status=3) WHERE group_id=$gid")
                if (!ok) Notifier.failed(context, null)
                SendCoordinator.changed()
                return@async
            }
            if (!ok) {
                SendCoordinator.setType(context, uri, Telephony.Sms.MESSAGE_TYPE_FAILED)
                try { context.contentResolver.update(uri, ContentValues().apply { put(Telephony.Sms.ERROR_CODE, code) }, null, null) } catch (e: Exception) { }
                Notifier.failed(context, uri)
            } else if (last) {
                SendCoordinator.setType(context, uri, Telephony.Sms.MESSAGE_TYPE_SENT)
            }
            SendCoordinator.changed()
        }
    }

    companion object {
        const val ACTION_SENT = "org.smartiscan.mms.action.SMS_SENT"
        const val EXTRA_LAST = "last"
        const val EXTRA_GROUP = "group"
        const val EXTRA_ADDR = "addr"
    }
}

/** Delivery reports (S10): `sms.status` plus a toast, spec-a 6.4. */
class StatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val pdu = intent.getByteArrayExtra("pdu")
        val format = intent.getStringExtra("format")
        val gid = intent.getLongExtra(SmsSentReceiver.EXTRA_GROUP, 0)
        val addr = intent.getStringExtra(SmsSentReceiver.EXTRA_ADDR) ?: ""
        async {
            val status = try { SmsMessage.createFromPdu(pdu, format)?.status ?: 0 } catch (e: Exception) { 0 }
            val complete = status < 0x40 // class 0: received / stored (3GPP 23.040 TP-Status)
            if (gid > 0) {
                val db = MmsDb.get(context).writableDatabase
                db.execSQL("UPDATE group_member SET status=${if (complete) 2 else 3}, updated_at=${System.currentTimeMillis()} WHERE group_id=$gid AND address=?", arrayOf(addr))
                db.execSQL("UPDATE group_send SET ok=(SELECT COUNT(*) FROM group_member WHERE group_id=$gid AND status IN (1,2)), failed=(SELECT COUNT(*) FROM group_member WHERE group_id=$gid AND status=3) WHERE group_id=$gid")
            } else {
                try {
                    context.contentResolver.update(uri, ContentValues().apply {
                        put(Telephony.Sms.STATUS, if (complete) Telephony.Sms.STATUS_COMPLETE else Telephony.Sms.STATUS_FAILED)
                        put(Telephony.Sms.DATE_SENT, System.currentTimeMillis())
                    }, null, null)
                } catch (e: Exception) { }
            }
            SendCoordinator.changed()
            val who = if (addr.isNotEmpty()) Names.displayName(context, addr) else ""
            org.smartiscan.mms.ui.Ui.main.post {
                Toast.makeText(context, context.getString(if (complete) R.string.delivered_toast else R.string.delivery_failed_toast, who), Toast.LENGTH_LONG).show()
            }
        }
    }

    companion object { const val ACTION_DELIVERED = "org.smartiscan.mms.action.SMS_DELIVERED" }
}

/** Alarm of a timed message and boot / package replaced re-arming (spec-a 6.3). */
class ScheduledReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SendCoordinator.ACTION_SCHEDULED) {
            val id = intent.getLongExtra("id", 0)
            async { SendCoordinator.sendScheduled(context, id) }
        } else {
            async { SendCoordinator.rearmAlarms(context) }
        }
    }
}

/** Reply / mark read / dismissed from the notification (spec-a 9.1). */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val thread = intent.getLongExtra(Notifier.EXTRA_THREAD, 0)
        when (intent.action) {
            Notifier.ACTION_REPLY -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()?.take(2000)
                val address = intent.getStringExtra(Notifier.EXTRA_ADDRESS)
                if (text.isNullOrBlank() || address.isNullOrEmpty()) return
                async {
                    SendCoordinator.sendNow(context, listOf(address), text, -1)
                    Repo.markRead(context, thread)
                    Notifier.update(context)
                }
            }
            Notifier.ACTION_MARK_READ -> async { Repo.markRead(context, thread); Notifier.update(context) }
            Notifier.ACTION_DELETED -> { /* swiped away: nothing to clear, the unread rows stay */ }
        }
    }
}

/** SIM_FULL (A11 SimFullReceiver): a notification that points at the SIM message page. */
class SimFullReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.notify("sim_full", 3, android.app.Notification.Builder(context, Notifier.CH_QUIET)
            .setSmallIcon(R.drawable.ic_stat_message).setContentTitle(context.getString(R.string.sim_full_title))
            .setContentText(context.getString(R.string.sim_full_body)).setAutoCancel(true)
            .setContentIntent(android.app.PendingIntent.getActivity(context, 4,
                Intent("org.smartiscan.mms.action.MANAGE_SIM").setPackage(context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE)).build())
    }
}

/** SMS_REJECTED (A11 SmsRejectedReceiver): memory full, tell the user. */
class SmsRejectedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.notify("sms_rejected", 4, android.app.Notification.Builder(context, Notifier.CH_FAILED)
            .setSmallIcon(R.drawable.ic_stat_message).setContentTitle(context.getString(R.string.sms_rejected_title))
            .setContentText(context.getString(R.string.sms_rejected_body)).setAutoCancel(true).build())
    }
}

/** RESPOND_VIA_MESSAGE: send the quick text without a window (spec-a 11). */
class RespondViaMessageService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val to = intent?.data?.schemeSpecificPart
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (!to.isNullOrBlank() && !text.isNullOrEmpty()) SendCoordinator.background {
            SendCoordinator.sendNow(this, to.split(',', ';').filter { it.isNotBlank() }, text, -1)
        }
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
