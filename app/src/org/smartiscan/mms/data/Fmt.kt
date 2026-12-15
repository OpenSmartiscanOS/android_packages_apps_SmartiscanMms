package org.smartiscan.mms.data

import android.content.Context
import android.text.format.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Time strings of the lists and bubbles (spec-a 2.2, 4.3). */
object Fmt {
    private fun fmt(ctx: Context, pattern: String, ms: Long): String =
        java.text.SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))

    fun clock(ctx: Context, ms: Long): String =
        if (DateFormat.is24HourFormat(ctx)) fmt(ctx, "HH:mm", ms)
        else fmt(ctx, DateFormat.getBestDateTimePattern(Locale.getDefault(), "ahm").replace('K', 'h').replace("hh", "h"), ms)

    private fun sameDay(a: Long, b: Long): Boolean {
        val x = Calendar.getInstance().apply { timeInMillis = a }; val y = Calendar.getInstance().apply { timeInMillis = b }
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) && x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR)
    }

    private fun sameYear(a: Long, b: Long) = Calendar.getInstance().apply { timeInMillis = a }.get(Calendar.YEAR) == Calendar.getInstance().apply { timeInMillis = b }.get(Calendar.YEAR)

    /** List row: today "上午11:32", otherwise "12月4日", other year "2025年12月4日". */
    fun listDate(ctx: Context, ms: Long, now: Long = System.currentTimeMillis()): String = when {
        sameDay(ms, now) -> clock(ctx, ms)
        sameYear(ms, now) -> fmt(ctx, DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMd"), ms)
        else -> fmt(ctx, DateFormat.getBestDateTimePattern(Locale.getDefault(), "yMMMd"), ms)
    }

    /** Bubble stamp: "12月15日 上午11:15" (every message has one, CAP-12/17). */
    fun stamp(ctx: Context, ms: Long, now: Long = System.currentTimeMillis()): String {
        val day = if (sameYear(ms, now)) fmt(ctx, DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMd"), ms)
                  else fmt(ctx, DateFormat.getBestDateTimePattern(Locale.getDefault(), "yMMMd"), ms)
        return day + " " + clock(ctx, ms)
    }
}
