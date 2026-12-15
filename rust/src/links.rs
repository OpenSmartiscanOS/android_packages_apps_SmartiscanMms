//! URLs, phone numbers, express tracking numbers (spec 5.9).

use crate::code::CodeRes;
use crate::prep::Prep;
use crate::regexes;
use crate::util::{all_bounded, x, MAX_MATCHES};
use regex::Regex;

regexes! {
    fn force_links_1;
    URL = x(r"(?i)(?:https?://|www\.)[A-Za-z0-9\-._~:/?#\[\]@!$&'()*+,;=%]+");
    MOBILE = x(r"(?:^|[^0-9])((?:\+?86[- ]?)?1[3-9][0-9]{9})(?:[^0-9]|$)");
    LANDLINE = x(r"(?:^|[^0-9])(0[0-9]{2,3}[- ]?[0-9]{7,8})(?:[^0-9]|$)");
    HOTLINE = x(r"(?:^|[^0-9])(95[0-9]{3,6}|400[- ]?[0-9]{3}[- ]?[0-9]{4}|800[- ]?[0-9]{3}[- ]?[0-9]{4}|1[0-2][0-9]{3,4}|10[0-9]{3,4})(?:[^0-9]|$)");
    RISK = x(r"冻结|异常|失效|逾期|退款|理赔|中奖|领取|解封|认证|核实|更新|过期|积分兑换|清零|违规|涉嫌");
    COMP = x(r"(?i)顺丰|中通|圆通|申通|韵达|极兔|百世|德邦|邮政|EMS|京东|菜鸟|丰巢|快递超人|妈妈驿站|兔喜|近邻宝|速递易|天天快递|宅急送|优速|安能|跨越|苏宁");
    EXPW = x(r"快递|包裹|取件|取货|运单|派送|派件|揽收|揽件|签收|驿站|快递柜|自提|物流");
    TRK_LAB = x(r"(?:运单号|快递单号|单号|运单|快递号)[:：\s为是]*([A-Za-z0-9]{8,24})");
    TRK_STD = x(r"(?:^|[^A-Za-z0-9])(SF[0-9]{12,13}|JD[A-Za-z0-9]{10,14}|YT[0-9]{13}|[A-Z]{2}[0-9]{9}[A-Z]{2})(?:[^A-Za-z0-9]|$)");
    TRK_NUM = x(r"(?:^|[^0-9])([0-9]{12,15})(?:[^0-9]|$)");
}

pub struct UrlInfo {
    pub bs: usize,
    pub be: usize,
    /// Text suitable for an ACTION_VIEW intent (`http://` added for `www.`), None when too long.
    pub url: Option<String>,
    pub suspicious: bool,
    pub warn: bool,
}

pub struct PhoneInfo {
    pub bs: usize,
    pub be: usize,
    pub t: &'static str,
    pub num: String,
}

#[derive(Default)]
pub struct Links {
    pub urls: Vec<UrlInfo>,
    pub phones: Vec<PhoneInfo>,
    /// Byte ranges of express tracking numbers.
    pub tracks: Vec<(usize, usize)>,
}

const SHORT_HOSTS: &[&str] = &[
    "t.cn", "url.cn", "dwz.cn", "dwz.mn", "suo.im", "0x.cm", "985.so", "mrw.so", "u.nu", "3.cn", "t.co", "bit.ly",
    "tinyurl.com", "is.gd", "rb.gy",
];
const BAD_TLDS: &[&str] = &[
    "top", "xyz", "icu", "cc", "vip", "club", "site", "online", "work", "buzz", "rest", "cyou", "cfd", "sbs", "click",
    "link", "ml", "tk", "ga", "cf", "gq",
];

fn is_ipv4(h: &str) -> bool {
    let parts: Vec<&str> = h.split('.').collect();
    parts.len() == 4 && parts.iter().all(|p| !p.is_empty() && p.len() <= 3 && p.chars().all(|c| c.is_ascii_digit()) && p.parse::<u16>().is_ok_and(|n| n <= 255))
}

fn suspicious(url: &str) -> bool {
    let lower = url.to_ascii_lowercase();
    let rest = lower
        .strip_prefix("https://")
        .or_else(|| lower.strip_prefix("http://"))
        .unwrap_or(&lower);
    let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let auth = rest.get(..end).unwrap_or("");
    if url.contains('@') {
        return true;
    }
    let hostport = auth.rsplit('@').next().unwrap_or(auth);
    let (host, port) = match hostport.split_once(':') {
        Some((h, p)) => (h, Some(p)),
        None => (hostport, None),
    };
    if let Some(p) = port {
        if !p.is_empty() && p != "80" && p != "443" {
            return true;
        }
    }
    if is_ipv4(host) || host.contains("xn--") {
        return true;
    }
    if SHORT_HOSTS.iter().any(|s| host == *s || host.ends_with(&format!(".{s}"))) {
        return true;
    }
    host.rsplit('.').next().is_some_and(|tld| BAD_TLDS.contains(&tld))
}

fn trim_url(s: &str) -> &str {
    s.trim_end_matches(['。', '，', ',', '.', ')', '）', '”', '"', '\''])
}

fn intersects(r: &[(usize, usize)], a: usize, b: usize) -> bool {
    r.iter().any(|&(s, e)| a < e && s < b)
}

pub fn scan(p: &Prep, code: Option<&CodeRes>) -> Links {
    let norm = p.norm.as_str();
    let mut l = Links::default();
    let risk = RISK.is_match(norm);
    for m in URL.find_iter(norm).take(MAX_MATCHES) {
        if l.urls.len() >= 8 {
            break;
        }
        let t = trim_url(m.as_str());
        if t.len() < 5 {
            continue;
        }
        let sus = suspicious(t);
        let url = if t.len() <= 512 {
            if t.to_ascii_lowercase().starts_with("www.") {
                Some(format!("http://{t}"))
            } else {
                Some(t.to_string())
            }
        } else {
            None
        };
        l.urls.push(UrlInfo { bs: m.start(), be: m.start() + t.len(), url, suspicious: sus, warn: sus && risk });
    }
    let code_r: Vec<(usize, usize)> = code.map(|c| vec![(c.b0, c.b1)]).unwrap_or_default();
    let money: Vec<(usize, usize)> = crate::code::MONEY_RE.find_iter(norm).take(MAX_MATCHES).map(|m| (m.start(), m.end())).collect();
    let url_r: Vec<(usize, usize)> = l.urls.iter().map(|u| (u.bs, u.be)).collect();
    let add = |re: &Regex, t: &'static str, check_money: bool, l: &mut Links| {
        let mut n = 0;
        for (a, b) in all_bounded(re, norm, MAX_MATCHES) {
            if n >= 8 {
                break;
            }
            if intersects(&code_r, a, b) || intersects(&url_r, a, b) || (check_money && intersects(&money, a, b)) {
                continue;
            }
            if l.phones.iter().any(|q| a < q.be && q.bs < b) {
                continue;
            }
            let digits = crate::util::digits_only(p.text(a, b));
            l.phones.push(PhoneInfo { bs: a, be: b, t, num: digits });
            n += 1;
        }
    };
    add(&MOBILE, "mobile", false, &mut l);
    add(&LANDLINE, "landline", false, &mut l);
    add(&HOTLINE, "hotline", true, &mut l);

    // Tracking numbers.
    let mut tr: Vec<(usize, usize)> = Vec::new();
    tr.extend(all_bounded(&TRK_STD, norm, 8));
    for c in TRK_LAB.captures_iter(norm).take(8) {
        if let Some(g) = c.get(1) {
            tr.push((g.start(), g.end()));
        }
    }
    if COMP.is_match(norm) || EXPW.is_match(norm) {
        for (a, b) in all_bounded(&TRK_NUM, norm, 8) {
            let in_phone = l.phones.iter().any(|q| a < q.be && q.bs < b);
            if !in_phone {
                tr.push((a, b));
            }
        }
    }
    tr.retain(|&(a, b)| !intersects(&code_r, a, b));
    tr.sort();
    tr.dedup();
    // Drop ranges covered by an earlier (longer) one.
    let mut out: Vec<(usize, usize)> = Vec::new();
    for r in tr {
        if !intersects(&out, r.0, r.1) {
            out.push(r);
        }
    }
    out.truncate(8);
    l.tracks = out;
    l
}

impl Links {
    pub fn first_safe_url(&self) -> Option<&str> {
        self.urls.iter().find(|u| !u.suspicious).and_then(|u| u.url.as_deref())
    }

    pub fn has_non95_number(&self) -> bool {
        self.phones.iter().any(|q| !q.num.starts_with("95"))
    }
}
