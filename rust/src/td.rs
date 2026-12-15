//! Unsubscribe (TD) commands (spec 5.8, td).

use crate::prep::Prep;
use crate::regexes;
use crate::sender::SenderInfo;
use crate::util::{x, MAX_MATCHES};

regexes! {
    fn force_td_1;
    TD_P1 = x(r#"回(?:复)?\s*[“"'「『]?([A-Za-z0-9]{1,6})[”"'」』]?\s*(?:即可)?(?:退订|拒收|取消)"#);
    TD_P2 = x(r#"(?:退订|拒收|取消订阅|取消接收)[^。\n]{0,8}?(?:回(?:复)?|发送?|编辑)\s*[“"'「『]?([A-Za-z0-9]{1,6})[”"'」』]?"#);
    TD_CMD = x(r"^(?:TD|T|N|Q|QX|BK|R|0|0000|[0-9]{1,4})$");
    MKTW = x(r"优惠|活动|折|促销|特惠|领取|限时|免费|立减|红包|办理|抢购|福利|会员|尊享");
}

pub struct TdRes {
    pub cmd: String,
    pub s: u32,
    pub e: u32,
    pub conf: i32,
}

pub fn scan(p: &Prep, s: &SenderInfo) -> Option<TdRes> {
    let norm = p.norm.as_str();
    for re in [&*TD_P1, &*TD_P2] {
        for c in re.captures_iter(norm).take(MAX_MATCHES) {
            let Some(g) = c.get(1) else { continue };
            let cmd = g.as_str().to_ascii_uppercase();
            if !TD_CMD.is_match(&cmd) {
                continue;
            }
            let mut conf = 50 + 25;
            if MKTW.is_match(norm) {
                conf += 15;
            }
            if s.ent {
                conf += 10;
            }
            if conf < 75 {
                return None;
            }
            let (s16, e16) = p.u16_range(g.start(), g.end());
            return Some(TdRes { cmd, s: s16, e: e16, conf: conf.min(100) });
        }
    }
    None
}
