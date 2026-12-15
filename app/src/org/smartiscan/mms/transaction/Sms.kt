package org.smartiscan.mms.transaction

import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Telephony
import android.telephony.SmsManager

/** SMS send and store through public API (stage 1; A11 SmsMessageSender). Standard Sms.TYPE values only. */
object Sms {
    fun send(ctx: Context, address: String, body: String) {
        if (address.isBlank() || body.isEmpty()) return
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, address)
            put(Telephony.Sms.BODY, body)
            put(Telephony.Sms.DATE, System.currentTimeMillis())
            put(Telephony.Sms.READ, 1)
            put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
            put(Telephony.Sms.THREAD_ID, Telephony.Threads.getOrCreateThreadId(ctx, address))
        }
        val uri = ctx.contentResolver.insert(Telephony.Sms.CONTENT_URI, values) ?: return
        val sm = ctx.getSystemService(SmsManager::class.java)
        val parts = sm.divideMessage(body)
        val sent = ArrayList<PendingIntent>()
        for (i in parts.indices) {
            sent += PendingIntent.getBroadcast(ctx, (uri.hashCode() * 31 + i),
                Intent(SmsSentReceiver.ACTION_SENT, uri, ctx, SmsSentReceiver::class.java)
                    .putExtra(SmsSentReceiver.EXTRA_LAST, i == parts.size - 1),
                PendingIntent.FLAG_IMMUTABLE)
        }
        sm.sendMultipartTextMessage(address, null, parts, sent, null)
    }

    fun setType(ctx: Context, uri: Uri, type: Int) {
        ctx.contentResolver.update(uri, ContentValues().apply { put(Telephony.Sms.TYPE, type) }, null, null)
    }
}
