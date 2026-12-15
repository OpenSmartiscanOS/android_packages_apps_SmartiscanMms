package org.smartiscan.mms.parse

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.PersistableBundle
import android.provider.Telephony
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan
import org.smartiscan.mms.data.Flags
import org.smartiscan.mms.transaction.async

/**
 * The one text of a new message for the notification, the heads-up, the ticker and the pop-up (spec B 7, 6.2):
 * the verification code in bold, salary amounts replaced by `***` when S08 is on. The in-app bubbles never use it.
 */
object NotificationText {
    const val MAX_CHARS = 500
    const val MIN_SALARY_CONF = 70
    const val MIN_CODE_CONF = 70
    const val SALARY_TIP = "\n* 已为你隐藏工资金额，打开短信查看详情"

    class Built(val text: CharSequence, val salaryHidden: Boolean)

    fun build(ctx: Context, body: String, parse: ParseResult?): Built {
        val sb = SpannableStringBuilder(body)
        val code = parse?.code
        if (code != null && Flags.code(ctx) && code.conf >= MIN_CODE_CONF && code.start >= 0 && code.end <= body.length && code.start < code.end) {
            sb.setSpan(StyleSpan(Typeface.BOLD), code.start, code.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        var hidden = false
        val sal = parse?.salary
        if (sal != null && sal.conf >= MIN_SALARY_CONF && Flags.hideSalary(ctx)) {
            // merge overlapping ranges, skip the ones outside the text, replace from the end so offsets stay valid
            val ranges = sal.spans.filter { it.first >= 0 && it.last + 1 <= body.length && it.first <= it.last }.sortedBy { it.first }
            val merged = ArrayList<IntRange>()
            for (r in ranges) {
                val l = merged.lastOrNull()
                if (l != null && r.first <= l.last + 1) merged[merged.size - 1] = l.first..maxOf(l.last, r.last) else merged += r
            }
            for (r in merged.asReversed()) sb.replace(r.first, r.last + 1, "***")
            hidden = merged.isNotEmpty()
        }
        if (sb.length > MAX_CHARS) sb.delete(MAX_CHARS, sb.length)
        if (hidden) sb.append(SALARY_TIP)
        return Built(sb, hidden)
    }

    /** Code to copy from the notification action, or null (switch off / low confidence). */
    fun copyableCode(ctx: Context, parse: ParseResult?): CodeInfo? {
        val c = parse?.code ?: return null
        return if (Flags.code(ctx) && c.conf >= MIN_CODE_CONF) c else null
    }
}

/** Puts a verification code on the clipboard, marked sensitive so that A16 hides the preview. */
object CodeClipboard {
    fun copy(ctx: Context, label: String, value: String) {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText(label, value)
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
    }
}

/**
 * "Copy code" action of the notification (spec B 6.2). The pending intent carries only the message id and date;
 * the code is read again from the cache or by parsing the stored message.
 */
class CopyCodeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(EXTRA_ID, 0)
        val date = intent.getLongExtra(EXTRA_DATE, 0)
        if (id <= 0) return
        async {
            var r = ParseCache.get(context, id, date)
            if (r == null) try {
                context.contentResolver.query(android.content.ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, id), arrayOf("address", "body"), null, null, null)?.use {
                    if (it.moveToFirst()) r = ParseCache.parse(context, id, date, it.getString(0).orEmpty(), it.getString(1).orEmpty())
                }
            } catch (e: Exception) { }
            val c = NotificationText.copyableCode(context, r) ?: return@async
            CodeClipboard.copy(context, c.label, c.value)
        }
    }

    companion object {
        const val ACTION = "org.smartiscan.mms.action.COPY_CODE"
        const val EXTRA_ID = "msg_id"
        const val EXTRA_DATE = "date"
    }
}

/** Broadcast for the input method (spec B 6.5); nobody holds the permission yet. */
object CodeBroadcast {
    const val ACTION = "org.smartiscan.action.NEW_VERIFICATION_CODE_SMS_RECEIVED"
    const val PERMISSION = "org.smartiscan.permission.RECEIVE_SMS_CODE"
    const val EXTRA_ADDRESS = "org.smartiscan.extra.ADDRESS"
    const val EXTRA_CODE_LABEL = "org.smartiscan.extra.CODE_LABEL"
    const val EXTRA_CODE = "org.smartiscan.extra.CODE"

    fun send(ctx: Context, address: String, parse: ParseResult?) {
        val c = parse?.code ?: return
        if (!Flags.code(ctx) || !Flags.codeBroadcast(ctx) || c.conf < 80) return
        ctx.sendBroadcast(Intent(ACTION).putExtra(EXTRA_ADDRESS, address).putExtra(EXTRA_CODE_LABEL, c.label).putExtra(EXTRA_CODE, c.value), PERMISSION)
    }
}
