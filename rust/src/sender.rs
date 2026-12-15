//! Sender classification (spec 5.4).

use crate::regexes;
use crate::util::x;

regexes! {
    fn force_sender_1;
    PERSON = x(r"^(?:\+?86)?1[3-9][0-9]{9}$");
    LANDLINE_S = x(r"^0[0-9]{9,11}$");
}

pub struct SenderInfo {
    pub cls: &'static str,
    pub ent: bool,
    /// Sender with spaces and dashes removed.
    pub digits: String,
}

impl SenderInfo {
    pub fn starts(&self, prefixes: &[&str]) -> bool {
        prefixes.iter().any(|p| self.digits.starts_with(p))
    }
}

pub fn classify(sender: &str) -> SenderInfo {
    let s: String = sender.chars().filter(|c| !c.is_whitespace() && *c != '-').collect();
    let (cls, ent) = if PERSON.is_match(&s) {
        ("person", false)
    } else if LANDLINE_S.is_match(&s) {
        ("landline", true)
    } else if s.starts_with('+') && !s.starts_with("+86") {
        ("intl", false)
    } else if s.chars().any(|c| c.is_ascii_alphabetic()) {
        ("alpha", true)
    } else if !s.is_empty()
        && s.chars().all(|c| c.is_ascii_digit())
        && (["106", "95", "400", "800", "10", "12", "96"].iter().any(|p| s.starts_with(p))
            || s.chars().count() <= 8)
    {
        ("service", true)
    } else {
        ("unknown", false)
    };
    SenderInfo { cls, ent, digits: s }
}
