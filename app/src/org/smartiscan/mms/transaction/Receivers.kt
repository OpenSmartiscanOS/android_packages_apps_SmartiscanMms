package org.smartiscan.mms.transaction

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.Telephony
import android.util.Log
import org.smartiscan.mms.MmsApp
import org.smartiscan.mms.R
import org.smartiscan.mms.compose.ComposeActivity

/** SMS_DELIVER: as default SMS app we store incoming messages ourselves (stage 1: inbox + notification). */
class SmsDeliverReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        if (msgs.isEmpty()) return
        val address = msgs[0].displayOriginatingAddress ?: return
        val body = msgs.joinToString("") { it.displayMessageBody ?: "" }
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.DATE_SENT, msgs[0].timestampMillis)
            put(Telephony.Sms.READ, 0)
            put(Telephony.Sms.SEEN, 0)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
            put(Telephony.Sms.SUBSCRIPTION_ID, intent.getIntExtra("subscription", -1))
        }
        context.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, values)
        val open = PendingIntent.getActivity(context, address.hashCode(),
            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", address, null), context, ComposeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        context.getSystemService(NotificationManager::class.java).notify(address, 1,
            Notification.Builder(context, MmsApp.CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_message)
                .setContentTitle(address).setContentText(body)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(open).setAutoCancel(true).build())
    }
}

/** WAP_PUSH_DELIVER (MMS notification indications): MMS download comes in a later stage. */
class MmsWapPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Log.i("SmtMms", "WAP push " + intent.type)
    }
}

/** Sent status of outgoing SMS parts. */
class SmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        if (!intent.getBooleanExtra(EXTRA_LAST, true)) return
        Sms.setType(context, uri, if (resultCode == Activity.RESULT_OK) Telephony.Sms.MESSAGE_TYPE_SENT
            else Telephony.Sms.MESSAGE_TYPE_FAILED)
    }

    companion object {
        const val ACTION_SENT = "org.smartiscan.mms.action.SMS_SENT"
        const val EXTRA_LAST = "last"
    }
}

/** RESPOND_VIA_MESSAGE (A16 Telecom sends call rejection texts itself; kept for the SMS role). */
class RespondViaMessageService : Service() {
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val to = intent?.data?.schemeSpecificPart
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)
        if (!to.isNullOrBlank() && !text.isNullOrEmpty()) Sms.send(this, to, text)
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
