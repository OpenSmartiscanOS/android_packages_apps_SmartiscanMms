package org.smartiscan.mms.intercept

import android.content.Context
import android.os.UserManager
import android.provider.BlockedNumberContract
import android.service.carrier.CarrierMessagingService
import android.service.carrier.MessagePdu
import android.telephony.SmsMessage
import android.util.Log
import org.smartiscan.mms.data.Flags
import org.smartiscan.mms.data.Names
import org.smartiscan.mms.parse.CardParser
import org.smartiscan.mms.parse.SmsParse
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Intercept box filter (spec B 8.1, 8.2; A11 SmartisanMessagingService plus the A11 telephony hooks). A16 asks
 * the one system app that holds CARRIER_FILTER_SMS and declares this service before it delivers a text message.
 * Blocked messages are stored in `intercept.db` and dropped; anything unexpected lets the message through.
 */
class SmartiscanMessagingService : CarrierMessagingService() {
    private val work = Executors.newSingleThreadExecutor()
    private val timer = ScheduledThreadPoolExecutor(1)

    override fun onReceiveTextSms(pdu: MessagePdu, format: String, destPort: Int, subId: Int, callback: CarrierMessagingService.ResultCallback<Int>) {
        val done = AtomicBoolean(false)
        fun finish(r: Int) { if (done.compareAndSet(false, true)) try { callback.onReceiveResult(r) } catch (e: Exception) { Log.w(TAG, "callback", e) } }
        // never hold a message longer than 1.5 s: let it through
        timer.schedule({ finish(RECEIVE_OPTIONS_DEFAULT) }, TIMEOUT_MS, TimeUnit.MILLISECONDS)
        work.execute {
            val r = try { InterceptDecider.decide(this, pdu.pdus, format, destPort, subId) } catch (e: Exception) { Log.w(TAG, "decide", e); RECEIVE_OPTIONS_DEFAULT }
            finish(r)
        }
    }

    override fun onCreate() {
        super.onCreate()
        work.execute { InterceptDecider.loadKeywords(this) }
    }

    companion object {
        private const val TAG = "SmtMmsFilter"
        const val TIMEOUT_MS = 1500L
    }
}

/** The decision of spec B 8.2. */
object InterceptDecider {
    private const val TAG = "SmtMmsFilter"

    fun loadKeywords(ctx: Context) {
        try { SmsParse.setKeywords(InterceptDb.get(ctx).keywords().toTypedArray()) } catch (e: Exception) { Log.w(TAG, "keywords", e) }
    }

    fun inContacts(ctx: Context, address: String): Boolean = try { Names.lookup(ctx, address).contactId != 0L } catch (e: Exception) { false }

    fun decide(ctx: Context, pdus: List<ByteArray>, format: String, destPort: Int, subId: Int): Int {
        val keep = CarrierMessagingService.RECEIVE_OPTIONS_DEFAULT
        val drop = CarrierMessagingService.RECEIVE_OPTIONS_DROP
        val box = Flags.interceptBox(ctx)
        val td = Flags.tdIntercept(ctx)
        val kw = Flags.keywordIntercept(ctx)
        val tdBlackAny = box || td || kw
        if (!tdBlackAny || destPort != -1) return keep
        val msgs = pdus.take(20).mapNotNull { try { SmsMessage.createFromPdu(it, format) } catch (e: Exception) { null } }
        if (msgs.isEmpty()) return keep
        if (msgs[0].messageClass == SmsMessage.MessageClass.CLASS_0) return keep
        val address = msgs[0].originatingAddress ?: return keep
        val body = msgs.joinToString("") { it.messageBody ?: "" }.replace('\u000c', '\n').take(4096)
        val now = System.currentTimeMillis()
        val db = InterceptDb.get(ctx)
        // a. blacklist, every sender, no exemption (the same list as the phone app)
        if (box && try { BlockedNumberContract.isBlocked(ctx, address) } catch (e: Exception) { false }) {
            db.store(address, body, now, msgs[0].timestampMillis, subId, msgs[0].serviceCenterAddress, InterceptDb.TYPE_BLACKLIST, null)
            return drop
        }
        // before the first unlock the contacts are not readable: only the blacklist above applies
        if (!ctx.getSystemService(UserManager::class.java).isUserUnlocked) return keep
        val key = InterceptDb.norm(address)
        // b. keywords (cheap test first, the contact lookup only when something matched)
        if (kw) {
            val hit = SmsParse.matchKeyword(body)
            if (hit != null && !db.whiteContains(key) && !inContacts(ctx, address)) {
                if (db.store(address, body, now, msgs[0].timestampMillis, subId, msgs[0].serviceCenterAddress, InterceptDb.TYPE_KEYWORD, hit) > 0) return drop
                return keep
            }
        }
        // c. unsubscribe messages
        val black = db.tdBlackContains(key)
        if (td || black) {
            val r = CardParser.parse(address, body, now, SmsParse.FLAG_FILTER)
            val t = r?.td
            if (t != null && t.conf >= 75 && (if (td && !black) t.blockOk else (r != null && r.card == null && r.code == null)) && !db.whiteContains(key) && !inContacts(ctx, address)) {
                if (db.store(address, body, now, msgs[0].timestampMillis, subId, msgs[0].serviceCenterAddress, InterceptDb.TYPE_TD, null) > 0) return drop
            }
        }
        return keep
    }
}
