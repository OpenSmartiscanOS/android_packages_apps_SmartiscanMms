package org.smartiscan.mms.data

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings

/** Settings (spec-a 14): app keys in `mms_prefs`, the ones SystemUI reads in `Settings.Secure`. */
object Prefs {
    const val CANCEL_SEND = "smartiscan_mms_cancel_send"
    const val NOTIFICATION_ENABLED = "smartiscan_mms_notification_enabled"
    const val NOTIFICATION_DETAIL = "smartiscan_mms_notification_detail"
    const val NOTIFICATION_TOP = "smartiscan_mms_notification_top"
    const val POPUP_MODE = "smartiscan_mms_popup_mode"
    const val HIDE_SALARY = "smartiscan_mms_hide_salary"
    const val AUTO_RETRIEVAL = "smartiscan_mms_mms_auto_retrieval"
    const val DELIVERY_REPORT = "smartiscan_mms_delivery_report"
    const val SCHEDULED = "smartiscan_mms_scheduled_enabled"
    const val STORE_LOCATION = "smartiscan_mms_sms_store_location"
    const val TD_INTERCEPT = "smartiscan_mms_td_intercept"
    const val RECENT_EMOJI = "smartiscan_mms_recent_emoji"
    const val RATE_LOG = "smartiscan_mms_rate_log"

    fun sp(ctx: Context): SharedPreferences = ctx.applicationContext.getSharedPreferences("mms_prefs", Context.MODE_PRIVATE)

    fun bool(ctx: Context, key: String, def: Boolean) = sp(ctx).getBoolean(key, def)
    fun setBool(ctx: Context, key: String, v: Boolean) = sp(ctx).edit().putBoolean(key, v).apply()
    fun int(ctx: Context, key: String, def: Int) = sp(ctx).getInt(key, def)
    fun setInt(ctx: Context, key: String, v: Int) = sp(ctx).edit().putInt(key, v).apply()

    val cancelSend get() = { c: Context -> bool(c, CANCEL_SEND, true) }

    /** `Settings.Secure` int (SystemUI reads these); default when unset. */
    fun secureInt(ctx: Context, key: String, def: Int) = Settings.Secure.getInt(ctx.contentResolver, key, def)

    fun setSecureInt(ctx: Context, key: String, v: Int): Boolean = try {
        Settings.Secure.putInt(ctx.contentResolver, key, v)
    } catch (e: Exception) { false }

    /** 0 off, 1 on, 2 lock screen only. */
    fun popupMode(ctx: Context) = secureInt(ctx, POPUP_MODE, 1)
    fun scheduledEnabled(ctx: Context) = secureInt(ctx, SCHEDULED, 1) != 0
}
