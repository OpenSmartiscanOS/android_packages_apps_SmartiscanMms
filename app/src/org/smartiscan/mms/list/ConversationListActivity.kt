package org.smartiscan.mms.list

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.widget.ArrayAdapter
import android.widget.ListView
import org.smartiscan.mms.compose.ComposeActivity

/** A11 ConversationList. Stage 1 placeholder: one row per address. */
class ConversationListActivity : Activity() {
    override fun onResume() {
        super.onResume()
        val rows = LinkedHashMap<String, String>()
        contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY),
            null, null, Telephony.Sms.DEFAULT_SORT_ORDER)?.use { c ->
            while (c.moveToNext()) { val a = c.getString(0) ?: continue; if (a !in rows) rows[a] = c.getString(1) ?: "" }
        }
        val keys = rows.keys.toList()
        setContentView(ListView(this).apply {
            setPadding(0, 160, 0, 0)
            adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, keys.map { it + "  " + rows[it] })
            setOnItemClickListener { _, _, i, _ ->
                startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", keys[i], null), context, ComposeActivity::class.java))
            }
        })
    }
}
