package org.smartiscan.mms.parse

import org.json.JSONArray
import org.json.JSONObject

/** One action of a card; [args] is the `a` object of the JSON (spec 5.2.2). Only data, no intent. */
class CardAction(val id: String, val label: String, val args: JSONObject)

class CardInfo(
    val type: String,
    val sub: String,
    val conf: Int,
    val title: String?,
    /** Card fields (`f`): strings and numbers by key. */
    val fields: JSONObject,
    val warn: String?,
    val actions: List<CardAction>,
) {
    fun str(key: String): String? = fields.optString(key, "").ifEmpty { null }
}

/** Verification code; [start, end) are UTF-16 offsets into the body passed to the parser. */
class CodeInfo(
    val value: String,
    val label: String,
    val start: Int,
    val end: Int,
    val conf: Int,
    val purpose: String?,
    val validityMin: Int,
)

/** Salary amounts to hide: UTF-16 ranges [first, last) of the body. */
class SalaryInfo(val conf: Int, val spans: List<IntRange>)

class TdInfo(val cmd: String, val start: Int, val end: Int, val conf: Int, val blockOk: Boolean)

/** `k` is url, phone, tracking, code, td or salary. */
class SpanInfo(val kind: String, val type: String?, val start: Int, val end: Int, val warn: Boolean)

/** Thin wrapper over the result JSON of [SmsParse.nativeParse]; build it on a background thread. */
class ParseResult(val json: JSONObject) {
    val version: Int = json.optInt("v")
    val truncated: Boolean = json.optBoolean("trunc")
    val senderClass: String = json.optJSONObject("sender")?.optString("cls").orEmpty()
    val senderIsEnterprise: Boolean = json.optJSONObject("sender")?.optBoolean("ent") ?: false
    val signature: String? = json.optString("sig", "").ifEmpty { null }
    val error: String? = json.optString("err", "").ifEmpty { null }

    val card: CardInfo? = json.optJSONObject("card")?.let { c ->
        val acts = ArrayList<CardAction>()
        val arr = c.optJSONArray("act")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                acts.add(CardAction(a.optString("id"), a.optString("label"), a.optJSONObject("a") ?: JSONObject()))
            }
        }
        CardInfo(
            type = c.optString("type"),
            sub = c.optString("sub"),
            conf = c.optInt("conf"),
            title = c.optString("title", "").ifEmpty { null },
            fields = c.optJSONObject("f") ?: JSONObject(),
            warn = c.optString("warn", "").ifEmpty { null },
            actions = acts,
        )
    }

    val code: CodeInfo? = json.optJSONObject("code")?.let { c ->
        CodeInfo(
            value = c.optString("value"),
            label = c.optString("label"),
            start = c.optInt("s"),
            end = c.optInt("e"),
            conf = c.optInt("conf"),
            purpose = c.optString("purpose", "").ifEmpty { null },
            validityMin = c.optInt("validity_min", -1),
        )
    }

    val salary: SalaryInfo? = json.optJSONObject("salary")?.let { s ->
        val out = ArrayList<IntRange>()
        val arr: JSONArray? = s.optJSONArray("spans")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val p = arr.optJSONArray(i) ?: continue
                if (p.length() == 2) out.add(p.optInt(0) until p.optInt(1))
            }
        }
        SalaryInfo(s.optInt("conf"), out)
    }

    val td: TdInfo? = json.optJSONObject("td")?.let { t ->
        TdInfo(t.optString("cmd"), t.optInt("s"), t.optInt("e"), t.optInt("conf"), t.optBoolean("block_ok"))
    }

    val spans: List<SpanInfo> = run {
        val out = ArrayList<SpanInfo>()
        val arr = json.optJSONArray("spans")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                out.add(
                    SpanInfo(
                        s.optString("k"),
                        s.optString("t", "").ifEmpty { null },
                        s.optInt("s"),
                        s.optInt("e"),
                        s.optBoolean("warn"),
                    ),
                )
            }
        }
        out
    }
}
