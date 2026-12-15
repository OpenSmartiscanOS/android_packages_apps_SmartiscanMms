//! Keyword matching for the intercept box (spec 5.13): Aho-Corasick over the normalized body.

use crate::prep::{normalize, prep};
use aho_corasick::{AhoCorasick, AhoCorasickBuilder, MatchKind};
use std::sync::{Arc, RwLock};

pub const MAX_KEYWORDS: usize = 200;
pub const MAX_KEYWORD_CHARS: usize = 32;
pub const MAX_KEYWORD_BYTES: usize = 96;

struct Set {
    ac: AhoCorasick,
    list: Vec<String>,
}

static KEYWORDS: RwLock<Option<Arc<Set>>> = RwLock::new(None);

/// Replaces the keyword set. Returns how many keywords were kept (empty, too long and duplicates are
/// dropped, at most `MAX_KEYWORDS`). An empty input clears the set.
pub fn set_keywords<S: AsRef<str>>(kws: &[S]) -> usize {
    let mut list: Vec<String> = Vec::new();
    for k in kws {
        if list.len() >= MAX_KEYWORDS {
            break;
        }
        let k = k.as_ref().trim();
        if k.is_empty() || k.chars().count() > MAX_KEYWORD_CHARS || k.len() > MAX_KEYWORD_BYTES {
            continue;
        }
        let n = normalize(k);
        if n.is_empty() || list.iter().any(|e| e.eq_ignore_ascii_case(&n)) {
            continue;
        }
        list.push(n);
    }
    let new = if list.is_empty() {
        None
    } else {
        AhoCorasickBuilder::new()
            .ascii_case_insensitive(true)
            .match_kind(MatchKind::LeftmostFirst)
            .build(&list)
            .ok()
            .map(|ac| Arc::new(Set { ac, list: list.clone() }))
    };
    let n = if new.is_some() { list.len() } else { 0 };
    let mut g = KEYWORDS.write().unwrap_or_else(|e| e.into_inner());
    *g = new;
    n
}

/// The first keyword found in the body (case-insensitive), as stored in the set.
pub fn match_keyword(body: &str) -> Option<String> {
    let set = {
        let g = KEYWORDS.read().unwrap_or_else(|e| e.into_inner());
        g.as_ref().map(Arc::clone)?
    };
    let p = prep("", body);
    let m = set.ac.find(p.norm.as_str())?;
    set.list.get(m.pattern().as_usize()).cloned()
}
