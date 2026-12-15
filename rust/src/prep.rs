//! Truncation, normalization and offset mapping (spec 5.3).

pub const MAX_BODY_BYTES: usize = 4096;
pub const MAX_SENDER_BYTES: usize = 64;

pub struct Prep {
    pub norm: String,
    pub sender: String,
    pub trunc: bool,
    /// Byte offset in `norm` of each char (index = char index).
    pub cb: Vec<u32>,
    /// UTF-16 start / end (exclusive) in the original body of each normalized char.
    pub us: Vec<u32>,
    pub ue: Vec<u32>,
    pub total16: u32,
}

pub fn trunc_str(s: &str, max: usize) -> (&str, bool) {
    if s.len() <= max {
        return (s, false);
    }
    let mut e = max;
    while e > 0 && !s.is_char_boundary(e) {
        e -= 1;
    }
    (s.get(..e).unwrap_or(""), true)
}

pub fn prep(sender: &str, body: &str) -> Prep {
    let (body, trunc) = trunc_str(body, MAX_BODY_BYTES);
    let (sender, _) = trunc_str(sender, MAX_SENDER_BYTES);
    let mut norm = String::with_capacity(body.len());
    let mut cb = Vec::new();
    let mut us = Vec::new();
    let mut ue = Vec::new();
    let mut pos16: u32 = 0;
    let mut it = body.chars().peekable();
    while let Some(c) = it.next() {
        let start = pos16;
        pos16 = pos16.saturating_add(c.len_utf16() as u32);
        let mapped: Option<char> = match c {
            '\u{200B}'..='\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2060}' | '\u{FEFF}' => None,
            '\r' => {
                if it.peek() == Some(&'\n') {
                    it.next();
                    pos16 = pos16.saturating_add(1);
                }
                Some('\n')
            }
            '\u{000C}' => Some('\n'),
            '\u{3000}' | '\u{00A0}' | '\u{2002}'..='\u{200A}' => Some(' '),
            '\u{FF01}'..='\u{FF5E}' => char::from_u32(c as u32 - 0xFEE0),
            _ => Some(c),
        };
        if let Some(m) = mapped {
            cb.push(norm.len() as u32);
            us.push(start);
            ue.push(pos16);
            norm.push(m);
        }
    }
    Prep { norm, sender: sender.to_string(), trunc, cb, us, ue, total16: pos16 }
}

impl Prep {
    pub fn nchars(&self) -> usize {
        self.cb.len()
    }

    /// Char index of a byte offset (must be a char boundary of `norm`).
    pub fn char_of_byte(&self, b: usize) -> usize {
        self.cb.partition_point(|&x| (x as usize) < b)
    }

    pub fn byte_of_char(&self, c: usize) -> usize {
        self.cb.get(c).map(|&b| b as usize).unwrap_or(self.norm.len())
    }

    /// UTF-16 range in the original body of a byte range of `norm`.
    pub fn u16_range(&self, bs: usize, be: usize) -> (u32, u32) {
        let cs = self.char_of_byte(bs);
        let ce = self.char_of_byte(be);
        self.u16_chars(cs, ce)
    }

    /// UTF-16 range of the char range [cs, ce).
    pub fn u16_chars(&self, cs: usize, ce: usize) -> (u32, u32) {
        let s = self.us.get(cs).copied().unwrap_or(self.total16);
        let e = ce
            .checked_sub(1)
            .and_then(|i| self.ue.get(i))
            .copied()
            .unwrap_or(s)
            .max(s);
        (s, e)
    }

    pub fn text(&self, bs: usize, be: usize) -> &str {
        self.norm.get(bs..be).unwrap_or("")
    }
}

/// Same normalization as `prep` for short strings (keywords).
pub fn normalize(s: &str) -> String {
    prep("", s).norm
}
