package org.smartiscan.mms.data

import android.content.Context
import android.provider.Settings

/**
 * Switches of spec B (section 10), all in `Settings.Secure` so that they can be read before the first unlock
 * (the intercept service runs in direct boot) and by the settings app. Off = A16 native behaviour.
 */
object Flags {
    const val CARDS = "smartiscan_mms_cards"
    const val CODE = "smartiscan_mms_code"
    const val CODE_BROADCAST = "smartiscan_mms_code_broadcast"
    const val HIDE_SALARY = "smartiscan_mms_hide_salary"
    const val TD_INTERCEPT = "smartiscan_mms_td_intercept"
    const val KEYWORD_INTERCEPT = "smartiscan_mms_keyword_intercept"
    const val INTERCEPT_BOX = "smartiscan_mms_intercept_box"

    private fun get(ctx: Context, key: String, def: Int): Boolean = try {
        Settings.Secure.getInt(ctx.contentResolver, key, def) != 0
    } catch (e: Exception) { def != 0 }

    fun set(ctx: Context, key: String, on: Boolean): Boolean = try {
        Settings.Secure.putInt(ctx.contentResolver, key, if (on) 1 else 0)
    } catch (e: Exception) { false }

    fun cards(ctx: Context) = get(ctx, CARDS, 1)
    fun code(ctx: Context) = get(ctx, CODE, 1)
    fun codeBroadcast(ctx: Context) = get(ctx, CODE_BROADCAST, 1)
    fun hideSalary(ctx: Context) = get(ctx, HIDE_SALARY, 1)
    fun tdIntercept(ctx: Context) = get(ctx, TD_INTERCEPT, 0)
    fun keywordIntercept(ctx: Context) = get(ctx, KEYWORD_INTERCEPT, 0)
    fun interceptBox(ctx: Context) = get(ctx, INTERCEPT_BOX, 1)
}
