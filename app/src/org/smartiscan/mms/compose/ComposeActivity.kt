package org.smartiscan.mms.compose

import android.app.Activity
import android.os.Bundle
import android.provider.Telephony
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.smartiscan.mms.R
import org.smartiscan.mms.transaction.Sms

/** A11 ComposeMessageActivity. Stage 1 placeholder: recipient, history text, input, send. */
class ComposeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 160, 48, 48) }
        val to = EditText(this).apply { hint = getString(R.string.recipient); setText(intent.data?.schemeSpecificPart) }
        val history = TextView(this)
        val body = EditText(this).apply { hint = getString(R.string.type_message); setText(intent.getStringExtra("sms_body")) }
        col.addView(to); col.addView(history); col.addView(body)
        col.addView(Button(this).apply {
            setText(R.string.send)
            setOnClickListener { Sms.send(context, to.text.toString(), body.text.toString()); body.setText("") }
        })
        setContentView(col)
        to.text.toString().takeIf { it.isNotBlank() }?.let { a ->
            contentResolver.query(Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.TYPE, Telephony.Sms.BODY),
                Telephony.Sms.ADDRESS + "=?", arrayOf(a), Telephony.Sms.DATE)?.use { c ->
                val sb = StringBuilder()
                while (c.moveToNext()) sb.append(if (c.getInt(0) == Telephony.Sms.MESSAGE_TYPE_INBOX) "< " else "> ").append(c.getString(1)).append('\n')
                history.text = sb
            }
        }
    }
}
