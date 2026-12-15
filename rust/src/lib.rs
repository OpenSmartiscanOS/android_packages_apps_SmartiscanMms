//! smartiscan_smsparse: SMS recognition for the Smartiscan messaging app (spec mms-p23-spec-b-cards 5).
//!
//! `parse` takes a sender and a body and returns JSON (cards, verification code, salary amount spans,
//! unsubscribe commands, link / phone / tracking spans). All patterns are linear-time (`regex` crate), the
//! verification code scanner is hand written, input is capped (see `prep`), and nothing here panics.

pub mod cards;
pub mod code;
pub mod keywords;
pub mod links;
pub mod prep;
pub mod sender;
pub mod td;
pub mod util;
pub mod when;

#[cfg(test)]
mod tests;

pub use keywords::{match_keyword, set_keywords};
pub use prep::{MAX_BODY_BYTES, MAX_SENDER_BYTES};

use serde_json::{json, Map, Value};
use std::panic::{catch_unwind, AssertUnwindSafe};

/// Bumped whenever the rules change; the app drops cached results of an older version.
pub const PARSE_VERSION: u32 = 1;
/// Largest JSON string returned.
pub const MAX_JSON_BYTES: usize = 16 * 1024;
const MAX_SPANS: usize = 64;

/// `flags` bit 0: notification path, only `code` and `salary`.
pub const FLAG_NOTIFY: u32 = 1;
/// `flags` bit 1: filter service path, only `td`, `code` and `card.type`.
pub const FLAG_FILTER: u32 = 2;

pub struct Input<'a> {
    pub sender: &'a str,
    pub body: &'a str,
    pub now_ms: i64,
    pub tz_offset_min: i32,
    pub flags: u32,
}

crate::regexes! {
    fn force_lib_1;
    SIG_HEAD = util::x(r"^\s*【([^】]{2,16})】");
    SIG_TAIL = util::x(r"【([^】]{2,16})】\s*$");
}

/// Compiles every static pattern. Returns false if any failed (used by the `all_regexes_compile` test).
pub fn all_regexes_compile() -> bool {
    force_lib_1();
    sender::force_sender_1();
    code::force_code_1();
    links::force_links_1();
    td::force_td_1();
    when::force_when_1();
    cards::force_cards_1();
    cards::force_cards_2();
    cards::force_cards_3();
    cards::force_cards_4();
    cards::force_cards_5();
    cards::force_cards_6();
    cards::force_cards_7();
    cards::force_cards_8();
    cards::force_cards_9();
    !util::FALLBACK_USED.load(std::sync::atomic::Ordering::Relaxed)
}

fn signature(norm: &str) -> Option<String> {
    let v = SIG_HEAD
        .captures(norm)
        .or_else(|| SIG_TAIL.captures(norm))
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().trim().to_string())?;
    if v.is_empty() {
        None
    } else {
        Some(v)
    }
}

/// Parses one message. Never panics: an internal failure returns `{"v":1,"err":"internal"}`.
pub fn parse(input: &Input) -> Value {
    catch_unwind(AssertUnwindSafe(|| parse_inner(input))).unwrap_or_else(|_| json!({"v": PARSE_VERSION, "err": "internal"}))
}

/// Parses and serializes (<= 16 KB). Returns "" only if serialization fails.
pub fn parse_to_string(input: &Input) -> String {
    let mut v = parse(input);
    let mut s = serde_json::to_string(&v).unwrap_or_default();
    if s.len() > MAX_JSON_BYTES {
        if let Some(o) = v.as_object_mut() {
            o.remove("spans");
        }
        s = serde_json::to_string(&v).unwrap_or_default();
    }
    if s.len() > MAX_JSON_BYTES {
        if let Some(c) = v.get_mut("card").and_then(|c| c.as_object_mut()) {
            c.remove("act");
            c.remove("f");
        }
        s = serde_json::to_string(&v).unwrap_or_default();
    }
    if s.len() > MAX_JSON_BYTES {
        s = format!("{{\"v\":{PARSE_VERSION},\"err\":\"too_big\"}}");
    }
    s
}

/// Same as `parse_to_string` for raw bytes; invalid UTF-8 is converted lossily.
pub fn parse_bytes(sender: &[u8], body: &[u8], now_ms: i64, tz_offset_min: i32, flags: u32) -> String {
    let sender = String::from_utf8_lossy(sender.get(..sender.len().min(MAX_SENDER_BYTES + 4)).unwrap_or(&[]));
    let cut = body.len().min(MAX_BODY_BYTES + 4);
    let long = body.len() > MAX_BODY_BYTES;
    let b = String::from_utf8_lossy(body.get(..cut).unwrap_or(&[]));
    let input = Input { sender: &sender, body: &b, now_ms, tz_offset_min, flags };
    let mut v = parse(&input);
    if long {
        if let Some(o) = v.as_object_mut() {
            o.insert("trunc".into(), json!(true));
        }
    }
    serde_json::to_string(&v).unwrap_or_default()
}

struct Sp {
    k: &'static str,
    t: Option<&'static str>,
    s: u32,
    e: u32,
    warn: Option<bool>,
    prio: u8,
}

fn parse_inner(input: &Input) -> Value {
    let p = prep::prep(input.sender, input.body);
    let s = sender::classify(&p.sender);
    let sig = signature(&p.norm);
    let flags = input.flags;
    let notify = flags & FLAG_NOTIFY != 0;
    let filter = flags & FLAG_FILTER != 0;

    let mut out = Map::new();
    out.insert("v".into(), json!(PARSE_VERSION));
    out.insert("trunc".into(), json!(p.trunc));
    out.insert("sender".into(), json!({"cls": s.cls, "ent": s.ent}));
    if let Some(sg) = &sig {
        out.insert("sig".into(), json!(util::clean(sg, 32)));
    }

    let code = code::scan(&p, &s, sig.as_deref());
    let links = if notify { links::Links::default() } else { links::scan(&p, code.as_ref()) };
    let ctx = cards::Ctx { p: &p, s: &s, sig: sig.clone(), now_ms: input.now_ms, tz: input.tz_offset_min, links: &links, code: code.as_ref() };
    let sal = cards::salary_scan(&ctx).filter(|r| r.conf >= 70);

    if let Some(c) = &code {
        let mut o = Map::new();
        o.insert("value".into(), json!(c.value));
        o.insert("label".into(), json!(c.label));
        o.insert("s".into(), json!(c.s));
        o.insert("e".into(), json!(c.e));
        o.insert("conf".into(), json!(c.conf));
        if let Some(pu) = c.purpose {
            o.insert("purpose".into(), json!(pu));
        }
        if let Some(v) = c.validity_min {
            o.insert("validity_min".into(), json!(v));
        }
        out.insert("code".into(), Value::Object(o));
    }
    if let Some(sr) = &sal {
        let spans: Vec<Value> = sr.spans.iter().map(|&(a, b)| json!([a, b])).collect();
        out.insert("salary".into(), json!({"conf": sr.conf, "spans": spans}));
    }
    if notify {
        return Value::Object(out);
    }

    // Card.
    let mut cands = cards::all(&ctx);
    let (pen_person, pen_intl, pen_trunc) = (15, 10, 5);
    for c in &mut cands {
        if s.cls == "person" && c.ty != "missed_call" {
            c.conf -= pen_person;
        } else if s.cls == "intl" {
            c.conf -= pen_intl;
        }
        if p.trunc {
            c.conf -= pen_trunc;
        }
        c.conf = c.conf.clamp(0, 100);
    }
    // First maximum wins; the list is already in tie-break priority order.
    let mut best: Option<cards::Cand> = None;
    for c in cands {
        if c.conf < c.min {
            continue;
        }
        if best.as_ref().is_none_or(|b| c.conf > b.conf) {
            best = Some(c);
        }
    }
    let has_card = best.is_some();

    // Unsubscribe.
    let td = td::scan(&p, &s);
    if let Some(t) = &td {
        let bank_like = cards::MONEY_R.is_match(&p.norm) && cards::TAIL.is_match(&p.norm);
        let block_ok = t.conf >= 75 && s.ent && !has_card && !code.as_ref().is_some_and(|c| c.conf >= 70) && !bank_like;
        out.insert("td".into(), json!({"cmd": t.cmd, "s": t.s, "e": t.e, "conf": t.conf, "block_ok": block_ok}));
    }

    if let Some(c) = best {
        let mut o = Map::new();
        o.insert("type".into(), json!(c.ty));
        o.insert("conf".into(), json!(c.conf));
        if !filter {
            o.insert("sub".into(), json!(c.sub));
            if let Some(t) = &c.title {
                o.insert("title".into(), json!(util::clean(t, 64)));
            }
            o.insert("f".into(), Value::Object(c.f));
            o.insert("warn".into(), c.warn.map(|w| json!(w)).unwrap_or(Value::Null));
            o.insert("act".into(), Value::Array(c.act));
        }
        out.insert("card".into(), Value::Object(o));
    }

    if filter {
        return Value::Object(out);
    }

    // Spans: salary > code > td > url > tracking > phone, no overlaps.
    let mut sps: Vec<Sp> = Vec::new();
    if let Some(sr) = &sal {
        for &(a, b) in &sr.spans {
            sps.push(Sp { k: "salary", t: None, s: a, e: b, warn: None, prio: 0 });
        }
    }
    if let Some(c) = &code {
        sps.push(Sp { k: "code", t: None, s: c.s, e: c.e, warn: None, prio: 1 });
    }
    if let Some(t) = &td {
        sps.push(Sp { k: "td", t: None, s: t.s, e: t.e, warn: None, prio: 2 });
    }
    for u in &links.urls {
        let (a, b) = p.u16_range(u.bs, u.be);
        sps.push(Sp { k: "url", t: None, s: a, e: b, warn: Some(u.warn), prio: 3 });
    }
    for &(bs, be) in &links.tracks {
        let (a, b) = p.u16_range(bs, be);
        sps.push(Sp { k: "tracking", t: None, s: a, e: b, warn: None, prio: 4 });
    }
    for q in &links.phones {
        let (a, b) = p.u16_range(q.bs, q.be);
        sps.push(Sp { k: "phone", t: Some(q.t), s: a, e: b, warn: None, prio: 5 });
    }
    sps.sort_by_key(|x| (x.prio, x.s));
    let mut kept: Vec<Sp> = Vec::new();
    for sp in sps {
        if sp.e <= sp.s || kept.iter().any(|k| sp.s < k.e && k.s < sp.e) {
            continue;
        }
        kept.push(sp);
    }
    kept.sort_by_key(|x| x.s);
    kept.truncate(MAX_SPANS);
    if !kept.is_empty() {
        let arr: Vec<Value> = kept
            .iter()
            .map(|k| {
                let mut o = Map::new();
                o.insert("k".into(), json!(k.k));
                if let Some(t) = k.t {
                    o.insert("t".into(), json!(t));
                }
                o.insert("s".into(), json!(k.s));
                o.insert("e".into(), json!(k.e));
                if let Some(w) = k.warn {
                    o.insert("warn".into(), json!(w));
                }
                Value::Object(o)
            })
            .collect();
        out.insert("spans".into(), Value::Array(arr));
    }
    Value::Object(out)
}
