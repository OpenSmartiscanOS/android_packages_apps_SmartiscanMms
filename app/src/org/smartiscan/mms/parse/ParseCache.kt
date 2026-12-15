package org.smartiscan.mms.parse

import android.content.ContentValues
import android.content.Context
import org.json.JSONObject
import org.smartiscan.mms.data.MmsDb
import java.util.concurrent.Executors

/**
 * Parse results by sms `_id` and date (spec B 5.2.3) and the per message card state (1.2). The JSON is the
 * output of the Rust library, so it holds nothing the body does not already hold. Reads are cheap; [parse]
 * calls the library and must not run on the main thread.
 */
object ParseCache {
    private val io = Executors.newSingleThreadExecutor()
    private val mem = object : android.util.LruCache<String, ParseResult>(256) {}

    private fun key(id: Long, date: Long) = "$id:$date"

    /** Cached result of the current rule version, or null. Hits the database, so not on the main thread. */
    fun get(ctx: Context, id: Long, date: Long): ParseResult? {
        mem.get(key(id, date))?.let { return it }
        try {
            MmsDb.get(ctx).readableDatabase.rawQuery("SELECT ver, json FROM sms_parse WHERE msg_id=? AND date=?", arrayOf(id.toString(), date.toString())).use {
                if (it.moveToFirst() && it.getInt(0) == SmsParse.version()) {
                    val r = ParseResult(JSONObject(it.getString(1)))
                    mem.put(key(id, date), r)
                    return r
                }
            }
        } catch (e: Exception) { }
        return null
    }

    /** Memory only, safe on the main thread. */
    fun peek(id: Long, date: Long): ParseResult? = mem.get(key(id, date))

    /** Parses, stores and returns; null when the library returned nothing. */
    fun parse(ctx: Context, id: Long, date: Long, sender: String, body: String): ParseResult? {
        val r = CardParser.parse(sender, body) ?: return null
        if (r.error != null) return null
        mem.put(key(id, date), r)
        if (id > 0) try {
            MmsDb.get(ctx).writableDatabase.replace("sms_parse", null, ContentValues().apply {
                put("msg_id", id); put("date", date); put("ver", r.version); put("json", r.json.toString())
            })
        } catch (e: Exception) { }
        return r
    }

    fun getOrParse(ctx: Context, id: Long, date: Long, sender: String, body: String): ParseResult? =
        get(ctx, id, date) ?: parse(ctx, id, date, sender, body)

    fun async(block: () -> Unit) = io.execute { try { block() } catch (e: Exception) { } }

    fun forget(ctx: Context, id: Long, date: Long) {
        mem.remove(key(id, date))
    }

    // ---- card state: mode 0 = default by conf, 1 = text, 2 = card ----

    fun mode(ctx: Context, id: Long, date: Long): Int = try {
        MmsDb.get(ctx).readableDatabase.rawQuery("SELECT mode FROM card_state WHERE msg_id=? AND date=?", arrayOf(id.toString(), date.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    } catch (e: Exception) { 0 }

    fun setMode(ctx: Context, id: Long, date: Long, mode: Int) {
        try {
            val db = MmsDb.get(ctx).writableDatabase
            db.execSQL("INSERT OR IGNORE INTO card_state(msg_id, date, mode) VALUES(?,?,0)", arrayOf<Any?>(id, date))
            db.execSQL("UPDATE card_state SET mode=? WHERE msg_id=? AND date=?", arrayOf<Any?>(mode, id, date))
        } catch (e: Exception) { }
    }

    fun calendarAdded(ctx: Context, id: Long, date: Long): Boolean = try {
        MmsDb.get(ctx).readableDatabase.rawQuery("SELECT calendar_added FROM card_state WHERE msg_id=? AND date=?", arrayOf(id.toString(), date.toString())).use { it.moveToFirst() && it.getInt(0) == 1 }
    } catch (e: Exception) { false }

    fun setCalendarAdded(ctx: Context, id: Long, date: Long) {
        try {
            val db = MmsDb.get(ctx).writableDatabase
            db.execSQL("INSERT OR IGNORE INTO card_state(msg_id, date, mode) VALUES(?,?,0)", arrayOf<Any?>(id, date))
            db.execSQL("UPDATE card_state SET calendar_added=1 WHERE msg_id=? AND date=?", arrayOf<Any?>(id, date))
        } catch (e: Exception) { }
    }
}
