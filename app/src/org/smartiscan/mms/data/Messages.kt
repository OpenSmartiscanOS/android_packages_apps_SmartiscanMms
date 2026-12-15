package org.smartiscan.mms.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.Telephony

/** One attachment of a received / sent MMS. */
class Part(val id: Long, val type: String, val name: String?, val text: String?) {
    val uri: Uri get() = ContentUris.withAppendedId(Uri.parse("content://mms/part"), id)
    val isImage get() = type.startsWith("image/")
    val isVideo get() = type.startsWith("video/")
    val isAudio get() = type.startsWith("audio/")
    val isVcard get() = type.equals("text/x-vcard", true) || type.equals("text/vcard", true)
    val isVcal get() = type.equals("text/x-vcalendar", true)
    val isText get() = type == "text/plain"
    val isSmil get() = type == "application/smil"
}

/** Kinds of bubbles (provider messages and private-store entries merged into one list). */
object Kind {
    const val SMS = 0
    const val MMS = 1
    const val WINDOW = 2      // inside the 4 s cancel window, not in the provider
    const val CANCELED = 3    // cancelled in the window
    const val SCHEDULED = 4   // timed message waiting for its time
    const val GROUP_ROW = 5   // unused
}

/** A row of the message list. */
class Msg(
    val kind: Int, val id: Long, val date: Long, val box: Int, val body: String?, val address: String?,
    val status: Int = -1, val error: Int = 0, val locked: Boolean = false, val read: Boolean = true,
    val parts: List<Part> = emptyList(), val subject: String? = null, val mmsType: Int = 0, val size: Long = 0,
    val expiry: Long = 0, val contentLocation: String? = null, val subId: Int = -1,
    val windowId: Long = 0, val fireAt: Long = 0, val editedAt: Long = 0, val groupId: Long = 0, val groupOk: Int = 0,
    val groupTotal: Int = 0, val groupFailed: Int = 0,
) {
    val isMms get() = kind == Kind.MMS
    val outgoing: Boolean get() = when (kind) {
        Kind.SMS -> box != Telephony.Sms.MESSAGE_TYPE_INBOX
        Kind.MMS -> box != Telephony.Mms.MESSAGE_BOX_INBOX
        else -> true
    }
    val failed: Boolean get() = when (kind) {
        Kind.SMS -> box == Telephony.Sms.MESSAGE_TYPE_FAILED
        Kind.MMS -> box == Telephony.Mms.MESSAGE_BOX_OUTBOX && error != 0 || box == 5
        else -> false
    }
    val sending: Boolean get() = when (kind) {
        Kind.SMS -> box == Telephony.Sms.MESSAGE_TYPE_OUTBOX || box == Telephony.Sms.MESSAGE_TYPE_QUEUED
        Kind.MMS -> box == Telephony.Mms.MESSAGE_BOX_OUTBOX && error == 0
        else -> false
    }
    val notDownloaded: Boolean get() = kind == Kind.MMS && mmsType == 130
    val slides: Int get() = parts.count { it.isImage || it.isVideo }
    val attachments get() = parts.filter { !it.isSmil && !it.isText }
    fun withGroup(id: Long, ok: Int, total: Int, failed: Int) = Msg(kind, this.id, date, box, body, address, status, error, locked, read, parts, subject,
        mmsType, size, expiry, contentLocation, subId, windowId, fireAt, editedAt, id, ok, total, failed)
    val text: String get() = if (kind == Kind.MMS) (parts.filter { it.isText }.joinToString("\n") { it.text.orEmpty() }.ifEmpty { subject.orEmpty() }) else body.orEmpty()
}

object Messages {
    private const val MAX_DISPLAY = 10000
    private val PROJ = arrayOf("_id", "ct_t", "body", "address", "date", "type", "msg_box", "status", "error_code",
        "locked", "read", "sub", "sub_cs", "m_type", "m_size", "exp", "ct_l", "sub_id", "transport_type")

    /** Messages of one conversation, provider part only (blocking). */
    fun load(ctx: Context, threadId: Long): List<Msg> {
        val out = ArrayList<Msg>()
        val mmsIds = ArrayList<Long>()
        ctx.contentResolver.query(Uri.parse("content://mms-sms/conversations/$threadId"), PROJ, null, null, null)?.use { c ->
            fun col(n: String) = c.getColumnIndex(n)
            val iId = col("_id"); val iCt = col("ct_t"); val iBody = col("body"); val iAddr = col("address")
            val iDate = col("normalized_date"); val iDateRaw = col("date"); val iType = col("type"); val iBox = col("msg_box")
            val iStatus = col("status"); val iErr = col("error_code"); val iLocked = col("locked"); val iRead = col("read")
            val iSub = col("sub"); val iMt = col("m_type"); val iSize = col("m_size"); val iExp = col("exp"); val iCl = col("ct_l")
            val iSubId = col("sub_id")
            while (c.moveToNext()) {
                val iTt = col("transport_type")
                val isMms = if (iTt >= 0) c.getString(iTt) == "mms" else iCt >= 0 && !c.isNull(iCt) && c.getString(iCt).isNotEmpty()
                val id = c.getLong(iId)
                var date = if (iDate >= 0) c.getLong(iDate) else c.getLong(iDateRaw)
                if (isMms && iDate < 0) date *= 1000
                
                if (isMms) {
                    mmsIds += id
                    out += Msg(Kind.MMS, id, date, if (iBox >= 0) c.getInt(iBox) else 1, null, null,
                        error = if (iErr >= 0) c.getInt(iErr) else 0, locked = iLocked >= 0 && c.getInt(iLocked) == 1,
                        read = iRead < 0 || c.getInt(iRead) == 1, subject = decodeSubject(c, iSub, col("sub_cs")),
                        mmsType = if (iMt >= 0) c.getInt(iMt) else 0, size = if (iSize >= 0) c.getLong(iSize) else 0,
                        expiry = if (iExp >= 0) c.getLong(iExp) else 0, contentLocation = if (iCl >= 0) c.getString(iCl) else null,
                        subId = if (iSubId >= 0) c.getInt(iSubId) else -1)
                } else {
                    out += Msg(Kind.SMS, id, date, if (iType >= 0) c.getInt(iType) else 1,
                        c.getString(iBody)?.take(MAX_DISPLAY), if (iAddr >= 0) c.getString(iAddr) else null,
                        status = if (iStatus >= 0) c.getInt(iStatus) else -1, error = if (iErr >= 0) c.getInt(iErr) else 0,
                        locked = iLocked >= 0 && c.getInt(iLocked) == 1, read = iRead < 0 || c.getInt(iRead) == 1,
                        subId = if (iSubId >= 0) c.getInt(iSubId) else -1)
                }
            }
        }
        if (mmsIds.isEmpty()) return out.sortedBy { it.date }
        // parts and sender of the MMS rows
        val parts = HashMap<Long, ArrayList<Part>>()
        val ids = mmsIds.joinToString(",")
        ctx.contentResolver.query(Uri.parse("content://mms/part"), arrayOf("_id", "mid", "ct", "name", "text", "cl"), "mid IN ($ids)", null, "_id ASC")?.use {
            while (it.moveToNext()) {
                val ct = it.getString(2) ?: continue
                parts.getOrPut(it.getLong(1)) { ArrayList() } += Part(it.getLong(0), ct, it.getString(3) ?: it.getString(5), it.getString(4)?.take(MAX_DISPLAY))
            }
        }
        val from = HashMap<Long, String>()
        ctx.contentResolver.query(Uri.parse("content://mms/addr"), arrayOf("msg_id", "address"), "msg_id IN ($ids) AND type=137", null, null)?.use {
            while (it.moveToNext()) from[it.getLong(0)] = it.getString(1) ?: ""
        }
        return out.sortedBy { it.date }.map { m ->
            if (!m.isMms) m else Msg(m.kind, m.id, m.date, m.box, null, from[m.id], error = m.error, locked = m.locked, read = m.read,
                parts = parts[m.id] ?: emptyList(), subject = m.subject, mmsType = m.mmsType, size = m.size, expiry = m.expiry,
                contentLocation = m.contentLocation, subId = m.subId)
        }
    }

    private fun decodeSubject(c: android.database.Cursor, iSub: Int, iCs: Int): String? {
        if (iSub < 0) return null
        val s = c.getString(iSub)?.takeIf { it.isNotEmpty() } ?: return null
        val cs = if (iCs >= 0) c.getInt(iCs) else 0
        if (cs == 0) return s
        return try { String(s.toByteArray(Charsets.ISO_8859_1), charset(if (cs == 106) "UTF-8" else "UTF-8")) } catch (e: Exception) { s }
    }

    fun deleteMessage(ctx: Context, m: Msg) {
        val u = if (m.kind == Kind.MMS) Telephony.Mms.CONTENT_URI else Telephony.Sms.CONTENT_URI
        try { ctx.contentResolver.delete(ContentUris.withAppendedId(u, m.id), null, null) } catch (e: Exception) { }
    }
}
