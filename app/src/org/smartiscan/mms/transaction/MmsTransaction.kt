package org.smartiscan.mms.transaction

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.BlockedNumberContract
import android.provider.Telephony
import android.support.v7.mms.pdu.NotificationInd
import android.support.v7.mms.pdu.NotifyRespInd
import android.support.v7.mms.pdu.PduComposer
import android.support.v7.mms.pdu.PduHeaders
import android.support.v7.mms.pdu.PduParser
import android.support.v7.mms.pdu.RetrieveConf
import android.telephony.SmsManager
import android.util.Log
import org.smartiscan.mms.data.MmsDb
import org.smartiscan.mms.data.Prefs
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.popup.PopupCoordinator
import java.io.File

private const val TAG = "SmtMmsTx"

private fun smsMgr(ctx: Context, subId: Int): SmsManager =
    if (subId >= 0) ctx.getSystemService(SmsManager::class.java).createForSubscriptionId(subId) else ctx.getSystemService(SmsManager::class.java)

/** MMS send and download through SmsManager with `SmartiscanMmsLib` PDUs (spec-a 5.1, 5.3). */
object MmsTransaction {
    /** One MMS to many recipients. Returns false when nothing could be written. */
    fun send(ctx: Context, addresses: List<String>, subject: String?, text: String?, atts: List<Attachment>, subId: Int): Boolean {
        val out = MmsStore.compose(ctx, addresses, subject, text, atts, subId) ?: return false
        val fileUri = MmsFileProvider.uriOf(out.pduFile)
        MmsFileProvider.grant(ctx, fileUri, false)
        val sent = PendingIntent.getBroadcast(ctx, out.uri.hashCode(),
            Intent(MmsSentReceiver.ACTION, out.uri, ctx, MmsSentReceiver::class.java).putExtra("file", out.pduFile.name),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            smsMgr(ctx, subId).sendMultimediaMessage(ctx, fileUri, null, Bundle(), sent)
        } catch (e: Exception) {
            Log.w(TAG, "sendMultimediaMessage", e)
            fail(ctx, out.uri)
            return true
        }
        SendCoordinator.changed()
        return true
    }

    fun fail(ctx: Context, mms: Uri) {
        try { ctx.contentResolver.update(mms, ContentValues().apply { put("msg_box", 5); put("err_type", 1) }, null, null) } catch (e: Exception) { }
        Notifier.failed(ctx, null, mms = true)
        SendCoordinator.changed()
    }

    fun resend(ctx: Context, mmsId: Long) {
        SendCoordinator.background {
            val u = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, mmsId)
            var thread = 0L; var sub = -1; var subject: String? = null
            ctx.contentResolver.query(u, arrayOf("thread_id", "sub_id", "sub"), null, null, null)?.use { if (it.moveToFirst()) { thread = it.getLong(0); sub = it.getInt(1); subject = it.getString(2) } }
            val addrs = ArrayList<String>()
            ctx.contentResolver.query(Uri.parse("content://mms/$mmsId/addr"), arrayOf("address"), "type=151", null, null)?.use { while (it.moveToNext()) addrs += it.getString(0) ?: "" }
            var text: String? = null
            val atts = ArrayList<Attachment>()
            ctx.contentResolver.query(Uri.parse("content://mms/part"), arrayOf("_id", "ct", "text", "name"), "mid=$mmsId", null, "_id")?.use {
                while (it.moveToNext()) {
                    val ct = it.getString(1) ?: continue
                    if (ct == "application/smil") continue
                    if (ct == "text/plain") text = it.getString(2)
                    else MmsStore.prepare(ctx, ContentUris.withAppendedId(Uri.parse("content://mms/part"), it.getLong(0)), ct, MmsStore.maxMessageSize(ctx, sub))?.let { a -> atts += a }
                }
            }
            if (addrs.isNotEmpty()) {
                ctx.contentResolver.delete(u, null, null)
                send(ctx, addrs.filter { it.isNotBlank() }, subject, text, atts, sub)
            }
        }
    }

    /** Downloads the message behind the notification row [notif]. */
    fun download(ctx: Context, notif: Uri) {
        var loc: String? = null; var sub = -1
        ctx.contentResolver.query(notif, arrayOf("ct_l", "sub_id"), null, null, null)?.use { if (it.moveToFirst()) { loc = it.getString(0); sub = it.getInt(1) } }
        val location = loc?.takeIf { it.startsWith("http") } ?: return
        val f = File(MmsFileProvider.dir(ctx), "dl_${System.nanoTime()}.dat")
        f.createNewFile()
        val fileUri = MmsFileProvider.uriOf(f)
        MmsFileProvider.grant(ctx, fileUri, true)
        setDownloading(ctx, notif, true)
        val pi = PendingIntent.getBroadcast(ctx, notif.hashCode(),
            Intent(MmsDownloadedReceiver.ACTION, notif, ctx, MmsDownloadedReceiver::class.java).putExtra("file", f.name),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            smsMgr(ctx, sub).downloadMultimediaMessage(ctx, location, fileUri, Bundle(), pi)
        } catch (e: Exception) {
            Log.w(TAG, "download", e)
            setDownloading(ctx, notif, false)
            Notifier.failed(ctx, null, mms = true, download = true)
        }
    }

    fun setDownloading(ctx: Context, notif: Uri, on: Boolean) {
        val id = ContentUris.parseId(notif)
        val db = MmsDb.get(ctx).writableDatabase
        if (on) db.execSQL("INSERT OR REPLACE INTO msg_state(msg_kind, msg_id, flags) VALUES(1, $id, 2)") else db.execSQL("DELETE FROM msg_state WHERE msg_kind=1 AND msg_id=$id")
        SendCoordinator.changed()
    }

    fun downloading(ctx: Context, id: Long): Boolean =
        MmsDb.get(ctx).readableDatabase.rawQuery("SELECT flags FROM msg_state WHERE msg_kind=1 AND msg_id=$id", null).use { it.moveToFirst() && (it.getInt(0) and 2) != 0 }

    /** m-notifyresp-ind so the MMSC stops holding the message. */
    fun notifyResponse(ctx: Context, tid: ByteArray?, sub: Int) {
        if (tid == null) return
        try {
            val r = NotifyRespInd(PduHeaders.CURRENT_MMS_VERSION, tid, PduHeaders.STATUS_RETRIEVED)
            val f = File(MmsFileProvider.dir(ctx), "ack_${System.nanoTime()}.dat")
            f.writeBytes(PduComposer(ctx, r).make() ?: return)
            val u = MmsFileProvider.uriOf(f)
            MmsFileProvider.grant(ctx, u, false)
            smsMgr(ctx, sub).sendMultimediaMessage(ctx, u, null, Bundle(), null)
        } catch (e: Exception) { Log.w(TAG, "notifyresp", e) }
    }

    /** WAP push of an m-notification-ind: store the placeholder row and download (S09) or just tell the user. */
    fun onPush(ctx: Context, data: ByteArray, subId: Int) {
        if (data.isEmpty() || data.size > MmsStore.MAX_PDU_IN) return
        val pdu = try { PduParser(data, true).parse() } catch (e: Exception) { null } ?: return
        if (pdu !is NotificationInd) return
        val from = pdu.from?.string.orEmpty().take(64)
        val loc = pdu.contentLocation?.let { String(it) } ?: return
        val thread = if (from.isNotEmpty()) Repo.threadIdFor(ctx, listOf(from)) else 0L
        val v = ContentValues().apply {
            put("thread_id", thread); put("date", System.currentTimeMillis() / 1000); put("msg_box", Telephony.Mms.MESSAGE_BOX_INBOX)
            put("read", 0); put("seen", 0); put("m_type", 130); put("ct_l", loc); put("exp", pdu.expiry); put("m_size", pdu.messageSize)
            put("tr_id", pdu.transactionId?.let { String(it) }); put("v", pdu.mmsVersion); put("ct_t", "application/vnd.wap.multipart.related")
            pdu.subject?.string?.let { put("sub", it); put("sub_cs", 106) }
            if (subId >= 0) put("sub_id", subId)
        }
        val uri = ctx.contentResolver.insert(Telephony.Mms.Inbox.CONTENT_URI, v) ?: return
        val id = ContentUris.parseId(uri)
        ctx.contentResolver.insert(Uri.parse("content://mms/$id/addr"), ContentValues().apply {
            put("address", from.ifEmpty { "insert-address-token" }); put("type", 137); put("charset", 106); put("msg_id", id)
        })
        val blocked = from.isNotEmpty() && try { BlockedNumberContract.isBlocked(ctx, from) } catch (e: Exception) { false }
        if (!blocked && Prefs.bool(ctx, Prefs.AUTO_RETRIEVAL, true)) download(ctx, uri)
        Notifier.update(ctx)
        PopupCoordinator.onNewMessage(ctx, thread, from, ctx.getString(org.smartiscan.mms.R.string.mms_snippet))
    }
}

/** WAP_PUSH_DELIVER (spec-a 5.3, 11). */
class MmsWapPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.type != "application/vnd.wap.mms-message") return
        val data = intent.getByteArrayExtra("data") ?: return
        val sub = intent.getIntExtra("subscription", -1)
        async { MmsTransaction.onPush(context, data, sub) }
    }
}

/** Result of `sendMultimediaMessage`. */
class MmsSentReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val ok = resultCode == Activity.RESULT_OK
        val file = intent.getStringExtra("file")
        async {
            if (ok) {
                try { context.contentResolver.update(uri, ContentValues().apply { put("msg_box", Telephony.Mms.MESSAGE_BOX_SENT); put("m_type", 128) }, null, null) } catch (e: Exception) { }
                SendCoordinator.changed()
            } else MmsTransaction.fail(context, uri)
            file?.let { File(MmsFileProvider.dir(context), it).delete() }
        }
    }
    companion object { const val ACTION = "org.smartiscan.mms.action.MMS_SENT" }
}

/** Result of `downloadMultimediaMessage`: parse the file, store, acknowledge. */
class MmsDownloadedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val uri = intent.data ?: return
        val ok = resultCode == Activity.RESULT_OK
        val file = intent.getStringExtra("file")?.let { File(MmsFileProvider.dir(context), it) }
        async {
            var done = false
            if (ok && file != null && file.length() in 1..MmsStore.MAX_DOWNLOAD.toLong()) {
                val pdu = try { PduParser(file.readBytes(), true).parse() } catch (e: Exception) { null }
                if (pdu is RetrieveConf) {
                    var tid: ByteArray? = null; var sub = -1
                    context.contentResolver.query(uri, arrayOf("tr_id", "sub_id"), null, null, null)?.use { if (it.moveToFirst()) { tid = it.getString(0)?.toByteArray(); sub = it.getInt(1) } }
                    // the sender: from the PDU
                    pdu.from?.string?.let { f ->
                        val id = ContentUris.parseId(uri)
                        context.contentResolver.delete(Uri.parse("content://mms/$id/addr"), "type=137", null)
                        context.contentResolver.insert(Uri.parse("content://mms/$id/addr"), ContentValues().apply { put("address", f); put("type", 137); put("charset", 106); put("msg_id", id) })
                    }
                    done = MmsStore.persistRetrieved(context, uri, pdu)
                    if (done) MmsTransaction.notifyResponse(context, tid, sub)
                }
            }
            file?.delete()
            MmsTransaction.setDownloading(context, uri, false)
            if (done) Notifier.update(context) else Notifier.failed(context, null, mms = true, download = true)
        }
    }
    companion object { const val ACTION = "org.smartiscan.mms.action.MMS_DOWNLOADED" }
}
