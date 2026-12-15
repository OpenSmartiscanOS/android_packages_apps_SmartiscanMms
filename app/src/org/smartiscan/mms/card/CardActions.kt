package org.smartiscan.mms.card

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import org.smartiscan.mms.R
import org.smartiscan.mms.parse.CardAction
import org.smartiscan.mms.parse.CodeClipboard
import org.smartiscan.mms.parse.ParseCache
import org.smartiscan.mms.parse.ParseResult
import org.smartiscan.mms.ui.Ui
import org.smartiscan.ui.app.MenuDialog

/**
 * Card actions (spec B 3.4): the library only returns data, the intents are made here. Nothing dials: the call
 * action opens the dialer with the number (ACTION_DIAL). No network is touched by the app itself.
 */
object CardActions {
    private val NUMBER = Regex("^[0-9+#*-]{3,20}$")

    /** What an action needs to know about its message. */
    class Env(val id: Long, val date: Long, val body: String, val parse: ParseResult)

    fun intentFor(a: CardAction): Intent? = try {
        when (a.id) {
            "call" -> a.args.optString("number").takeIf { NUMBER.matches(it) }?.let { Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", it, null)) }
            "sms" -> a.args.optString("number").takeIf { NUMBER.matches(it) }?.let { Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", it, null)) }
            "url" -> a.args.optString("url").takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }?.let { Intent(Intent.ACTION_VIEW, Uri.parse(it)) }
            "geo" -> a.args.optString("q").takeIf { it.isNotEmpty() }?.let { Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(it))) }
            "email" -> a.args.optString("to").takeIf { it.contains('@') }?.let { Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", it, null)) }
            "calendar" -> {
                val begin = a.args.optLong("begin", 0)
                if (begin <= 0) null else Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, a.args.optLong("end", begin + 2 * 3600_000L).takeIf { it > begin } ?: (begin + 2 * 3600_000L))
                    .putExtra(CalendarContract.Events.TITLE, a.args.optString("title"))
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, a.args.optString("loc"))
                    .putExtra(CalendarContract.Events.DESCRIPTION, a.args.optString("desc"))
            }
            else -> null
        }
    } catch (e: Exception) { null }

    /** copy needs nothing, the others need an app that handles the intent (no app: the button is disabled; calendar: hidden, D14). */
    fun enabled(ctx: Context, a: CardAction): Boolean {
        if (a.id == "copy") return a.args.optString("text").isNotEmpty()
        val i = intentFor(a) ?: return false
        return i.resolveActivity(ctx.packageManager) != null
    }

    /** Shown at all: the calendar action disappears without a calendar app. */
    fun visible(ctx: Context, a: CardAction): Boolean = a.id != "calendar" || enabled(ctx, a)

    /** Actions to show, in the order of the library, those without an app (except calendar) kept as disabled. */
    fun usable(ctx: Context, actions: List<CardAction>): List<CardAction> =
        actions.filter { it.id != "calendar" || enabled(ctx, it) }.filter { intentFor(it) != null || it.id == "copy" }

    private fun warnUrls(env: Env): Set<String> =
        env.parse.spans.filter { it.kind == "url" && it.warn && it.start >= 0 && it.end <= env.body.length && it.start < it.end }.map { env.body.substring(it.start, it.end) }.toSet()

    /** Runs an action; [copied] is called after a copy on the main thread. */
    fun run(act: Activity, env: Env, a: CardAction, copied: () -> Unit = {}) {
        when (a.id) {
            "copy" -> {
                val text = a.args.optString("text")
                if (text.isEmpty()) return
                CodeClipboard.copy(act, a.label, text)
                copied()
            }
            "url" -> {
                val url = a.args.optString("url")
                if (url in warnUrls(env) || env.parse.card?.warn != null) confirmRisk(act) { start(act, env, a) } else start(act, env, a)
            }
            else -> start(act, env, a)
        }
    }

    private fun start(act: Activity, env: Env, a: CardAction) {
        val i = intentFor(a) ?: return
        try {
            act.startActivity(i)
            if (a.id == "calendar" && env.id > 0) Thread { ParseCache.setCalendarAdded(act, env.id, env.date) }.start()
        } catch (e: Exception) { Ui.toast(act, R.string.no_app_for_action) }
    }

    /** "The content of this message may be risky, open anyway?" before a link flagged by the rules (spec B 3.4). */
    fun confirmRisk(act: Activity, go: () -> Unit) {
        val d = MenuDialog(act)
        d.titleView.text = act.getString(R.string.card_risk_confirm)
        d.setPositiveButton(act.getString(R.string.card_open_anyway)) { go() }
        d.show()
    }
}
