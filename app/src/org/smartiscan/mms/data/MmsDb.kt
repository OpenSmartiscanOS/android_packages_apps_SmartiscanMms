package org.smartiscan.mms.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.smartiscan.contacts.common.ContactMatcher
import org.smartiscan.mms.R

/**
 * Private store (spec-a 10, `smartiscan_mms.db`): the columns A11 added to its provider live here, the messages
 * themselves stay in the A16 Telephony provider with standard `type` values only.
 */
class MmsDb private constructor(private val ctx: Context) : SQLiteOpenHelper(ctx, "smartiscan_mms.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE thread_flags (thread_key TEXT PRIMARY KEY, thread_id INTEGER, favorite INTEGER DEFAULT 0, manual_unread INTEGER DEFAULT 0, class_cs INTEGER DEFAULT 0, class_checked_at INTEGER, updated_at INTEGER)")
        db.execSQL("CREATE INDEX thread_flags_tid ON thread_flags(thread_id)")
        db.execSQL("CREATE TABLE conv_cache (thread_id INTEGER PRIMARY KEY, thread_key TEXT, display_name TEXT, snippet TEXT, date INTEGER, unread INTEGER, has_draft INTEGER, snapshot_at INTEGER)")
        db.execSQL("CREATE TABLE send_window (id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id INTEGER, addresses TEXT, body TEXT, sub_id INTEGER, created_at INTEGER, due_at INTEGER, state INTEGER)")
        db.execSQL("CREATE TABLE scheduled (id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id INTEGER, thread_key TEXT, addresses TEXT, body TEXT, sub_id INTEGER, fire_at INTEGER, created_at INTEGER, edited_at INTEGER, state INTEGER, sms_id INTEGER)")
        db.execSQL("CREATE TABLE group_send (group_id INTEGER PRIMARY KEY AUTOINCREMENT, thread_id INTEGER, body TEXT, created_at INTEGER, sub_id INTEGER, total INTEGER, ok INTEGER, failed INTEGER, sms_id INTEGER)")
        db.execSQL("CREATE TABLE group_member (group_id INTEGER, address TEXT, status INTEGER, error_code INTEGER, updated_at INTEGER, PRIMARY KEY(group_id, address))")
        db.execSQL("CREATE TABLE quick_reply (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, position INTEGER, is_preset INTEGER DEFAULT 0, created_at INTEGER)")
        db.execSQL("CREATE TABLE delivery_report (msg_kind INTEGER, msg_id INTEGER, address TEXT, status INTEGER, reported_at INTEGER, PRIMARY KEY(msg_kind, msg_id, address))")
        db.execSQL("CREATE TABLE msg_state (msg_kind INTEGER, msg_id INTEGER, flags INTEGER, PRIMARY KEY(msg_kind, msg_id))")
        createCardTables(db)
        // first install: the three preset quick replies (A11 reference order, CAP-08)
        val now = System.currentTimeMillis()
        listOf(R.string.quick_default_1, R.string.quick_default_2, R.string.quick_default_3).forEachIndexed { i, s ->
            db.insert("quick_reply", null, ContentValues().apply {
                put("text", ctx.getString(s)); put("position", i); put("is_preset", 1); put("created_at", now)
            })
        }
    }

    /** Spec B 5.2.3 `sms_parse` cache and 1.2 `card_state` (card / text mode, calendar added). */
    private fun createCardTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS sms_parse (msg_id INTEGER, date INTEGER, ver INTEGER, json TEXT, PRIMARY KEY(msg_id, date))")
        db.execSQL("CREATE TABLE IF NOT EXISTS card_state (msg_id INTEGER, date INTEGER, mode INTEGER DEFAULT 0, calendar_added INTEGER DEFAULT 0, PRIMARY KEY(msg_id, date))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createCardTables(db)
    }

    companion object {
        @Volatile private var inst: MmsDb? = null
        fun get(ctx: Context): MmsDb = inst ?: synchronized(this) {
            inst ?: MmsDb(ctx.applicationContext).also { inst = it }
        }

        /** Conversation key: normalised numbers (last 11 digits), sorted, joined by `|` (spec-a 10). */
        fun threadKey(addresses: Collection<String>): String =
            addresses.map { keyOf(it) }.filter { it.isNotEmpty() }.distinct().sorted().joinToString("|")

        fun keyOf(a: String): String {
            val d = ContactMatcher.digitsOf(a).removePrefix("+")
            return if (d.length > 11) d.takeLast(11) else d.ifEmpty { a.trim().lowercase() }
        }
    }
}
