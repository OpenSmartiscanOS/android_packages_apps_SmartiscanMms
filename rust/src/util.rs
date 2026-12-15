//! Shared helpers: regex construction with limits, token substitution, string cleanup.

use regex::{Regex, RegexBuilder};
use serde_json::{Map, Value};
use std::sync::atomic::{AtomicBool, Ordering};

/// Set when a static pattern failed to compile (a coding error; the `all_regexes_compile` test checks it).
pub static FALLBACK_USED: AtomicBool = AtomicBool::new(false);

pub const HAN: &str = r"\x{4E00}-\x{9FA5}";
pub const AMOUNT: &str = r"(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\.[0-9]{1,2})?";
pub const MONEY: &str = r"(?:(?:人民币|RMB|CNY|¥|￥)\s*AMOUNT(?:\s*(?:万元|元|圆))?|AMOUNT\s*(?:万元|元|块钱|圆))";

/// Expands the MONEY / AMOUNT / HAN tokens of a pattern.
pub fn x(p: &str) -> String {
    p.replace("MONEY", MONEY).replace("AMOUNT", AMOUNT).replace("HAN", HAN)
}

/// Builds a regex with the size limits of the spec (5.6). On failure returns a never-matching regex.
pub fn build(p: &str) -> Regex {
    match RegexBuilder::new(p)
        .size_limit(1 << 20)
        .dfa_size_limit(2 << 20)
        .nest_limit(50)
        .build()
    {
        Ok(r) => r,
        Err(_) => {
            FALLBACK_USED.store(true, Ordering::Relaxed);
            never()
        }
    }
}

fn never() -> Regex {
    Regex::new(r"[^\s\S]")
        .or_else(|_| Regex::new("a^"))
        .unwrap_or_else(|e| panic!("static fallback regex: {e}"))
}

/// Declares `pub static NAME: LazyLock<Regex>` for each entry and a `force_all()` that compiles them.
#[macro_export]
macro_rules! regexes {
    (fn $force:ident; $( $name:ident = $pat:expr; )*) => {
        $( pub static $name: std::sync::LazyLock<regex::Regex> =
            std::sync::LazyLock::new(|| $crate::util::build(&$pat)); )*
        #[allow(dead_code)]
        pub fn $force() { $( std::sync::LazyLock::force(&$name); )* }
    };
}

pub const MAX_MATCHES: usize = 32;

const TRIM: &[char] = &[' ', '，', '。', ',', '.', ';', '；', ':', '：', '\n', '\t'];

/// Trims separators and truncates to `max` characters.
pub fn clean(s: &str, max: usize) -> String {
    s.trim_matches(TRIM).trim().chars().take(max).collect()
}

/// First capture group `i` of the first match, cleaned.
pub fn cap(re: &Regex, t: &str, i: usize, max: usize) -> Option<String> {
    let c = re.captures(t)?;
    let v = clean(c.get(i)?.as_str(), max);
    if v.is_empty() {
        None
    } else {
        Some(v)
    }
}

/// First capture among several group indexes (for alternations).
pub fn cap_any(re: &Regex, t: &str, idx: &[usize], max: usize) -> Option<String> {
    let c = re.captures(t)?;
    for &i in idx {
        if let Some(m) = c.get(i) {
            let v = clean(m.as_str(), max);
            if !v.is_empty() {
                return Some(v);
            }
        }
    }
    None
}

/// Like `cap`, also returns the byte range of the group.
pub fn cap_range(re: &Regex, t: &str, i: usize) -> Option<(usize, usize)> {
    let c = re.captures(t)?;
    let m = c.get(i)?;
    Some((m.start(), m.end()))
}

fn next_boundary(t: &str, mut pos: usize) -> usize {
    pos += 1;
    while pos < t.len() && !t.is_char_boundary(pos) {
        pos += 1;
    }
    pos
}

/// All matches of group 1 for patterns written as `(?:^|[^X])(G)(?:[^X]|$)`. The search restarts at the end
/// of the group so adjacent items sharing a boundary character are both found.
pub fn all_bounded(re: &Regex, t: &str, limit: usize) -> Vec<(usize, usize)> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    while out.len() < limit && pos <= t.len() {
        let Some(c) = re.captures_at(t, pos) else { break };
        match c.get(1) {
            Some(g) if g.end() > pos => {
                out.push((g.start(), g.end()));
                pos = g.end();
            }
            Some(g) => pos = next_boundary(t, g.end().max(pos)),
            None => break,
        }
    }
    out
}

pub fn fset(f: &mut Map<String, Value>, k: &str, v: &str, max: usize) {
    let v = clean(v, max);
    if !v.is_empty() {
        f.insert(k.to_string(), Value::String(v));
    }
}

pub fn fset_opt(f: &mut Map<String, Value>, k: &str, v: Option<String>, max: usize) {
    if let Some(v) = v {
        fset(f, k, &v, max);
    }
}

/// Phone numbers allowed in `call` actions: `[0-9+#*-]{3,20}`.
pub fn valid_number(n: &str) -> bool {
    let l = n.chars().count();
    (3..=20).contains(&l) && n.chars().all(|c| c.is_ascii_digit() || matches!(c, '+' | '#' | '*' | '-'))
}

/// Keeps only digits and a leading `+`.
pub fn digits_only(s: &str) -> String {
    s.chars().filter(|c| c.is_ascii_digit() || *c == '+').collect()
}

pub fn char_window(s: &str, start_byte: usize, before: usize, after_end_byte: usize, after: usize) -> String {
    // Characters in [start_byte - before chars, after_end_byte + after chars).
    let head: Vec<char> = s.get(..start_byte).unwrap_or("").chars().rev().take(before).collect();
    let mut out: String = head.into_iter().rev().collect();
    out.push_str(s.get(start_byte..after_end_byte.max(start_byte)).unwrap_or(""));
    out.extend(s.get(after_end_byte..).unwrap_or("").chars().take(after));
    out
}
