package org.smartiscan.mms.intercept

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.smartiscan.mms.data.MmsDb

/**
 * `intercept.db` (spec B 8.3): blocked messages, the intercept blacklist, the "do not intercept" numbers and the
 * keyword library. Lives in device protected storage so that the filter service can use it before the first
 * unlock (13-D9). Every list has an upper limit (AGENTS 2.5).
 */
class InterceptDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx.createDeviceProtectedStorageContext(), "intercept.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE blocked_sms (_id INTEGER PRIMARY KEY AUTOINCREMENT, address TEXT NOT NULL, addr_key TEXT NOT NULL, body TEXT, date INTEGER NOT NULL, date_sent INTEGER, sub_id INTEGER DEFAULT -1, svc_center TEXT, type INTEGER NOT NULL, keyword TEXT, is_mms INTEGER DEFAULT 0, mms_ind BLOB, read INTEGER DEFAULT 0)")
        db.execSQL("CREATE INDEX blocked_by_addr ON blocked_sms(addr_key, date)")
        db.execSQL("CREATE TABLE td_black (addr_key TEXT PRIMARY KEY, added_at INTEGER, hits INTEGER DEFAULT 0)")
        db.execSQL("CREATE TABLE notfilter (addr_key TEXT PRIMARY KEY, added_at INTEGER)")
        db.execSQL("CREATE TABLE keyword (_id INTEGER PRIMARY KEY AUTOINCREMENT, kw TEXT NOT NULL UNIQUE COLLATE NOCASE, added_at INTEGER, hits INTEGER DEFAULT 0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    /** A blocked message. */
    class Blocked(val id: Long, val address: String, val key: String, val body: String?, val date: Long, val type: Int, val keyword: String?, val isMms: Boolean, val read: Boolean, val subId: Int, val dateSent: Long)

    /** One conversation of the intercept box: the newest message of a number. */
    class Group(val key: String, val address: String, val body: String?, val date: Long, val type: Int, val count: Int, val unread: Int, val isMms: Boolean)

    // ---- blocked messages ----

    /** Stores a blocked message; returns the row id or -1 (then the caller lets the message through). */
    fun store(address: String, body: String?, date: Long, dateSent: Long, subId: Int, svc: String?, type: Int, keyword: String?, mmsInd: ByteArray? = null): Long = try {
        val db = writableDatabase
        var id = -1L
        db.beginTransaction()
        try {
            id = db.insert("blocked_sms", null, ContentValues().apply {
                put("address", address.take(64)); put("addr_key", norm(address)); put("body", body?.take(MAX_BODY)); put("date", date); put("date_sent", dateSent)
                put("sub_id", subId); put("svc_center", svc?.take(32)); put("type", type); put("keyword", keyword?.take(MAX_KEYWORD))
                put("is_mms", if (mmsInd != null) 1 else 0)
                if (mmsInd != null && mmsInd.size <= 64 * 1024) put("mms_ind", mmsInd)
            })
            if (id > 0) {
                if (type == 1 && keyword != null) db.execSQL("UPDATE keyword SET hits=hits+1 WHERE kw=?", arrayOf<Any?>(keyword))
                if (type == 2) db.execSQL("UPDATE td_black SET hits=hits+1 WHERE addr_key=?", arrayOf<Any?>(norm(address)))
                // limits: 2000 rows, 90 days
                db.execSQL("DELETE FROM blocked_sms WHERE date < ?", arrayOf<Any?>(date - MAX_DAYS * 86400_000L))
                db.execSQL("DELETE FROM blocked_sms WHERE _id IN (SELECT _id FROM blocked_sms ORDER BY date DESC LIMIT -1 OFFSET $MAX_ROWS)")
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        id
    } catch (e: Exception) { -1L }

    fun blockedCount(): Int = scalar("SELECT COUNT(*) FROM blocked_sms")
    fun unreadCount(): Int = scalar("SELECT COUNT(*) FROM blocked_sms WHERE read=0")

    fun groups(): List<Group> {
        val out = ArrayList<Group>()
        try {
            readableDatabase.rawQuery("SELECT b.addr_key, b.address, b.body, b.date, b.type, b.is_mms, " +
                "(SELECT COUNT(*) FROM blocked_sms c WHERE c.addr_key=b.addr_key), (SELECT COUNT(*) FROM blocked_sms c WHERE c.addr_key=b.addr_key AND c.read=0) " +
                "FROM blocked_sms b WHERE b._id=(SELECT _id FROM blocked_sms d WHERE d.addr_key=b.addr_key ORDER BY d.date DESC, d._id DESC LIMIT 1) ORDER BY b.date DESC", null).use {
                while (it.moveToNext()) out += Group(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getInt(6), it.getInt(7), it.getInt(5) == 1)
            }
        } catch (e: Exception) { }
        return out
    }

    fun messages(key: String): List<Blocked> {
        val out = ArrayList<Blocked>()
        try {
            readableDatabase.rawQuery("SELECT _id, address, addr_key, body, date, type, keyword, is_mms, read, sub_id, date_sent FROM blocked_sms WHERE addr_key=? ORDER BY date, _id", arrayOf(key)).use {
                while (it.moveToNext()) out += Blocked(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getLong(4), it.getInt(5), it.getString(6), it.getInt(7) == 1, it.getInt(8) == 1, it.getInt(9), it.getLong(10))
            }
        } catch (e: Exception) { }
        return out
    }

    fun setRead(key: String, read: Boolean) { exec("UPDATE blocked_sms SET read=? WHERE addr_key=?", if (read) 1 else 0, key) }
    fun deleteGroup(key: String) { exec("DELETE FROM blocked_sms WHERE addr_key=?", key) }
    fun deleteMessage(id: Long) { exec("DELETE FROM blocked_sms WHERE _id=?", id) }

    // ---- intercept blacklist (A11 td_address) ----

    class Entry(val key: String, val hits: Int)

    fun tdBlackList(): List<Entry> = entries("SELECT addr_key, hits FROM td_black ORDER BY added_at DESC")
    fun tdBlackContains(key: String) = scalar("SELECT COUNT(*) FROM td_black WHERE addr_key=?", key) > 0
    fun tdBlackAdd(address: String): Boolean = addKey("td_black", norm(address))
    fun tdBlackRemove(key: String) { exec("DELETE FROM td_black WHERE addr_key=?", key) }

    // ---- numbers that are never intercepted (A11 notfilter) ----

    fun whiteList(): List<Entry> = entries("SELECT addr_key, 0 FROM notfilter ORDER BY added_at DESC")
    fun whiteContains(key: String) = scalar("SELECT COUNT(*) FROM notfilter WHERE addr_key=?", key) > 0
    fun whiteAdd(address: String): Boolean = addKey("notfilter", norm(address))
    fun whiteRemove(key: String) { exec("DELETE FROM notfilter WHERE addr_key=?", key) }

    // ---- keyword library ----

    fun keywords(): List<String> {
        val out = ArrayList<String>()
        try { readableDatabase.rawQuery("SELECT kw FROM keyword ORDER BY _id", null).use { while (it.moveToNext()) out += it.getString(0) } } catch (e: Exception) { }
        return out
    }

    /** false when the library is full or the keyword is empty / a duplicate. */
    fun keywordAdd(kw: String): Boolean {
        val k = kw.trim().take(MAX_KEYWORD)
        if (k.isEmpty() || scalar("SELECT COUNT(*) FROM keyword") >= MAX_KEYWORDS) return false
        return try { writableDatabase.insertWithOnConflict("keyword", null, ContentValues().apply { put("kw", k); put("added_at", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_IGNORE) > 0 } catch (e: Exception) { false }
    }

    fun keywordRemove(kw: String) { exec("DELETE FROM keyword WHERE kw=?", kw) }

    // ---- helpers ----

    private fun addKey(table: String, key: String): Boolean {
        if (key.isEmpty() || scalar("SELECT COUNT(*) FROM $table") >= MAX_LIST) return false
        return try {
            writableDatabase.insertWithOnConflict(table, null, ContentValues().apply { put("addr_key", key); put("added_at", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE) > 0
        } catch (e: Exception) { false }
    }

    private fun entries(sql: String): List<Entry> {
        val out = ArrayList<Entry>()
        try { readableDatabase.rawQuery(sql, null).use { while (it.moveToNext()) out += Entry(it.getString(0), it.getInt(1)) } } catch (e: Exception) { }
        return out
    }

    private fun scalar(sql: String, vararg args: String): Int = try {
        readableDatabase.rawQuery(sql, args).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (e: Exception) { 0 }

    private fun exec(sql: String, vararg args: Any?) { try { writableDatabase.execSQL(sql, args) } catch (e: Exception) { } }

    companion object {
        const val MAX_ROWS = 2000
        const val MAX_DAYS = 90L
        const val MAX_BODY = 4096
        const val MAX_KEYWORD = 32
        const val MAX_KEYWORDS = 200
        const val MAX_LIST = 2000
        const val TYPE_BLACKLIST = 0
        const val TYPE_KEYWORD = 1
        const val TYPE_TD = 2

        @Volatile private var inst: InterceptDb? = null
        fun get(ctx: Context): InterceptDb = inst ?: synchronized(this) { inst ?: InterceptDb(ctx.applicationContext).also { inst = it } }

        /**
         * Key of a sender (spec B 8.2): spaces, `-` and brackets removed, the +86 / 0086 / 86 prefix of a mobile number
         * dropped, letters upper-cased. Black / white lists and the intercept box group by it.
         */
        fun norm(address: String): String {
            var a = address.filter { it != ' ' && it != '-' && it != '(' && it != ')' && it != '\u00a0' }.take(64)
            if (a.any { it.isLetter() }) return a.uppercase()
            for (p in listOf("+86", "0086", "86")) if (a.startsWith(p) && Regex("^1[3-9][0-9]{9}$").matches(a.removePrefix(p))) { a = a.removePrefix(p); break }
            return a
        }
    }
}
