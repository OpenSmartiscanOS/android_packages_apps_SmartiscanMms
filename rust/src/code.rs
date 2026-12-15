//! Verification-code scanner (spec 5.7). Hand-written, linear.

use crate::prep::Prep;
use crate::regexes;
use crate::sender::SenderInfo;
use crate::util::x;

regexes! {
    fn force_code_1;
    TRIG_CN = x(r"验证码|校验码|确认码|动态码|动态密码|安全码|授权码|认证码|识别码|激活码|登录码|随机码|短信码|验证号码|口令|(?:验证|校验|确认|登录|交易|支付)密码");
    TRIG_EN = x(r"(?i)(?:^|[^A-Za-z])(verification code|security code|auth(?:orization)? code|login code|one-time (?:password|code)|passcode|otp|code|pin)(?:[^A-Za-z]|$)");
    NOT_CODE = x(r"(?:无需|不需要?|不用|免于?)(?:再)?(?:输入|提供|使用)?(?:短信)?(?:验证|校验|动态|确认)?码");
    PURPOSE = x(r"登录|注册|支付|交易|转账|修改密码|重置密码|找回密码|绑定|解绑|身份验证|实名|提现|开户|授权");
    VALID = x(r"([0-9]{1,3})\s*分钟");
    VALID_W = x(r"(?i)有效|失效|分钟内|min");
    MONEY_RE = x(r"MONEY");
}

pub struct CodeRes {
    pub value: String,
    pub label: String,
    /// UTF-16 range in the original body.
    pub s: u32,
    pub e: u32,
    /// Byte range in the normalized text.
    pub b0: usize,
    pub b1: usize,
    pub conf: i32,
    pub purpose: Option<&'static str>,
    pub validity_min: Option<u32>,
}

struct Trig {
    cs: usize,
    ce: usize,
    label: String,
}

struct Tok {
    cs: usize,
    ce: usize,
    value: String,
}

const PRE_DENY: &[&str] = &[
    "金额", "消费", "支付", "转账", "尾号", "余额", "卡号", "电话", "热线", "客服", "订单", "单号", "编号", "序号",
    "QQ", "qq", "微信", "群", "账号", "¥", "￥", "RMB", "人民币",
];
const POST_DENY: &[&str] = &[
    "元", "块", "年", "月", "日", "号", "点", "时", "分", "秒", "%", "个", "位", "人", "次", "笔", "条", "天", "小时", "分钟",
];
const STATIC_DENY: &[&str] = &[
    "10086", "10010", "10000", "10099", "95588", "95533", "95555", "12306", "12345", "1008611", "110", "120", "119",
];

fn is_allowed_gap(c: char) -> bool {
    c.is_whitespace() || matches!(c, '是' | '为' | '即' | ':' | '：' | '“' | '"' | '\'' | '「' | '『' | '[' | '【' | '(' | '（')
}

fn tight_after(gap: &str) -> bool {
    let g = gap.trim_matches(is_allowed_gap);
    let lower = g.to_ascii_lowercase();
    let rest = lower
        .strip_prefix("is")
        .or_else(|| lower.strip_prefix("are"))
        .unwrap_or(&lower);
    rest.trim_matches(is_allowed_gap).is_empty()
}

fn tokens(chars: &[char]) -> Vec<Tok> {
    let n = chars.len();
    let mut out = Vec::new();
    let mut i = 0;
    while i < n {
        if !chars[i].is_ascii_alphanumeric() {
            i += 1;
            continue;
        }
        let st = i;
        while i < n && chars[i].is_ascii_alphanumeric() {
            i += 1;
        }
        let seg = &chars[st..i];
        let all_digits = seg.iter().all(|c| c.is_ascii_digit());
        // ddd-ddd
        if seg.len() == 3 && all_digits && chars.get(i) == Some(&'-') {
            if let Some(tail) = chars.get(i + 1..i + 4) {
                let next_alnum = chars.get(i + 4).is_some_and(|c| c.is_ascii_alphanumeric());
                if tail.iter().all(|c| c.is_ascii_digit()) && !next_alnum {
                    let mut v: String = seg.iter().collect();
                    v.extend(tail.iter());
                    out.push(Tok { cs: st, ce: i + 4, value: v });
                    i += 4;
                    continue;
                }
            }
        }
        let len = seg.len();
        let has_digit = seg.iter().any(|c| c.is_ascii_digit());
        let has_alpha = seg.iter().any(|c| c.is_ascii_alphabetic());
        let ok = (4..=8).contains(&len) && (all_digits || (has_digit && has_alpha));
        if ok {
            out.push(Tok { cs: st, ce: i, value: seg.iter().collect() });
        }
    }
    out
}

fn denied(chars: &[char], t: &Tok) -> bool {
    if STATIC_DENY.contains(&t.value.as_str()) {
        return true;
    }
    // Preceding context.
    let lo = t.cs.saturating_sub(6);
    let pre: String = chars.get(lo..t.cs).unwrap_or(&[]).iter().collect();
    let pre = pre.trim_end_matches(|c: char| c.is_whitespace() || matches!(c, ':' | '：' | '为' | '是'));
    if PRE_DENY.iter().any(|w| pre.ends_with(w)) {
        return true;
    }
    // Following context.
    let hi = (t.ce + 4).min(chars.len());
    let post: String = chars.get(t.ce..hi).unwrap_or(&[]).iter().collect();
    if POST_DENY.iter().any(|w| post.starts_with(w)) {
        return true;
    }
    if let Some(&c) = chars.get(t.ce) {
        if matches!(c, '*' | '@' | ':' | '/' | '.' | '-') && chars.get(t.ce + 1).is_some_and(|d| d.is_ascii_alphanumeric()) {
            return true;
        }
    }
    // 19xx / 20xx years.
    let v: Vec<char> = t.value.chars().collect();
    if v.len() == 4
        && v.iter().all(|c| c.is_ascii_digit())
        && (t.value.starts_with("19") || t.value.starts_with("20"))
        && matches!(chars.get(t.ce), Some('年' | '-' | '.' | '/'))
    {
        return true;
    }
    false
}

pub fn scan(p: &Prep, s: &SenderInfo, sig: Option<&str>) -> Option<CodeRes> {
    let norm = p.norm.as_str();
    if NOT_CODE.is_match(norm) {
        return None;
    }
    // Trigger words (first 3 by position).
    let mut trigs: Vec<Trig> = Vec::new();
    for m in TRIG_CN.find_iter(norm).take(3) {
        trigs.push(Trig { cs: p.char_of_byte(m.start()), ce: p.char_of_byte(m.end()), label: m.as_str().to_string() });
    }
    for c in TRIG_EN.captures_iter(norm).take(3) {
        if let Some(g) = c.get(1) {
            trigs.push(Trig { cs: p.char_of_byte(g.start()), ce: p.char_of_byte(g.end()), label: "验证码".to_string() });
        }
    }
    if trigs.is_empty() {
        return None;
    }
    trigs.sort_by_key(|t| t.cs);
    trigs.truncate(3);

    let chars: Vec<char> = norm.chars().collect();
    let toks: Vec<Tok> = tokens(&chars).into_iter().filter(|t| !denied(&chars, t)).collect();
    if toks.is_empty() {
        return None;
    }

    // (tight, distance, token index, trigger index)
    let mut cands: Vec<(bool, usize, usize, usize)> = Vec::new();
    for (ti, t) in trigs.iter().enumerate() {
        for (ki, k) in toks.iter().enumerate() {
            if k.cs >= t.ce {
                let dist = k.cs - t.ce;
                if dist > 40 {
                    continue;
                }
                let gap: String = chars.get(t.ce..k.cs).unwrap_or(&[]).iter().collect();
                if gap.chars().any(|c| matches!(c, '。' | '！' | '!' | '?' | '？' | '\n')) {
                    continue;
                }
                cands.push((tight_after(&gap), dist, ki, ti));
            } else if k.ce <= t.cs {
                let dist = t.cs - k.ce;
                if dist > 14 {
                    continue;
                }
                let gap: String = chars.get(k.ce..t.cs).unwrap_or(&[]).iter().collect();
                if gap.chars().any(|c| c.is_ascii_digit() || matches!(c, '。' | '！' | '!' | '?' | '？' | '\n')) {
                    continue;
                }
                let g = gap.trim_start();
                let tight = g.starts_with('是') || g.starts_with('为') || g.starts_with("即为") || g.to_ascii_lowercase().starts_with("is");
                cands.push((tight, dist + 20, ki, ti));
            }
        }
    }
    cands.sort_by_key(|&(tight, dist, _, _)| (!tight, dist));
    let &(tight, _, ki, ti) = cands.first()?;
    // Ambiguity: another tight candidate with a different value.
    if tight && cands.iter().any(|&(t2, _, k2, _)| t2 && toks.get(k2).map(|k| &k.value) != toks.get(ki).map(|k| &k.value)) {
        return None;
    }
    let tok = toks.get(ki)?;
    let trig = trigs.get(ti)?;

    // Confidence.
    let mut conf: i32 = 70;
    if tight {
        conf += 15;
    }
    if s.ent {
        conf += 5;
    }
    if VALID_W.is_match(norm) {
        conf += 5;
    }
    if sig.is_some() {
        conf += 5;
    }
    if s.cls == "person" {
        conf -= 10;
    }
    let lo = tok.cs.saturating_sub(20);
    let before: String = chars.get(lo..tok.cs).unwrap_or(&[]).iter().collect();
    if MONEY_RE.is_match(&before) {
        conf -= 15;
    }
    let conf = conf.clamp(0, 100);

    // Purpose within 30 chars around the trigger.
    let wlo = trig.cs.saturating_sub(30);
    let whi = (trig.ce + 30).min(chars.len());
    let window: String = chars.get(wlo..whi).unwrap_or(&[]).iter().collect();
    let purpose = PURPOSE.find(&window).map(|m| match m.as_str() {
        "登录" => "login",
        "注册" => "register",
        "支付" | "交易" => "pay",
        "转账" => "transfer",
        "修改密码" => "change_pw",
        "重置密码" | "找回密码" => "reset_pw",
        "绑定" => "bind",
        "解绑" => "unbind",
        "身份验证" | "实名" | "授权" => "auth",
        "提现" => "withdraw",
        "开户" => "open_account",
        _ => "auth",
    });
    // Validity in minutes near 有效/失效/内.
    let mut validity_min = None;
    for c in VALID.captures_iter(norm).take(8) {
        let (Some(all), Some(n)) = (c.get(0), c.get(1)) else { continue };
        let ctx = crate::util::char_window(norm, all.start(), 6, all.end(), 6);
        if ctx.contains("有效") || ctx.contains("内") || ctx.contains("失效") {
            validity_min = n.as_str().parse().ok();
            break;
        }
    }

    let (s16, e16) = p.u16_chars(tok.cs, tok.ce);
    Some(CodeRes {
        value: tok.value.chars().filter(|c| *c != '-').collect(),
        label: trig.label.chars().take(6).collect(),
        s: s16,
        e: e16,
        b0: p.byte_of_char(tok.cs),
        b1: p.byte_of_char(tok.ce),
        conf,
        purpose,
        validity_min,
    })
}
