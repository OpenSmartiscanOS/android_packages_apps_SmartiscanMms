package org.smartiscan.mms.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.util.LruCache
import org.json.JSONArray
import org.smartiscan.contacts.common.ContactMatcher
import java.util.Locale

/** Contact name and photo of a number (A11 ContactCache). */
class PersonInfo(val name: String?, val photoUri: String?, val contactId: Long)

object Names {
    private val cache = LruCache<String, PersonInfo>(512)
    private val none = PersonInfo(null, null, 0)

    fun invalidate() = cache.evictAll()

    /** Blocking lookup (content provider); call off the main thread. */
    fun lookup(ctx: Context, number: String): PersonInfo {
        val key = MmsDb.keyOf(number)
        cache.get(key)?.let { return it }
        var info = none
        if (number.length in 1..64 && number.any { it.isDigit() }) try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            ctx.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME,
                ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI, ContactsContract.PhoneLookup.CONTACT_ID), null, null, null)?.use {
                if (it.moveToFirst()) info = PersonInfo(it.getString(0), it.getString(1), it.getLong(2))
            }
        } catch (e: Exception) { /* no contacts permission or provider gone: show the number */ }
        cache.put(key, info)
        return info
    }

    fun displayName(ctx: Context, number: String): String = lookup(ctx, number).name ?: formatNumber(number)

    fun formatNumber(number: String): String {
        if (number.any { it.isLetter() }) return number
        return PhoneNumberUtils.formatNumber(number, Locale.getDefault().country.ifEmpty { "CN" }) ?: number
    }
}

/** Canonical addresses (recipient id -> number), cached. */
object Canon {
    private val map = HashMap<Long, String>()

    @Synchronized fun resolve(ctx: Context, ids: String?): List<String> {
        if (ids.isNullOrBlank()) return emptyList()
        val wanted = ids.trim().split(' ').mapNotNull { it.toLongOrNull() }
        if (wanted.any { it !in map }) reload(ctx)
        return wanted.mapNotNull { map[it] }
    }

    private fun reload(ctx: Context) {
        ctx.contentResolver.query(Uri.parse("content://mms-sms/canonical-addresses"), null, null, null, null)?.use {
            val i = it.getColumnIndex("_id"); val a = it.getColumnIndex("address")
            while (it.moveToNext()) map[it.getLong(i)] = it.getString(a) ?: ""
        }
    }
}

/** One row of the conversation list (spec-a 2.2). */
class ConvRow(
    val threadId: Long, val addresses: List<String>, val name: String, val photoUri: String?, val snippet: String,
    val date: Long, val unread: Boolean, val favorite: Boolean, val draft: String?, val cls: Int, val key: String, val count: Int,
    val error: Boolean = false,
) {
    val weight: Int get() = if (favorite) 2 else if (draft != null) 1 else 0
}

object Repo {
    private val SIMPLE = Uri.parse("content://mms-sms/conversations?simple=true")

    /** Classification (spec-a 2.3): not a mobile number and short / service prefix / letters -> notification (1). */
    fun classify(addresses: List<String>): Int {
        if (addresses.size != 1) return 0
        val a = addresses[0].trim()
        if (a.any { it.isLetter() }) return 1
        val d = a.filter { it.isDigit() }
        val isMobile = Regex("^(\\+?86)?1[3-9]\\d{9}$").matches(a.replace(" ", "").replace("-", ""))
        if (isMobile) return 0
        if (d.length <= 8) return 1
        if (d.startsWith("106") || d.startsWith("95") || d.startsWith("400") || d.startsWith("10086") || d.startsWith("1255")) return 1
        return 0
    }

    /** All conversations with private flags merged; sorted by weight then date (spec-a 2.3). */
    fun loadConversations(ctx: Context): List<ConvRow> {
        val db = MmsDb.get(ctx).writableDatabase
        val flags = HashMap<Long, Triple<Int, Int, String>>() // thread -> (favorite, manualUnread, key)
        db.rawQuery("SELECT thread_id, favorite, manual_unread, thread_key FROM thread_flags", null).use {
            while (it.moveToNext()) flags[it.getLong(0)] = Triple(it.getInt(1), it.getInt(2), it.getString(3))
        }
        val drafts = HashMap<Long, String>()
        try {
            ctx.contentResolver.query(Uri.parse("content://sms/draft"), arrayOf("thread_id", "body"), null, null, null)?.use {
                while (it.moveToNext()) it.getString(1)?.takeIf { b -> b.isNotEmpty() }?.let { b -> drafts[it.getLong(0)] = b }
            }
        } catch (e: Exception) { }
        val out = ArrayList<ConvRow>()
        val live = HashSet<Long>()
        ctx.contentResolver.query(SIMPLE, null, null, null, "date DESC")?.use { c: Cursor ->
            val iId = c.getColumnIndex("_id"); val iDate = c.getColumnIndex("date"); val iCount = c.getColumnIndex("message_count")
            val iRec = c.getColumnIndex("recipient_ids"); val iSnip = c.getColumnIndex("snippet"); val iRead = c.getColumnIndex("read")
            val iAtt = c.getColumnIndex("has_attachment"); val iErr = c.getColumnIndex("error")
            while (c.moveToNext()) {
                val tid = c.getLong(iId)
                val count = if (iCount >= 0) c.getInt(iCount) else 1
                val drf = drafts[tid]
                if (count <= 0 && drf == null) continue
                live += tid
                val addrs = Canon.resolve(ctx, c.getString(iRec))
                val infos = addrs.map { Names.lookup(ctx, it) }
                val name = if (addrs.isEmpty()) "" else addrs.indices.joinToString("、") { infos[it].name ?: Names.formatNumber(addrs[it]) }
                var snippet = (if (iSnip >= 0) c.getString(iSnip) else null).orEmpty()
                if (snippet.isEmpty() && iAtt >= 0 && c.getInt(iAtt) != 0) snippet = ctx.getString(org.smartiscan.mms.R.string.mms_snippet)
                val f = flags[tid]
                val key = MmsDb.threadKey(addrs)
                out += ConvRow(tid, addrs, name, infos.firstOrNull()?.photoUri, snippet, c.getLong(iDate),
                    (iRead >= 0 && c.getInt(iRead) == 0) || (f?.second == 1), f?.first == 1, drf, classify(addrs), key, count,
                    iErr >= 0 && c.getInt(iErr) != 0)
            }
        }
        // a conversation that vanished takes its favourite with it (spec-a 10)
        val gone = flags.keys.filter { it !in live }
        if (gone.isNotEmpty() && live.isNotEmpty() || (gone.isNotEmpty() && out.isEmpty())) {
            for (g in gone) db.delete("thread_flags", "thread_id=?", arrayOf(g.toString()))
        }
        out.sortWith(compareByDescending<ConvRow> { it.weight }.thenByDescending { it.date })
        return out
    }

    fun conversationOf(ctx: Context, threadId: Long): ConvRow? = loadConversations(ctx).firstOrNull { it.threadId == threadId }

    fun addressesOfThread(ctx: Context, threadId: Long): List<String> {
        ctx.contentResolver.query(SIMPLE, arrayOf("_id", "recipient_ids"), "_id=?", arrayOf(threadId.toString()), null)?.use {
            if (it.moveToFirst()) return Canon.resolve(ctx, it.getString(1))
        }
        return emptyList()
    }

    fun threadIdFor(ctx: Context, addresses: Collection<String>): Long =
        try { Telephony.Threads.getOrCreateThreadId(ctx, addresses.toSet()) } catch (e: Exception) { 0L }

    fun markRead(ctx: Context, threadId: Long) {
        val v = ContentValues().apply { put("read", 1); put("seen", 1) }
        try {
            ctx.contentResolver.update(Telephony.Sms.CONTENT_URI, v, "thread_id=? AND read=0", arrayOf(threadId.toString()))
            ctx.contentResolver.update(Telephony.Mms.CONTENT_URI, v, "thread_id=? AND read=0", arrayOf(threadId.toString()))
        } catch (e: Exception) { }
        MmsDb.get(ctx).writableDatabase.execSQL("UPDATE thread_flags SET manual_unread=0 WHERE thread_id=$threadId")
    }

    fun setManualUnread(ctx: Context, threadId: Long, addresses: List<String>, unread: Boolean) {
        val db = MmsDb.get(ctx).writableDatabase
        ensureFlags(ctx, threadId, addresses)
        db.execSQL("UPDATE thread_flags SET manual_unread=${if (unread) 1 else 0} WHERE thread_id=$threadId")
    }

    fun setFavorite(ctx: Context, threadId: Long, addresses: List<String>, fav: Boolean) {
        ensureFlags(ctx, threadId, addresses)
        MmsDb.get(ctx).writableDatabase.execSQL("UPDATE thread_flags SET favorite=${if (fav) 1 else 0}, updated_at=${System.currentTimeMillis()} WHERE thread_id=$threadId")
    }

    private fun ensureFlags(ctx: Context, threadId: Long, addresses: List<String>) {
        val db = MmsDb.get(ctx).writableDatabase
        db.execSQL("INSERT OR IGNORE INTO thread_flags(thread_key, thread_id, class_cs, updated_at) VALUES(?,?,?,?)",
            arrayOf(MmsDb.threadKey(addresses).ifEmpty { "t$threadId" }, threadId, classify(addresses), System.currentTimeMillis()))
        db.execSQL("UPDATE thread_flags SET thread_id=$threadId WHERE thread_key=?", arrayOf(MmsDb.threadKey(addresses).ifEmpty { "t$threadId" }))
    }

    fun deleteConversation(ctx: Context, threadId: Long) {
        try { ctx.contentResolver.delete(ContentUris.withAppendedId(Telephony.Threads.CONTENT_URI, threadId), null, null) } catch (e: Exception) { }
        val db = MmsDb.get(ctx).writableDatabase
        db.delete("thread_flags", "thread_id=?", arrayOf(threadId.toString()))
        db.delete("conv_cache", "thread_id=?", arrayOf(threadId.toString()))
        db.delete("send_window", "thread_id=?", arrayOf(threadId.toString()))
        db.delete("scheduled", "thread_id=? AND state=0", arrayOf(threadId.toString()))
        db.delete("group_send", "thread_id=?", arrayOf(threadId.toString()))
    }

    fun hasLocked(ctx: Context, threadId: Long): Boolean {
        for (u in listOf(Telephony.Sms.CONTENT_URI, Telephony.Mms.CONTENT_URI)) try {
            ctx.contentResolver.query(u, arrayOf("_id"), "thread_id=? AND locked=1", arrayOf(threadId.toString()), null)?.use { if (it.count > 0) return true }
        } catch (e: Exception) { }
        return false
    }

    fun toJson(list: List<String>): String = JSONArray(list).toString()
    fun fromJson(s: String?): List<String> = try {
        val a = JSONArray(s ?: "[]"); (0 until minOf(a.length(), 100)).map { a.getString(it) }
    } catch (e: Exception) { emptyList() }
}
