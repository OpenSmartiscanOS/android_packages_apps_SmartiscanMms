package org.smartiscan.mms.transaction

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.provider.Telephony
import android.support.v7.mms.pdu.CharacterSets
import android.support.v7.mms.pdu.EncodedStringValue
import android.support.v7.mms.pdu.PduBody
import android.support.v7.mms.pdu.PduPart
import android.support.v7.mms.pdu.RetrieveConf
import android.support.v7.mms.pdu.SendReq
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** An attachment of the compose page / an outgoing MMS, copied into `cache/mms` (spec-a 5.1, 11). */
class Attachment(val file: File, val type: String, val name: String, val size: Long) {
    val isImage get() = type.startsWith("image/")
    val isVideo get() = type.startsWith("video/")
    val isVcard get() = type.equals("text/x-vcard", true)
}

/** `org.smartiscan.mms.files`: temporary PDU / attachment files for the MMS service, `cache/mms/` only. */
class MmsFileProvider : ContentProvider() {
    override fun onCreate() = true
    private fun file(uri: Uri): File {
        val n = uri.lastPathSegment ?: throw java.io.FileNotFoundException()
        if (n.contains('/') || n.contains("..") || n.isEmpty()) throw java.io.FileNotFoundException()
        return File(dir(context!!), n)
    }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = file(uri)
        val m = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(f, m)
    }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
        val f = file(uri)
        return android.database.MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf(f.name, f.length())) }
    }
    override fun getType(uri: Uri) = "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        const val AUTHORITY = "org.smartiscan.mms.files"
        fun dir(ctx: Context): File = File(ctx.cacheDir, "mms").also { it.mkdirs() }
        fun uriOf(f: File): Uri = Uri.parse("content://$AUTHORITY/mms/${f.name}")

        /** The telephony MMS service reads and writes these through a grant. */
        fun grant(ctx: Context, uri: Uri, write: Boolean) {
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            for (pkg in listOf("com.android.phone", "com.android.mms.service")) try { ctx.grantUriPermission(pkg, uri, flags) } catch (e: Exception) { }
        }

        fun clean(ctx: Context) {
            val old = System.currentTimeMillis() - 24 * 3600 * 1000L
            dir(ctx).listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        }
    }
}

/** MMS rows in the Telephony provider and PDU composition (spec-a 5). */
object MmsStore {
    private const val TAG = "SmtMmsStore"
    const val MAX_ATTACHMENTS = 10
    const val DEFAULT_MAX_SIZE = 300 * 1024
    const val MAX_PDU_IN = 300 * 1024
    const val MAX_DOWNLOAD = 8 * 1024 * 1024

    fun maxMessageSize(ctx: Context, subId: Int): Int = try {
        val sm = if (subId >= 0) ctx.getSystemService(android.telephony.SmsManager::class.java).createForSubscriptionId(subId)
                 else ctx.getSystemService(android.telephony.SmsManager::class.java)
        sm.carrierConfigValues.getInt(android.telephony.SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, DEFAULT_MAX_SIZE).takeIf { it > 0 } ?: DEFAULT_MAX_SIZE
    } catch (e: Exception) { DEFAULT_MAX_SIZE }

    /** Copies [uri] to the cache; images are scaled down until the file is below [limit] bytes. */
    fun prepare(ctx: Context, uri: Uri, type0: String?, limit: Int): Attachment? {
        var name = "attachment"
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0)?.let { n -> name = n } }
        } catch (e: Exception) { name = uri.lastPathSegment ?: name }
        val type = (type0 ?: ctx.contentResolver.getType(uri) ?: "application/octet-stream").lowercase()
        val ext = name.substringAfterLast('.', "").take(8).filter { it.isLetterOrDigit() }.ifEmpty { type.substringAfter('/').take(4).filter { it.isLetterOrDigit() } }
        val out = File(MmsFileProvider.dir(ctx), "att_${System.nanoTime()}.$ext")
        try {
            if (type.startsWith("image/") && type != "image/gif") {
                val bmp = decodeScaled(ctx, uri, 1280) ?: return null
                var q = 90
                var bytes: ByteArray
                var b = bmp
                while (true) {
                    val bo = ByteArrayOutputStream()
                    b.compress(Bitmap.CompressFormat.JPEG, q, bo)
                    bytes = bo.toByteArray()
                    if (bytes.size <= limit - 8 * 1024 || (q <= 40 && b.width < 200)) break
                    if (q > 45) q -= 15 else b = Bitmap.createScaledBitmap(b, b.width * 3 / 4, b.height * 3 / 4, true)
                }
                out.writeBytes(bytes)
                return Attachment(out, "image/jpeg", name.substringBeforeLast('.') + ".jpg", out.length())
            }
            ctx.contentResolver.openInputStream(uri)?.use { i -> FileOutputStream(out).use { o -> i.copyTo(o) } } ?: return null
            return Attachment(out, type, name, out.length())
        } catch (e: Exception) {
            Log.w(TAG, "prepare", e); out.delete(); return null
        }
    }

    private fun decodeScaled(ctx: Context, uri: Uri, maxSide: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        if (o.outWidth <= 0) return null
        var s = 1
        while (o.outWidth / s > maxSide * 2 || o.outHeight / s > maxSide * 2) s *= 2
        val b = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: return null
        val big = maxOf(b.width, b.height)
        return if (big > maxSide) Bitmap.createScaledBitmap(b, b.width * maxSide / big, b.height * maxSide / big, true) else b
    }

    private fun smil(parts: List<Triple<String, String, String>>): String {
        // (kind, src, regionless) one slide with every part, the A11 / AOSP layout
        val sb = StringBuilder("<smil><head><layout><root-layout width=\"320px\" height=\"480px\"/>" +
            "<region id=\"Image\" left=\"0\" top=\"0\" width=\"320px\" height=\"320px\" fit=\"meet\"/>" +
            "<region id=\"Text\" left=\"0\" top=\"320\" width=\"320px\" height=\"160px\" fit=\"meet\"/></layout></head>" +
            "<body><par dur=\"5000ms\">")
        for ((kind, src, _) in parts) sb.append("<$kind src=\"$src\" region=\"${if (kind == "text") "Text" else "Image"}\"/>")
        return sb.append("</par></body></smil>").toString()
    }

    class Outgoing(val uri: Uri, val pduFile: File)

    /** Writes the OUTBOX row (with parts) and the m-send-req file; call off the main thread. */
    fun compose(ctx: Context, addresses: List<String>, subject: String?, text: String?, atts: List<Attachment>, subId: Int): Outgoing? {
        val thread = org.smartiscan.mms.data.Repo.threadIdFor(ctx, addresses)
        val now = System.currentTimeMillis()
        val cleanText = text?.takeIf { it.isNotEmpty() }?.take(20000)
        val body = PduBody()
        val smilParts = ArrayList<Triple<String, String, String>>()
        var size = 0L
        for ((i, a) in atts.withIndex()) {
            val p = PduPart()
            p.contentType = a.type.toByteArray()
            val nm = a.name.take(60).replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "att$i" }
            p.name = nm.toByteArray(); p.filename = nm.toByteArray(); p.contentLocation = nm.toByteArray()
            p.contentId = "<$nm>".toByteArray()
            p.data = a.file.readBytes()
            body.addPart(p)
            size += a.size
            smilParts += Triple(if (a.isImage) "img" else if (a.isVideo) "video" else if (a.type.startsWith("audio/")) "audio" else "ref", nm, "")
        }
        if (cleanText != null) {
            val p = PduPart()
            p.contentType = "text/plain".toByteArray(); p.charset = CharacterSets.UTF_8
            p.name = "text_0.txt".toByteArray(); p.contentLocation = "text_0.txt".toByteArray(); p.contentId = "<text_0>".toByteArray()
            p.data = cleanText.toByteArray(Charsets.UTF_8)
            body.addPart(p)
            size += p.data.size
            smilParts += Triple("text", "text_0.txt", "")
        }
        val smilXml = smil(smilParts)
        val sp = PduPart()
        sp.contentId = "<smil>".toByteArray(); sp.contentLocation = "smil.xml".toByteArray()
        sp.contentType = "application/smil".toByteArray(); sp.data = smilXml.toByteArray()
        body.addPart(0, sp)

        val req = SendReq()
        req.body = body
        for (a in addresses) req.addTo(EncodedStringValue(a))
        if (!subject.isNullOrEmpty()) req.subject = EncodedStringValue(subject)
        req.date = now / 1000
        req.messageClass = "personal".toByteArray()
        req.expiry = 7 * 24 * 3600L
        req.messageSize = size
        try {
            req.priority = android.support.v7.mms.pdu.PduHeaders.PRIORITY_NORMAL
            req.deliveryReport = if (org.smartiscan.mms.data.Prefs.bool(ctx, org.smartiscan.mms.data.Prefs.DELIVERY_REPORT, false)) android.support.v7.mms.pdu.PduHeaders.VALUE_YES else android.support.v7.mms.pdu.PduHeaders.VALUE_NO
            req.readReport = android.support.v7.mms.pdu.PduHeaders.VALUE_NO
        } catch (e: Exception) { Log.w(TAG, "headers", e) }
        val pdu = android.support.v7.mms.pdu.PduComposer(ctx, req).make() ?: return null
        val f = File(MmsFileProvider.dir(ctx), "send_${System.nanoTime()}.dat")
        f.writeBytes(pdu)

        // provider row
        val v = ContentValues().apply {
            put("thread_id", thread); put("date", now / 1000); put("date_sent", 0); put("msg_box", Telephony.Mms.MESSAGE_BOX_OUTBOX)
            put("read", 1); put("seen", 1); put("ct_t", "application/vnd.wap.multipart.related"); put("m_type", 128); put("v", 18)
            put("m_size", size); put("pri", 129); put("rr", 128); put("tr_id", String(req.transactionId)); put("exp", 604800)
            put("d_rpt", if (org.smartiscan.mms.data.Prefs.bool(ctx, org.smartiscan.mms.data.Prefs.DELIVERY_REPORT, false)) 128 else 129)
            if (!subject.isNullOrEmpty()) { put("sub", subject); put("sub_cs", 106) }
            if (subId >= 0) put("sub_id", subId)
        }
        val uri = ctx.contentResolver.insert(Telephony.Mms.CONTENT_URI, v) ?: return null
        val id = ContentUris.parseId(uri)
        fun addr(a: String, type: Int) = ctx.contentResolver.insert(Uri.parse("content://mms/$id/addr"), ContentValues().apply {
            put("address", a); put("type", type); put("charset", 106); put("msg_id", id)
        })
        addr("insert-address-token", 137)
        for (a in addresses) addr(a, 151)
        val partUri = Uri.parse("content://mms/$id/part")
        ctx.contentResolver.insert(partUri, ContentValues().apply {
            put("mid", id); put("ct", "application/smil"); put("cid", "<smil>"); put("cl", "smil.xml"); put("text", smilXml); put("seq", -1)
        })
        for (a in atts) {
            val nm = a.name.take(60).replace(Regex("[^A-Za-z0-9._-]"), "_")
            val pu = ctx.contentResolver.insert(partUri, ContentValues().apply {
                put("mid", id); put("ct", a.type); put("name", nm); put("cid", "<$nm>"); put("cl", nm); put("fn", nm)
            }) ?: continue
            ctx.contentResolver.openOutputStream(pu)?.use { o -> a.file.inputStream().use { it.copyTo(o) } }
        }
        if (cleanText != null) ctx.contentResolver.insert(partUri, ContentValues().apply {
            put("mid", id); put("ct", "text/plain"); put("chset", 106); put("name", "text_0.txt"); put("cid", "<text_0>"); put("cl", "text_0.txt"); put("text", cleanText)
        })
        return Outgoing(uri, f)
    }

    /** Turns the downloaded m-retrieve-conf into the stored message (replaces the notification row). */
    fun persistRetrieved(ctx: Context, notifUri: Uri, conf: RetrieveConf): Boolean {
        val id = ContentUris.parseId(notifUri)
        val body = conf.body ?: return false
        val v = ContentValues().apply {
            put("m_type", 132); put("msg_box", Telephony.Mms.MESSAGE_BOX_INBOX); put("read", 0); put("seen", 0)
            put("ct_t", conf.contentType?.let { String(it) } ?: "application/vnd.wap.multipart.related")
            put("date", System.currentTimeMillis() / 1000); put("v", 18)
            conf.subject?.string?.let { put("sub", it); put("sub_cs", 106) }
            put("m_id", conf.messageId?.let { String(it) }); put("st", 0)
            putNull("ct_l")
        }
        var size = 0L
        val partUri = Uri.parse("content://mms/$id/part")
        for (i in 0 until body.partsNum) {
            val p = body.getPart(i)
            val ct = p.contentType?.let { String(it) } ?: continue
            val data = p.data ?: continue
            size += data.size
            val nm = (p.name ?: p.filename ?: p.contentLocation)?.let { String(it) }
            val pv = ContentValues().apply {
                put("mid", id); put("ct", ct); put("seq", i)
                nm?.let { put("name", it); put("cl", it) }
                p.contentId?.let { put("cid", String(it)) }
            }
            if (ct == "text/plain" || ct == "application/smil") {
                val cs = try { CharacterSets.getMimeName(p.charset) } catch (e: Exception) { "utf-8" }
                pv.put("text", String(data, try { charset(cs) } catch (e: Exception) { Charsets.UTF_8 }))
                if (ct == "text/plain") pv.put("chset", 106)
                ctx.contentResolver.insert(partUri, pv)
            } else {
                val pu = ctx.contentResolver.insert(partUri, pv) ?: continue
                ctx.contentResolver.openOutputStream(pu)?.use { it.write(data) }
            }
        }
        v.put("m_size", size)
        ctx.contentResolver.update(notifUri, v, null, null)
        return true
    }
}
