package org.smartiscan.mms.spam

import android.content.ContentValues
import android.content.Context
import android.provider.BlockedNumberContract
import android.provider.Telephony
import org.smartiscan.mms.data.Repo
import org.smartiscan.mms.intercept.InterceptDb

/** Operations of the intercept box pages that touch the system (spec B 8.4, 8.5.3). Blocking calls, background only. */
object SpamActions {
    fun isBlocked(ctx: Context, address: String): Boolean = try { BlockedNumberContract.isBlocked(ctx, address) } catch (e: Exception) { false }

    /** "Stop intercepting this number" (spec B 8.5.3 1 and 2): lists, then the stored messages go back to the inbox. Returns how many came back. */
    fun unblockAndRestore(ctx: Context, address: String, key: String): Int {
        val db = InterceptDb.get(ctx)
        val msgs = db.messages(key)
        if (isBlocked(ctx, address)) try { BlockedNumberContract.unblock(ctx, address) } catch (e: Exception) { }
        if (msgs.any { it.type != InterceptDb.TYPE_BLACKLIST }) db.whiteAdd(address)
        db.tdBlackRemove(key)
        var n = 0
        val thread = Repo.threadIdFor(ctx, listOf(address))
        for (m in msgs) {
            if (m.isMms || m.body == null) { db.deleteMessage(m.id); continue }
            try {
                val uri = ctx.contentResolver.insert(Telephony.Sms.Inbox.CONTENT_URI, ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, m.address); put(Telephony.Sms.BODY, m.body); put(Telephony.Sms.DATE, m.date); put(Telephony.Sms.DATE_SENT, m.dateSent)
                    put(Telephony.Sms.READ, 0); put(Telephony.Sms.SEEN, 0); put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX)
                    put(Telephony.Sms.SUBSCRIPTION_ID, m.subId); put(Telephony.Sms.THREAD_ID, thread)
                })
                if (uri != null) { db.deleteMessage(m.id); n++ }
            } catch (e: Exception) { }
        }
        return n
    }
}
