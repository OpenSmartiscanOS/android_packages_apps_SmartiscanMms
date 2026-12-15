//! Dates and times (spec 5.10). Own civil-calendar arithmetic, no chrono.

use crate::regexes;
use crate::util::x;

const DAY_MS: i64 = 86_400_000;

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Dir {
    Future,
    Past,
}

pub fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

pub fn civil_from_days(z: i64) -> (i64, i64, i64) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (if m <= 2 { y + 1 } else { y }, m, d)
}

pub fn is_leap(y: i32) -> bool {
    (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
}

pub fn days_in_month(y: i32, m: u32) -> u32 {
    match m {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            if is_leap(y) {
                29
            } else {
                28
            }
        }
        _ => 0,
    }
}

pub fn valid(y: i32, m: u32, d: u32) -> bool {
    (1..=12).contains(&m) && d >= 1 && d <= days_in_month(y, m)
}

/// Local calendar date of a UTC millisecond time.
pub fn local_ymd(ms: i64, tz_min: i32) -> (i32, u32, u32) {
    let secs = ms.div_euclid(1000) + (tz_min as i64) * 60;
    let (y, m, d) = civil_from_days(secs.div_euclid(86_400));
    (y as i32, m as u32, d as u32)
}

/// UTC milliseconds of a local date/time.
pub fn to_ms(y: i32, m: u32, d: u32, h: u32, mi: u32, tz_min: i32) -> i64 {
    let days = days_from_civil(y as i64, m as i64, d as i64);
    (days * 86_400 + (h as i64) * 3600 + (mi as i64) * 60 - (tz_min as i64) * 60) * 1000
}

pub fn ymd_string(ms: i64, tz_min: i32) -> String {
    let (y, m, d) = local_ymd(ms, tz_min);
    format!("{y:04}-{m:02}-{d:02}")
}

/// Resolves a (maybe year-less) local date and time to UTC ms. Returns None for invalid input.
pub fn resolve(y: Option<i32>, m: u32, d: u32, h: u32, mi: u32, dir: Dir, now: i64, tz: i32) -> Option<i64> {
    if h > 23 || mi > 59 {
        return None;
    }
    let (cy, _, _) = local_ymd(now, tz);
    let yy = y.unwrap_or(cy);
    if !valid(yy, m, d) {
        return None;
    }
    let mut ms = to_ms(yy, m, d, h, mi, tz);
    if y.is_none() {
        let adj = match dir {
            Dir::Future if ms < now.saturating_sub(30 * DAY_MS) => Some(yy + 1),
            Dir::Past if ms > now.saturating_add(DAY_MS) => Some(yy - 1),
            _ => None,
        };
        if let Some(y2) = adj {
            if !valid(y2, m, d) {
                return None;
            }
            ms = to_ms(y2, m, d, h, mi, tz);
        }
    }
    Some(ms)
}

regexes! {
    fn force_when_1;
    DATE_FULL = x(r"(20[0-9]{2})\s*[-/.年]\s*([0-9]{1,2})\s*[-/.月]\s*([0-9]{1,2})\s*日?");
    DATE_MD = x(r"([0-9]{1,2})\s*月\s*([0-9]{1,2})\s*[日号]?");
    DATE_SL = x(r"(?:^|[^0-9])([0-9]{1,2})[/-]([0-9]{1,2})(?:[^0-9]|$)");
    TIME_HM = x(r"([0-9]{1,2})\s*[:：]\s*([0-5][0-9])");
}

pub type Date = (Option<i32>, u32, u32);

fn num(s: Option<regex::Match>) -> Option<u32> {
    s?.as_str().parse().ok()
}

/// Last date in `t` (by position), full, then month/day, then slash form.
pub fn last_date(t: &str) -> Option<Date> {
    if let Some(c) = DATE_FULL.captures_iter(t).take(32).last() {
        let y: Option<u32> = num(c.get(1));
        if let (Some(y), Some(m), Some(d)) = (y, num(c.get(2)), num(c.get(3))) {
            return Some((Some(y as i32), m, d));
        }
    }
    if let Some(c) = DATE_MD.captures_iter(t).take(32).last() {
        if let (Some(m), Some(d)) = (num(c.get(1)), num(c.get(2))) {
            return Some((None, m, d));
        }
    }
    None
}

/// First date in `t`.
pub fn first_date(t: &str) -> Option<Date> {
    if let Some(c) = DATE_FULL.captures(t) {
        if let (Some(y), Some(m), Some(d)) = (num(c.get(1)), num(c.get(2)), num(c.get(3))) {
            return Some((Some(y as i32), m, d));
        }
    }
    if let Some(c) = DATE_MD.captures(t) {
        if let (Some(m), Some(d)) = (num(c.get(1)), num(c.get(2))) {
            return Some((None, m, d));
        }
    }
    if let Some(c) = DATE_SL.captures(t) {
        if let (Some(m), Some(d)) = (num(c.get(1)), num(c.get(2))) {
            return Some((None, m, d));
        }
    }
    None
}

/// All `H:MM` times (digit-bounded), as (start, end, h, m).
pub fn times(t: &str) -> Vec<(usize, usize, u32, u32)> {
    let bytes = t.as_bytes();
    let mut out = Vec::new();
    for c in TIME_HM.captures_iter(t).take(crate::util::MAX_MATCHES) {
        let (Some(all), Some(h), Some(m)) = (c.get(0), num(c.get(1)), num(c.get(2))) else { continue };
        let before_digit = all.start().checked_sub(1).and_then(|i| bytes.get(i)).is_some_and(|b| b.is_ascii_digit());
        let after_digit = bytes.get(all.end()).is_some_and(|b| b.is_ascii_digit());
        if before_digit || after_digit || h > 23 {
            continue;
        }
        out.push((all.start(), all.end(), h, m));
    }
    out
}

/// Date in the `before` bytes window preceding byte `pos` (nearest wins), else the first date of the text.
pub fn date_near(t: &str, pos: usize) -> Option<Date> {
    let mut lo = pos.saturating_sub(48);
    while lo < pos && !t.is_char_boundary(lo) {
        lo += 1;
    }
    let win = t.get(lo..pos.min(t.len())).unwrap_or("");
    last_date(win).or_else(|| first_date(t))
}

pub fn parse_hm(s: &str) -> Option<(u32, u32)> {
    let s = s.replace('：', ":");
    let (h, m) = s.split_once(':')?;
    let h: u32 = h.trim().parse().ok()?;
    let m: u32 = m.trim().parse().ok()?;
    if h > 23 || m > 59 {
        None
    } else {
        Some((h, m))
    }
}

pub fn hm_string(h: u32, m: u32) -> String {
    format!("{h:02}:{m:02}")
}
