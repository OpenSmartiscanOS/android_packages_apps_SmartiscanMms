package org.smartiscan.mms.parse

import org.json.JSONException
import org.json.JSONObject
import java.util.TimeZone

/** Calls the Rust recogniser and wraps the JSON. Background threads only. */
object CardParser {
    fun parse(
        sender: String,
        body: String,
        nowMs: Long = System.currentTimeMillis(),
        flags: Int = 0,
    ): ParseResult? {
        if (!SmsParse.loaded) return null
        val tz = TimeZone.getDefault().getOffset(nowMs) / 60000
        val json = try {
            SmsParse.nativeParse(
                SmsParse.limit(sender, SmsParse.MAX_SENDER_CHARS),
                SmsParse.limit(body, SmsParse.MAX_BODY_CHARS),
                nowMs,
                tz,
                flags,
            )
        } catch (e: Throwable) { return null }
        if (json.isEmpty()) return null
        return try {
            ParseResult(JSONObject(json))
        } catch (e: JSONException) {
            null
        }
    }
}
