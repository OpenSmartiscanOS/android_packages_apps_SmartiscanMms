package org.smartiscan.mms.parse

/**
 * JNI entry points of libsmartiscan_smsparse_jni (Rust, crate smartiscan_smsparse). Spec:
 * docs/rebuild/mms-p23-spec-b-cards.md 5.2. All functions are thread safe and must not be called on the main
 * thread. Native code never throws; failures return "" / null / 0.
 */
object SmsParse {
    /** Longest body handed to the library, in UTF-16 units (Rust truncates again at 4096 bytes). */
    const val MAX_BODY_CHARS = 4096
    const val MAX_SENDER_CHARS = 64

    /** Notification path: only `code` and `salary` are computed. */
    const val FLAG_NOTIFY = 1

    /** Filter service path: only `td`, `code` and `card.type`. */
    const val FLAG_FILTER = 2

    /** False when the library could not be loaded: every caller then behaves as "nothing recognised" (no crash). */
    @JvmField
    val loaded: Boolean = try {
        System.loadLibrary("smartiscan_smsparse_jni"); true
    } catch (e: Throwable) {
        android.util.Log.w("SmtMms", "smartiscan_smsparse_jni not loaded: " + e.message); false
    }

    /** [nativeVersion] or 0 without the library. */
    fun version(): Int = if (loaded) try { nativeVersion() } catch (e: Throwable) { 0 } else 0

    fun matchKeyword(body: String): String? = if (loaded) try { nativeMatchKeyword(limit(body, MAX_BODY_CHARS)) } catch (e: Throwable) { null } else null

    fun setKeywords(list: Array<String>): Int = if (loaded) try { nativeSetKeywords(list) } catch (e: Throwable) { 0 } else 0

    /** Returns the result JSON, or "" on error (treat as "nothing recognised"). */
    @JvmStatic
    external fun nativeParse(sender: String, body: String, nowMs: Long, tzOffsetMin: Int, flags: Int): String

    /** Replaces the keyword set (<= 200 keywords of <= 32 chars). Returns how many were kept. */
    @JvmStatic
    external fun nativeSetKeywords(keywords: Array<String>): Int

    /** First keyword found in [body] (case-insensitive), or null. */
    @JvmStatic
    external fun nativeMatchKeyword(body: String): String?

    /** PARSE_VERSION of the rules; cached results of another version are stale. */
    @JvmStatic
    external fun nativeVersion(): Int

    /**
     * Convenience wrapper: limits the input, calls [nativeParse] with flags 0 and the current time and
     * returns the JSON, or null when nothing came back.
     */
    fun parse(sender: String?, body: String): String? {
        val json = nativeParse(
            limit(sender.orEmpty(), MAX_SENDER_CHARS),
            limit(body, MAX_BODY_CHARS),
            System.currentTimeMillis(),
            java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000,
            0,
        )
        return json.ifEmpty { null }
    }

    /** Takes at most [max] UTF-16 units without splitting a surrogate pair. */
    internal fun limit(s: String, max: Int): String {
        if (s.length <= max) return s
        val end = if (Character.isHighSurrogate(s[max - 1])) max - 1 else max
        return s.substring(0, end)
    }
}
