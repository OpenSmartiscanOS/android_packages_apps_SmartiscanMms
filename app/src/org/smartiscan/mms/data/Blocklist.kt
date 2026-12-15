package org.smartiscan.mms.data

import android.content.ContentValues
import android.content.Context
import android.provider.BlockedNumberContract

/** Blacklist through BlockedNumberContract (spec-a 2.5, 4.1); the intercept box link is spec B. */
object Blocklist {
    fun isBlocked(ctx: Context, number: String): Boolean = try { BlockedNumberContract.isBlocked(ctx, number) } catch (e: Exception) { false }

    fun add(ctx: Context, number: String): Boolean = try {
        ctx.contentResolver.insert(BlockedNumberContract.BlockedNumbers.CONTENT_URI, ContentValues().apply {
            put(BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER, number)
        }) != null
    } catch (e: Exception) { false }

    fun remove(ctx: Context, number: String): Boolean = try {
        ctx.contentResolver.delete(BlockedNumberContract.BlockedNumbers.CONTENT_URI,
            BlockedNumberContract.BlockedNumbers.COLUMN_ORIGINAL_NUMBER + "=?", arrayOf(number)) >= 0
    } catch (e: Exception) { false }
}
