//! Card rules (spec 5.8): scoring per type. Each rule returns a `Cand` or None.

use crate::code::CodeRes;
use crate::links::{Links, COMP, EXPW};
use crate::prep::Prep;
use crate::regexes;
use crate::sender::SenderInfo;
use crate::util::*;
use crate::when::{self, Dir};
use regex::Regex;
use serde_json::{json, Map, Value};

pub struct Ctx<'a> {
    pub p: &'a Prep,
    pub s: &'a SenderInfo,
    pub sig: Option<String>,
    pub now_ms: i64,
    pub tz: i32,
    pub links: &'a Links,
    pub code: Option<&'a CodeRes>,
}

pub struct Cand {
    pub ty: &'static str,
    pub min: i32,
    pub conf: i32,
    pub sub: String,
    pub title: Option<String>,
    pub f: Map<String, Value>,
    pub act: Vec<Value>,
    pub warn: Option<&'static str>,
}

impl Ctx<'_> {
    fn t(&self) -> &str {
        self.p.norm.as_str()
    }
    fn has(&self, re: &Regex) -> bool {
        re.is_match(self.t())
    }
    fn sig_has(&self, re: &Regex) -> bool {
        self.sig.as_deref().is_some_and(|s| re.is_match(s))
    }
}

type F = Map<String, Value>;

fn mk(ty: &'static str, min: i32, conf: i32, sub: &str, title: Option<String>, f: F, act: Vec<Value>) -> Cand {
    Cand { ty, min, conf: conf.clamp(0, 100), sub: sub.to_string(), title, f, act, warn: None }
}

// ---- action constructors ----

fn act(id: &str, label: &str, a: Value) -> Value {
    json!({"id": id, "label": label, "a": a})
}
fn push(v: &mut Vec<Value>, a: Option<Value>) {
    if let Some(a) = a {
        if v.len() < 6 {
            v.push(a);
        }
    }
}
fn a_copy(label: &str, text: Option<&str>) -> Option<Value> {
    let t = clean(text?, 128);
    if t.is_empty() {
        None
    } else {
        Some(act("copy", label, json!({"text": t})))
    }
}
fn a_call(num: Option<&str>) -> Option<Value> {
    let n = num?;
    if valid_number(n) {
        Some(act("call", "拨打电话", json!({"number": n})))
    } else {
        None
    }
}
fn a_sms(num: Option<&str>) -> Option<Value> {
    let n = num?;
    if valid_number(n) {
        Some(act("sms", "回复短信", json!({"number": n})))
    } else {
        None
    }
}
fn a_url(label: &str, url: Option<&str>) -> Option<Value> {
    let u = url?;
    let l = u.to_ascii_lowercase();
    if (l.starts_with("http://") || l.starts_with("https://")) && u.len() <= 512 {
        Some(act("url", label, json!({"url": u})))
    } else {
        None
    }
}
fn a_geo(q: Option<&str>) -> Option<Value> {
    let q = clean(q?, 64);
    if q.is_empty() {
        None
    } else {
        Some(act("geo", "打开地图", json!({"q": q})))
    }
}
fn a_cal(label: &str, title: &str, begin: i64, end: i64, loc: &str, desc: &str) -> Value {
    act(
        "calendar",
        label,
        json!({"title": clean(title, 128), "begin": begin, "end": end, "loc": clean(loc, 128), "desc": clean(desc, 128)}),
    )
}

fn gets(f: &F, k: &str) -> Option<String> {
    f.get(k).and_then(|v| v.as_str()).map(|s| s.to_string())
}

fn first_phone(ctx: &Ctx, kinds: &[&str]) -> Option<(String, usize)> {
    ctx.links
        .phones
        .iter()
        .find(|q| kinds.contains(&q.t) && q.num != ctx.s.digits && q.num != crate::util::digits_only(&ctx.s.digits))
        .map(|q| (q.num.clone(), q.bs))
}

fn hotline_in_body(ctx: &Ctx, prefixes: &[&str]) -> Option<String> {
    ctx.links
        .phones
        .iter()
        .find(|q| q.t == "hotline" && prefixes.iter().any(|p| q.num.starts_with(p)))
        .map(|q| q.num.clone())
}

// ---- verification ----

pub fn verification(ctx: &Ctx) -> Option<Cand> {
    let c = ctx.code?;
    let mut f = F::new();
    fset(&mut f, "label", &c.label, 6);
    fset(&mut f, "code", &c.value, 16);
    if let Some(p) = c.purpose {
        f.insert("purpose".into(), json!(p));
    }
    if let Some(v) = c.validity_min {
        f.insert("validity_min".into(), json!(v));
    }
    let mut a = Vec::new();
    push(&mut a, a_copy("复制验证码", Some(&c.value)));
    Some(mk("verification", 70, c.conf, "code", ctx.sig.clone(), f, a))
}

// ---- express ----

regexes! {
    fn force_cards_1;
    PICK = x(r"(?:取件码|取货码|提货码|取件号|提取码|取件密码)[:：\s为是]*([A-Za-z0-9]{1,4}(?:-[A-Za-z0-9]{1,5}){1,3}|[A-Za-z0-9]{4,10})");
    SIGNED = x(r"已(?:被|由)?[^，。]{0,8}签收|签收成功|已送达|已投递");
    SENDING = x(r"正在为?您?派送|正在派送|派件员|快递员|配送员|派送中|正在派件");
    SHIPPED = x(r"已(?:发出|发货|揽收|揽件|出库)|已由[^，。]{0,8}(?:揽收|揽件)");
    EXCEPT = x(r"滞留|退回|拒收|无法派送|派送失败|已退回|无人签收");
    ADDR = x(r"(?:已?到(?:达)?|存放(?:至|在)?|放(?:至|在)|请到|前往)\s*([^，。,\n；;]{2,40}?)(?:[，。,；;]|取件|凭|请|$)");
    ADDR2 = x(r"(?:地址|位置|地点)[:：]?\s*([^\n。；;]{2,40})");
    HOURS = x(r"(?:营业|取件)(?:时间)?[:：]?\s*([0-9]{1,2}[:：][0-9]{2}\s*[-—至~到]\s*[0-9]{1,2}[:：][0-9]{2})");
    DEADLINE = x(r"([0-9]{1,2}月[0-9]{1,2}日前|[0-9]{1,2}[:：][0-9]{2}前|[0-9]+[天日]内|今晚[0-9]{1,2}点前|[0-9]{1,2}点前)");
    COURIER_W = x(r"派送员|派件员|快递员|配送员");
    STATION_W = x(r"驿站|电话|咨询|客服");
    TRK_LAB2 = x(r"(?:运单号|快递单号|单号|运单|快递号)[:：\s为是]*([A-Za-z0-9]{8,24})");
}

fn full_company(c: &str) -> String {
    let up = c.to_ascii_uppercase();
    match up.as_str() {
        "顺丰" => "顺丰速运",
        "中通" => "中通快递",
        "圆通" => "圆通速递",
        "申通" => "申通快递",
        "韵达" => "韵达快递",
        "极兔" => "极兔速递",
        "百世" => "百世快递",
        "德邦" => "德邦快递",
        "邮政" => "中国邮政",
        "京东" => "京东物流",
        "天天快递" => "天天快递",
        _ => c,
    }
    .to_string()
}

pub fn express(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    let comp_b = COMP.find(t).map(|m| m.as_str().to_string());
    let has_comp = comp_b.is_some();
    let has_expw = ctx.has(&EXPW);
    if !has_comp && !has_expw {
        return None;
    }
    let pick = cap(&PICK, t, 1, 32);
    let trk_b = ctx.links.tracks.first().map(|&(a, b)| ctx.p.text(a, b).to_string());
    let trk = trk_b.or_else(|| cap(&TRK_LAB2, t, 1, 32));
    let (signed, sending, shipped, exc) = (ctx.has(&SIGNED), ctx.has(&SENDING), ctx.has(&SHIPPED), ctx.has(&EXCEPT));
    let any_state = signed || sending || shipped || exc;
    if pick.is_none() && trk.is_none() && !any_state {
        return None;
    }
    let state = if pick.is_some() {
        "pickup"
    } else if exc {
        "exception"
    } else if signed {
        "signed"
    } else if sending {
        "sending"
    } else {
        "shipped"
    };
    let state_text = match state {
        "pickup" => "待取件",
        "exception" => "派送异常",
        "signed" => "已签收",
        "sending" => "派送中",
        _ => "已发货",
    };
    let mut conf = 0;
    conf += 30;
    if pick.is_some() {
        conf += 40;
    }
    if trk.is_some() {
        conf += 20;
    }
    if any_state {
        conf += 25;
    }
    if ctx.s.ent {
        conf += 10;
    }
    if ctx.sig_has(&COMP) {
        conf += 5;
    }
    let company = match ctx.sig.as_deref().filter(|s| COMP.is_match(s)) {
        Some(s) => Some(s.to_string()),
        None => comp_b.as_deref().map(full_company),
    };
    let mut f = F::new();
    fset_opt(&mut f, "company", company.clone(), 64);
    fset(&mut f, "state", state, 16);
    fset(&mut f, "state_text", state_text, 16);
    fset_opt(&mut f, "pickup_code", pick.clone(), 32);
    fset_opt(&mut f, "tracking_no", trk.clone(), 32);
    let addr = cap(&ADDR, t, 1, 64).or_else(|| cap(&ADDR2, t, 1, 64));
    fset_opt(&mut f, "address", addr.clone(), 64);
    fset_opt(&mut f, "deadline", cap(&DEADLINE, t, 1, 32), 32);
    fset_opt(&mut f, "hours", cap(&HOURS, t, 1, 32), 32);
    let phone = first_phone(ctx, &["mobile", "landline"]);
    if let Some((num, pos)) = &phone {
        fset(&mut f, "phone", num, 24);
        let ctxw = char_window(t, *pos, 8, *pos, 0);
        if COURIER_W.is_match(&ctxw) {
            fset(&mut f, "phone_kind", "courier", 16);
        } else if STATION_W.is_match(&ctxw) {
            fset(&mut f, "phone_kind", "station", 16);
        }
    }
    let phone_num = phone.as_ref().map(|p| p.0.as_str());
    let mut a = Vec::new();
    if state == "pickup" {
        push(&mut a, a_copy("复制取件码", pick.as_deref()));
        push(&mut a, a_geo(addr.as_deref()));
        push(&mut a, a_call(phone_num));
        push(&mut a, a_copy("复制单号", trk.as_deref()));
    } else {
        if state == "sending" {
            push(&mut a, a_call(phone_num));
        }
        push(&mut a, a_copy("复制单号", trk.as_deref()));
        push(&mut a, a_url("访问网址", ctx.links.first_safe_url()));
    }
    Some(mk("express", 60, conf, state, company.or_else(|| ctx.sig.clone()), f, a))
}

// ---- flight ----

regexes! {
    fn force_cards_2;
    FNO = x(r"(?:^|[^A-Za-z0-9])([A-Z][A-Z0-9]|[0-9][A-Z])\s?([0-9]{3,4})[A-Z]?(?:[^A-Za-z0-9]|$)");
    FLIGHTW = x(r"航班|机票|登机|值机|航站楼|起飞|候机|电子客票|行程单");
    CITY = x(r"([HAN]{2,8}?)\s*(?:T([0-9]))?\s*(?:[-—－→>]|飞往|飞|至)\s*([HAN]{2,8}?)\s*(?:T([0-9]))?(?:[，,。\s（(]|$)");
    DEPT = x(r"(?:起飞|出发|离港)(?:时间)?[:：\s为]*(?:[0-9]{1,2}月[0-9]{1,2}日)?\s*([0-9]{1,2}[:：][0-9]{2})|([0-9]{1,2}[:：][0-9]{2})\s*(?:起飞|出发)");
    ARRT = x(r"(?:到达|抵达|降落|落地)(?:时间)?[:：\s为]*(?:[0-9]{1,2}月[0-9]{1,2}日)?\s*([0-9]{1,2}[:：][0-9]{2})|([0-9]{1,2}[:：][0-9]{2})\s*(?:到达|抵达|降落)");
    GATE_F = x(r"登机口[:：\s]*([A-Z]?[0-9]{1,3}[A-Z]?)");
    SEAT_F = x(r"座位(?:号)?[:：\s]*([0-9]{1,2}[A-K])");
    COUNTER = x(r"值机柜台[:：\s]*([A-Z]?[0-9]{1,3}(?:[-~][0-9]{1,3})?)");
    TERM = x(r"(?:T([0-9])|([0-9])号航站楼)");
    CANCEL = x(r"取消");
    DELAY = x(r"延误|推迟|晚点|延迟");
    CHANGE_W = x(r"变更|调整|改签|更改|备降");
    FRAUD_W = x(r"改签|退票|退款|补偿|理赔|客服|点击|链接|办理|扫码");
    AIRLINE_N = x(r"国航|东航|南航|海航|川航|厦航|深航|春秋|吉祥|山航|首都航空|天津航空|祥鹏|西部航空|金鹏|九元|奥凯|华夏|幸福航空");
    TRAIN_STRONG = x(r"列车|检票|车厢|[0-9]{1,2}车");
}

fn airline_by_code(c: &str) -> Option<&'static str> {
    Some(match c {
        "CA" => "国航",
        "MU" => "东航",
        "CZ" => "南航",
        "HU" => "海航",
        "3U" => "川航",
        "MF" => "厦航",
        "ZH" => "深航",
        "9C" => "春秋",
        "HO" => "吉祥",
        "SC" => "山航",
        "JD" => "首都航空",
        "GS" => "天津航空",
        "8L" => "祥鹏",
        "PN" => "西部航空",
        "Y8" => "金鹏",
        "AQ" => "九元",
        "BK" => "奥凯",
        "G5" => "华夏",
        "JR" => "幸福航空",
        _ => return None,
    })
}

fn time_group(re: &Regex, t: &str) -> Option<((u32, u32), usize)> {
    let c = re.captures(t)?;
    let g = c.get(1).or_else(|| c.get(2))?;
    Some((when::parse_hm(g.as_str())?, g.start()))
}

pub fn flight(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    if !ctx.has(&FLIGHTW) {
        return None;
    }
    let c = FNO.captures(t)?;
    let (g1, g2) = (c.get(1)?, c.get(2)?);
    let no = format!("{}{}", g1.as_str(), g2.as_str());
    if no.starts_with(|ch: char| "GDCZTKYLS".contains(ch)) && no.chars().nth(1).is_some_and(|d| d.is_ascii_digit()) && ctx.has(&TRAIN_STRONG) {
        return None;
    }
    let code2 = g1.as_str();
    let mut f = F::new();
    fset(&mut f, "flight_no", &no, 12);
    let mut conf = 35 + 20;
    let airline = AIRLINE_N.find(t).map(|m| m.as_str()).or_else(|| airline_by_code(code2));
    if let Some(a) = airline {
        fset(&mut f, "airline", a, 16);
    }
    let mut dep_city = None;
    let mut arr_city = None;
    let mut dep_term = None;
    if let Some(c) = CITY.captures(t) {
        dep_city = c.get(1).map(|m| clean(m.as_str(), 32));
        arr_city = c.get(3).map(|m| clean(m.as_str(), 32));
        dep_term = c.get(2).map(|m| format!("T{}", m.as_str()));
        if dep_city.as_deref().is_some_and(|s| !s.is_empty()) && arr_city.as_deref().is_some_and(|s| !s.is_empty()) {
            conf += 15;
        }
        fset_opt(&mut f, "depart_city", dep_city.clone(), 32);
        fset_opt(&mut f, "arrive_city", arr_city.clone(), 32);
        if let Some(t2) = c.get(4) {
            fset(&mut f, "arrive_terminal", &format!("T{}", t2.as_str()), 8);
        }
    }
    if dep_term.is_none() {
        if let Some(c) = TERM.captures(t) {
            if let Some(m) = c.get(1).or_else(|| c.get(2)) {
                dep_term = Some(format!("T{}", m.as_str()));
            }
        }
    }
    let mut bonus = 0;
    if let Some(tm) = &dep_term {
        fset(&mut f, "terminal", tm, 8);
        bonus += 3;
    }
    for (re, key) in [(&*GATE_F, "gate"), (&*SEAT_F, "seat"), (&*COUNTER, "counter")] {
        if let Some(v) = cap(re, t, 1, 16) {
            fset(&mut f, key, &v, 16);
            bonus += 3;
        }
    }
    conf += bonus.min(9);
    // Times.
    let dep = time_group(&DEPT, t);
    let arr = time_group(&ARRT, t);
    let mut dep_ms = None;
    if let Some(((h, m), pos)) = dep {
        conf += 15;
        fset(&mut f, "depart_time", &when::hm_string(h, m), 8);
        if let Some((y, mo, d)) = when::date_near(t, pos) {
            if let Some(ms) = when::resolve(y, mo, d, h, m, Dir::Future, ctx.now_ms, ctx.tz) {
                dep_ms = Some(ms);
                f.insert("depart_ms".into(), json!(ms));
                f.insert("depart_date".into(), json!(when::ymd_string(ms, ctx.tz)));
            }
        }
    }
    if let Some(((h, m), _)) = arr {
        fset(&mut f, "arrive_time", &when::hm_string(h, m), 8);
        if let (Some(dms), Some(((dh, dm), _))) = (dep_ms, dep) {
            let (y, mo, d) = when::local_ymd(dms, ctx.tz);
            let mut ams = when::to_ms(y, mo, d, h, m, ctx.tz);
            if (h, m) < (dh, dm) {
                ams += 86_400_000;
            }
            f.insert("arrive_ms".into(), json!(ams));
            fset(&mut f, "arrive_date", &when::ymd_string(ams, ctx.tz), 12);
        }
    }
    if ctx.s.ent {
        conf += 10;
    }
    let (state, state_text) = if ctx.has(&CANCEL) {
        ("cancel", "取消")
    } else if ctx.has(&DELAY) {
        ("delay", "延误")
    } else if ctx.has(&CHANGE_W) {
        ("change", "变更")
    } else {
        ("plan", "")
    };
    fset(&mut f, "state", state, 12);
    fset(&mut f, "state_text", state_text, 12);
    // Heuristic warning (spec 5.8 flight).
    let mut warn = None;
    if state != "plan" && ctx.has(&FRAUD_W) && (!ctx.links.urls.is_empty() || ctx.links.has_non95_number()) {
        warn = Some("suspicious_flight");
        if (state == "cancel" || state == "change") && ctx.links.urls.iter().any(|u| u.suspicious) {
            warn = Some("fraud_flight");
        }
    }
    let mut a = Vec::new();
    if let Some(dms) = dep_ms {
        let ams = f.get("arrive_ms").and_then(|v| v.as_i64()).unwrap_or(dms + 2 * 3_600_000);
        let title = format!("航班 {} {}→{}", no, dep_city.clone().unwrap_or_default(), arr_city.clone().unwrap_or_default());
        let loc = dep_city.clone().map(|c| format!("{c}机场")).unwrap_or_default();
        a.push(a_cal("添加到日历", &title, dms, ams, &loc, ctx.t()));
    }
    if let Some(c) = &dep_city {
        push(&mut a, a_geo(Some(&format!("{c}机场"))));
    }
    push(&mut a, a_call(hotline_in_body(ctx, &["95", "400", "800", "1"]).as_deref()));
    let mut cand = mk("flight", 65, conf, state, airline.map(|s| s.to_string()), f, a);
    cand.warn = warn;
    Some(cand)
}

// ---- train ----

regexes! {
    fn force_cards_3;
    TNO = x(r"(?:^|[^A-Za-z0-9])([GDCZTKYLS][0-9]{1,4})(?:[^A-Za-z0-9]|$)");
    TRAINW = x(r"列车|车次|火车|12306|检票|车厢|[0-9]{1,2}车|开车|发车|铁路");
    STN = x(r"([HAN]{2,8}?站)\s*(?:[-—－→>]|至|到|开往|发往)\s*([HAN]{2,8}?站)");
    SEATCL = x(r"(一等座|二等座|商务座|特等座|硬座|软座|硬卧|软卧|动卧|无座|高级软卧|一等卧|二等卧)");
    CARSEAT = x(r"([0-9]{1,2})\s*车\s*([0-9]{1,3}[A-F]?)\s*(?:号|座)?");
    GATE_T = x(r"检票口[:：\s]*([0-9A-Z]{1,4}(?:[,，、][0-9A-Z]{1,4})*)");
    ORDER = x(r"(?:订单号?[:：\s]*)?(E[A-Z0-9]{9,10})");
    PRICE = x(r"(?:票价|金额|共)[:：\s]*(AMOUNT)\s*元");
    S_PAY = x(r"请在[0-9]+分钟内(?:支付|完成支付)|待支付|未支付");
    S_CHG = x(r"改签成功");
    S_REF = x(r"退票成功|已退票");
    S_WAIT = x(r"候补");
    PASSENGER = x(r"(?:乘车人|乘客|旅客)[:：\s]*([HAN]{2,4})");
}

pub fn train(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    if !ctx.has(&TRAINW) {
        return None;
    }
    let tno = cap(&TNO, t, 1, 8)?;
    let stn = STN.captures(t);
    let order = ORDER.captures_iter(t).take(8).filter_map(|c| c.get(1)).map(|m| m.as_str().to_string()).find(|s| s.chars().any(|c| c.is_ascii_digit()));
    let date = when::first_date(t);
    let tms = when::times(t);
    let has_dt = date.is_some() && !tms.is_empty();
    if stn.is_none() && order.is_none() && !has_dt {
        return None;
    }
    let mut conf = 30 + 15;
    let mut f = F::new();
    fset(&mut f, "train_no", &tno, 8);
    if let Some(c) = &stn {
        conf += 25;
        fset_opt(&mut f, "depart_station", c.get(1).map(|m| m.as_str().to_string()), 32);
        fset_opt(&mut f, "arrive_station", c.get(2).map(|m| m.as_str().to_string()), 32);
    }
    if has_dt {
        conf += 15;
    }
    if let Some(o) = &order {
        conf += 10;
        fset(&mut f, "order_no", o, 16);
    }
    let mut seat_bonus = 0;
    if let Some(s) = cap(&SEATCL, t, 1, 16) {
        fset(&mut f, "seat_class", &s, 16);
        seat_bonus = 5;
    }
    if let Some(c) = CARSEAT.captures(t) {
        if let (Some(a), Some(b)) = (c.get(1), c.get(2)) {
            fset(&mut f, "carriage", a.as_str(), 4);
            fset(&mut f, "seat_no", b.as_str(), 8);
            f.insert("seat".into(), json!(format!("{}车{}号", a.as_str(), b.as_str())));
            seat_bonus = 5;
        }
    }
    conf += seat_bonus;
    fset_opt(&mut f, "gate", cap(&GATE_T, t, 1, 16), 16);
    fset_opt(&mut f, "price", cap(&PRICE, t, 1, 16), 16);
    fset_opt(&mut f, "passenger", cap(&PASSENGER, t, 1, 8), 8);
    if ctx.s.ent && ctx.s.starts(&["12306", "106"]) {
        conf += 5;
    }
    let state = if ctx.has(&S_PAY) {
        "pending_pay"
    } else if ctx.has(&S_REF) {
        "refunded"
    } else if ctx.has(&S_CHG) {
        "changed"
    } else if ctx.has(&S_WAIT) {
        "waitlist"
    } else {
        "ticket"
    };
    let state_text = match state {
        "pending_pay" => "待支付",
        "refunded" => "已退票",
        "changed" => "已改签",
        "waitlist" => "候补中",
        _ => "",
    };
    fset(&mut f, "state", state, 16);
    fset(&mut f, "state_text", state_text, 16);
    let mut dep_ms = None;
    if let (Some((y, mo, d)), Some(&(_, _, h, m))) = (date, tms.first()) {
        fset(&mut f, "depart_time", &when::hm_string(h, m), 8);
        if let Some(ms) = when::resolve(y, mo, d, h, m, Dir::Future, ctx.now_ms, ctx.tz) {
            dep_ms = Some(ms);
            f.insert("depart_ms".into(), json!(ms));
            f.insert("depart_date".into(), json!(when::ymd_string(ms, ctx.tz)));
            if let Some(&(_, _, h2, m2)) = tms.get(1) {
                let (yy, mm, dd) = when::local_ymd(ms, ctx.tz);
                let mut ams = when::to_ms(yy, mm, dd, h2, m2, ctx.tz);
                if (h2, m2) < (h, m) {
                    ams += 86_400_000;
                }
                fset(&mut f, "arrive_time", &when::hm_string(h2, m2), 8);
                f.insert("arrive_ms".into(), json!(ams));
            }
        }
    } else if let Some(&(_, _, h, m)) = tms.first() {
        fset(&mut f, "depart_time", &when::hm_string(h, m), 8);
    }
    let dep_st = gets(&f, "depart_station");
    let arr_st = gets(&f, "arrive_station");
    let mut a = Vec::new();
    if let Some(dms) = dep_ms {
        if state != "refunded" && state != "pending_pay" {
            let ams = f.get("arrive_ms").and_then(|v| v.as_i64()).unwrap_or(dms + 2 * 3_600_000);
            let title = format!("乘车 {} {}→{}", tno, dep_st.clone().unwrap_or_default(), arr_st.clone().unwrap_or_default());
            a.push(a_cal("添加到日历", &title, dms, ams, dep_st.as_deref().unwrap_or(""), t));
        }
    }
    push(&mut a, a_geo(dep_st.as_deref()));
    if t.contains("12306") {
        push(&mut a, a_call(Some("12306")));
    }
    Some(mk("train", 65, conf, state, None, f, a))
}

// ---- bank / salary ----

regexes! {
    fn force_cards_4;
    BANKN = x(r"(?:中国)?(?:工商|农业|建设|交通|邮政储蓄|招商|中信|光大|民生|浦发|兴业|平安|华夏|广发|渤海|浙商|恒丰|北京|上海|宁波|南京|江苏|杭州|微众|网商)银行|[HAN]{1,6}银行|信用卡中心|农村商业银行|农商银行|农村信用社|信用社");
    TAIL = x(r"(?:尾号|卡号|账户|账号|卡)\s*(?:为|是)?[:：\s]*\*{0,8}([0-9]{4})");
    EXP = x(r"支出|消费|支付|付款|转出|取现|取款|扣款|扣费");
    INC = x(r"收入|存入|转入|入账|到账|汇入|代发|退款");
    REPAY = x(r"还款(?:成功)?");
    AMT_LAB = x(r"(?:金额|支出|收入|消费|支付|存入|转入|转出|入账|到账|取款|付款|扣款|还款|代发|交易)(?:人民币)?[:：\s]*(AMOUNT)\s*元?");
    BAL = x(r"(?:余额|可用额度)[:：\s为是]*(?:人民币|RMB|¥|￥)?\s*(AMOUNT)\s*元?");
    MERCH1 = x(r"(?:在|于|向)([^，。,\s]{2,16}?)(?:消费|支付|付款|刷卡|交易|扣款)");
    MERCH2 = x(r"(?:商户|对方|交易对手)[:：\s]*([^，。\n]{2,20})");
    BILL = x(r"(?:本期)?(?:账单)?(?:应还|欠款|应还金额)(?:总额)?[:：\s为是]*(?:人民币|RMB|¥|￥)?\s*(AMOUNT)");
    MIN_DUE = x(r"最低(?:还款(?:额)?)[:：\s为是]*(?:人民币|RMB|¥|￥)?\s*(AMOUNT)");
    DUE = x(r"(?:还款日|到期还款日|最后还款日)[:：\s为是]*(?:[0-9]{4}[-/年])?([0-9]{1,2})[-/月]([0-9]{1,2})");
    MKT = x(r"办理|申请|优惠|立减|活动|抽奖|分期|提额|额度提升|领取|福利|专享");
    SALW = x(r"(?:代发)?(?:工资|薪资|薪金|工薪|劳务费|绩效|奖金|年终奖|补贴|报销款)");
    SALI = x(r"入账|到账|存入|转入|汇入|代发|发放|收入|已发|实发|应发");
    MONEY_R = x(r"MONEY");
    AMOUNT_R = x(r"AMOUNT");
    TIME_TXT1 = x(r"([0-9]{1,2}月[0-9]{1,2}[日号]?\s*[0-9]{1,2}[:：][0-9]{2})");
    TIME_TXT2 = x(r"([0-9]{1,2}月[0-9]{1,2}[日号])");
    TIME_TXT3 = x(r"([0-9]{1,2}[:：][0-9]{2})");
    CREDIT = x(r"信用卡");
    DEBIT = x(r"储蓄卡|借记卡");
}

struct BankA {
    f: F,
    dir: &'static str,
    conf: i32,
    bank: Option<String>,
    due_ms: Option<i64>,
}

fn bank_analyze(ctx: &Ctx) -> Option<BankA> {
    let t = ctx.t();
    let bankn = BANKN.find(t).map(|m| m.as_str().to_string());
    let sender_ok = ctx.s.starts(&["95", "106", "400"]);
    if bankn.is_none() && !sender_ok {
        return None;
    }
    if !ctx.has(&MONEY_R) {
        return None;
    }
    let tail = cap(&TAIL, t, 1, 8);
    let (exp, inc, rep, bill, mind, due) = (ctx.has(&EXP), ctx.has(&INC), ctx.has(&REPAY), cap(&BILL, t, 1, 24), cap(&MIN_DUE, t, 1, 24), DUE.captures(t));
    let credit = ctx.has(&CREDIT);
    if tail.is_none() && !exp && !inc && !rep && bill.is_none() {
        return None;
    }
    if ctx.has(&MKT) && tail.is_none() {
        return None;
    }
    let dir = if (bill.is_some() || mind.is_some() || due.is_some()) && credit {
        "bill"
    } else if rep {
        "repay"
    } else if inc {
        "income"
    } else if exp {
        "expense"
    } else {
        "balance"
    };
    let card_type = if credit {
        "credit"
    } else if ctx.has(&DEBIT) {
        "debit"
    } else if dir == "bill" || dir == "repay" {
        "credit"
    } else {
        "debit"
    };
    let balance = cap(&BAL, t, 1, 24);
    let mut amount = cap(&AMT_LAB, t, 1, 24);
    if amount.is_none() {
        for m in MONEY_R.find_iter(t).take(MAX_MATCHES) {
            let before = char_window(t, m.start(), 4, m.start(), 0);
            if before.contains("余额") {
                continue;
            }
            amount = AMOUNT_R.find(m.as_str()).map(|a| a.as_str().to_string());
            break;
        }
    }
    let mut conf = 0;
    if bankn.is_some() {
        conf += 25;
    }
    if amount.is_some() {
        conf += 25;
    }
    if tail.is_some() {
        conf += 20;
    }
    if exp || inc || rep || bill.is_some() {
        conf += 15;
    }
    if sender_ok {
        conf += 10;
    }
    if balance.is_some() {
        conf += 5;
    }
    let mut f = F::new();
    let bank_name = bankn.clone().or_else(|| ctx.sig.clone());
    fset_opt(&mut f, "bank", bank_name.clone(), 32);
    fset_opt(&mut f, "card_tail", tail.clone(), 8);
    fset(&mut f, "card_type", card_type, 8);
    fset(&mut f, "direction", dir, 12);
    fset_opt(&mut f, "amount", amount, 24);
    fset_opt(&mut f, "balance", balance, 24);
    // "于10月1日12:00在某超市消费": the merchant follows the last 在/于/向.
    let merch1 = cap(&MERCH1, t, 1, 64).map(|m| m.rsplit(['在', '于', '向']).next().unwrap_or("").to_string());
    fset_opt(&mut f, "merchant", merch1.filter(|m| m.chars().count() >= 2).or_else(|| cap(&MERCH2, t, 1, 64)), 64);
    fset_opt(
        &mut f,
        "time_text",
        cap(&TIME_TXT1, t, 1, 32).or_else(|| cap(&TIME_TXT2, t, 1, 32)).or_else(|| cap(&TIME_TXT3, t, 1, 32)),
        32,
    );
    fset_opt(&mut f, "bill_amount", bill, 24);
    fset_opt(&mut f, "min_due", mind, 24);
    fset_opt(&mut f, "limit", cap(&LIMIT_RE, t, 1, 24), 24);
    let mut due_ms = None;
    if let Some(c) = due {
        let m: Option<u32> = c.get(1).and_then(|g| g.as_str().parse().ok());
        let d: Option<u32> = c.get(2).and_then(|g| g.as_str().parse().ok());
        if let (Some(m), Some(d)) = (m, d) {
            if let Some(ms) = when::resolve(None, m, d, 0, 0, Dir::Future, ctx.now_ms, ctx.tz) {
                due_ms = Some(ms);
                f.insert("due_date".into(), json!(format!("{m:02}-{d:02}")));
                f.insert("due_ms".into(), json!(ms));
            }
        }
    }
    Some(BankA { f, dir, conf, bank: bank_name, due_ms })
}

regexes! {
    fn force_cards_5;
    LIMIT_RE = x(r"可用额度[:：\s为是]*(?:人民币|RMB|¥|￥)?\s*(AMOUNT)");
}

fn bank_actions(ctx: &Ctx, b: &BankA) -> Vec<Value> {
    let mut a = Vec::new();
    push(&mut a, a_call(hotline_in_body(ctx, &["95", "400", "800"]).as_deref()));
    if b.dir == "bill" {
        if let Some(ms) = b.due_ms {
            let title = format!("{}信用卡还款", b.bank.clone().unwrap_or_default());
            a.push(a_cal("添加还款提醒", &title, ms + 9 * 3_600_000, ms + 10 * 3_600_000, "", ctx.t()));
        }
    }
    push(&mut a, a_url("访问网址", ctx.links.first_safe_url()));
    a
}

pub fn bank(ctx: &Ctx) -> Option<Cand> {
    let b = bank_analyze(ctx)?;
    let a = bank_actions(ctx, &b);
    Some(mk("bank", 65, b.conf, b.dir, b.bank.clone(), b.f, a))
}

pub struct SalRes {
    pub conf: i32,
    pub spans: Vec<(u32, u32)>,
}

/// Salary detection with the amount spans to hide (all MONEY matches, spec 7 / 13-D7).
pub fn salary_scan(ctx: &Ctx) -> Option<SalRes> {
    let t = ctx.t();
    if !ctx.has(&SALW) || !ctx.has(&SALI) {
        return None;
    }
    let money: Vec<(usize, usize)> = MONEY_R.find_iter(t).take(MAX_MATCHES).map(|m| (m.start(), m.end())).collect();
    if money.is_empty() {
        return None;
    }
    let mut conf = 55 + 15;
    if ctx.has(&TAIL) {
        conf += 10;
    }
    if ctx.has(&BANKN) {
        conf += 10;
    }
    if ctx.s.ent {
        conf += 10;
    }
    let conf = conf.min(100);
    let spans = money.iter().map(|&(a, b)| ctx.p.u16_range(a, b)).collect();
    Some(SalRes { conf, spans })
}

pub fn salary(ctx: &Ctx) -> Option<Cand> {
    let sr = salary_scan(ctx)?;
    let t = ctx.t();
    let mut f;
    let mut a;
    if let Some(b) = bank_analyze(ctx) {
        a = bank_actions(ctx, &b);
        f = b.f;
    } else {
        f = F::new();
        a = Vec::new();
        let m = MONEY_R.find(t).and_then(|m| AMOUNT_R.find(m.as_str()).map(|a| a.as_str().to_string()));
        fset_opt(&mut f, "amount", m, 24);
        push(&mut a, a_url("访问网址", ctx.links.first_safe_url()));
    }
    f.insert("direction".into(), json!("income"));
    if let Some(m) = SALW.find(t) {
        fset(&mut f, "salary_word", m.as_str(), 8);
    }
    let title = f.get("bank").and_then(|v| v.as_str()).map(|s| s.to_string()).or_else(|| ctx.sig.clone());
    Some(mk("salary", 70, sr.conf, "income", title, f, a))
}

// ---- carrier ----

regexes! {
    fn force_cards_6;
    CARR = x(r"中国(移动|联通|电信|广电)|(移动|联通|电信|广电)(?:客服|营业厅|通信|公司)");
    CBAL = x(r"(?:当前|账户|您的|话费)?(?:可用)?余额[:：\s为是]*(AMOUNT)\s*元");
    USED = x(r"(?i)(?:已用|已使用|使用|用了)(?:流量)?[:：\s]*([0-9]+(?:\.[0-9]+)?)\s*(KB|MB|GB|M|G)");
    LEFT = x(r"(?i)剩余(?:流量)?[:：\s]*([0-9]+(?:\.[0-9]+)?)\s*(MB|GB|M|G)");
    TOTAL = x(r"(?i)(?:套餐|总)(?:流量)?[:：\s]*([0-9]+(?:\.[0-9]+)?)\s*(GB|MB|G|M)");
    ARREARS = x(r"欠费|已停机|将被停机|即将停机|余额不足|低于[0-9]+元");
    OK_PAY = x(r"(?:充值|缴费|交费)(?:已)?成功|已到账");
    BILLW = x(r"(?:话费)?账单|本月(?:话费|消费)");
    CMKT = x(r"办理|升级|赠送|流量包|优惠|活动|立减|领取");
    PLAN = x(r"套餐[:：\s]*([^，。,\n]{2,24})");
}

fn to_mb(num: &str, unit: &str) -> Option<i64> {
    let v: f64 = num.parse().ok()?;
    let mult = match unit.to_ascii_uppercase().as_str() {
        "GB" | "G" => 1024.0,
        "MB" | "M" => 1.0,
        "KB" => 1.0 / 1024.0,
        _ => return None,
    };
    let r = v * mult;
    if r.is_finite() && (0.0..1e12).contains(&r) {
        Some(r.round() as i64)
    } else {
        None
    }
}

fn carrier_name(s: &str) -> Option<String> {
    let c = CARR.captures(s)?;
    let n = c.get(1).or_else(|| c.get(2))?.as_str();
    Some(format!("中国{n}"))
}

pub fn carrier(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    let sender_ok = matches!(ctx.s.digits.as_str(), "10086" | "10010" | "10000" | "10099" | "1008611")
        || (ctx.s.digits.len() == 5 && ctx.s.digits.starts_with("1001"))
        || ctx.s.digits.starts_with("10655");
    let name = ctx.sig.as_deref().and_then(carrier_name).or_else(|| carrier_name(t));
    if name.is_none() && !sender_ok {
        return None;
    }
    let cbal = cap(&CBAL, t, 1, 24);
    let used = USED.captures(t).and_then(|c| Some((c.get(1)?.as_str().to_string(), c.get(2)?.as_str().to_string())));
    let left = LEFT.captures(t).and_then(|c| Some((c.get(1)?.as_str().to_string(), c.get(2)?.as_str().to_string())));
    let total = TOTAL.captures(t).and_then(|c| Some((c.get(1)?.as_str().to_string(), c.get(2)?.as_str().to_string())));
    let arrears = ctx.has(&ARREARS);
    let ok_pay = ctx.has(&OK_PAY);
    let billw = ctx.has(&BILLW);
    let data = used.is_some() || left.is_some();
    if cbal.is_none() && !data && !arrears && !ok_pay && !billw {
        return None;
    }
    if ctx.has(&CMKT) && cbal.is_none() && !data {
        return None;
    }
    let kinds = [cbal.is_some(), data, arrears, ok_pay, billw].iter().filter(|b| **b).count() as i32;
    let mut conf = 0;
    if name.is_some() {
        conf += 30;
    }
    conf += 30 + ((kinds - 1).max(0) * 10).min(20);
    if sender_ok {
        conf += 10;
    }
    let kind = if data {
        "data"
    } else if arrears {
        "arrears"
    } else if ok_pay {
        "recharge_ok"
    } else if cbal.is_some() {
        "balance"
    } else {
        "bill"
    };
    let mut f = F::new();
    fset_opt(&mut f, "carrier", name.clone(), 16);
    fset(&mut f, "kind", kind, 16);
    fset_opt(&mut f, "balance", cbal.clone(), 24);
    if let Some(m) = MONEY_R.find(t) {
        if kind == "recharge_ok" || kind == "bill" {
            fset_opt(&mut f, "amount", AMOUNT_R.find(m.as_str()).map(|a| a.as_str().to_string()), 24);
        }
    }
    for (key, v) in [("used", &used), ("left", &left), ("total", &total)] {
        if let Some((n, u)) = v {
            fset(&mut f, key, &format!("{n}{u}"), 24);
            if let Some(mb) = to_mb(n, u) {
                f.insert(format!("{key}_mb"), json!(mb));
            }
        }
    }
    fset_opt(&mut f, "plan", cap(&PLAN, t, 1, 24), 24);
    let mut a = Vec::new();
    let label = if kind == "data" { "充流量" } else { "充话费" };
    push(&mut a, a_url(label, ctx.links.first_safe_url()));
    let svc = match name.as_deref() {
        Some("中国移动") => Some("10086"),
        Some("中国联通") => Some("10010"),
        Some("中国电信") => Some("10000"),
        Some("中国广电") => Some("10099"),
        _ => None,
    };
    let body_hot = hotline_in_body(ctx, &["1", "95", "400"]);
    push(&mut a, a_call(body_hot.as_deref().or(svc)));
    Some(mk("carrier", 65, conf, kind, name, f, a))
}

// ---- utility ----

regexes! {
    fn force_cards_7;
    UTIL = x(r"(水费|电费|燃气费|煤气费|天然气费|暖气费|供暖费|物业费)");
    ACCT = x(r"(?:户号|缴费号|用户号|客户号|电表号)[:：\s]*([0-9]{6,20})");
    UACT = x(r"欠费|缴费|交费|应缴|账单|催缴|到期|余额不足|欠");
    UPERIOD = x(r"([0-9]{1,2})月(?:份)?(?:的)?(?:水费|电费|燃气费|煤气费|天然气费|暖气费|供暖费|物业费)");
    UDEAD = x(r"(?:截止|缴费期限|最迟|前)(?:至|到)?\s*(?:[0-9]{4}[-/年])?([0-9]{1,2})[-/月]([0-9]{1,2})[日号]?");
    UDEAD2 = x(r"((?:截止|缴费期限|最迟)?(?:至|到)?\s*(?:[0-9]{4}[-/年])?[0-9]{1,2}[-/月][0-9]{1,2}[日号]?前?)");
    U_PAID = x(r"成功|已缴|已交");
    U_ARR = x(r"欠费|逾期|停电|停水|停气");
}

pub fn utility(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    let item = cap(&UTIL, t, 1, 8)?;
    let acct = cap(&ACCT, t, 1, 24);
    let has_money = ctx.has(&MONEY_R);
    if acct.is_none() && !has_money {
        return None;
    }
    if !ctx.has(&UACT) {
        return None;
    }
    let mut conf = 30;
    if acct.is_some() {
        conf += 25;
    }
    if has_money {
        conf += 20;
    }
    conf += 10;
    if ctx.s.ent {
        conf += 10;
    }
    let status = if ctx.has(&U_PAID) {
        "paid"
    } else if ctx.has(&U_ARR) {
        "arrears"
    } else {
        "notice"
    };
    let mut f = F::new();
    fset(&mut f, "item", &item, 8);
    fset_opt(&mut f, "account_no", acct.clone(), 24);
    if let Some(m) = MONEY_R.find(t) {
        fset_opt(&mut f, "amount", AMOUNT_R.find(m.as_str()).map(|a| a.as_str().to_string()), 24);
    }
    if let Some(p) = cap(&UPERIOD, t, 1, 4) {
        fset(&mut f, "period", &format!("{p}月"), 8);
    }
    fset_opt(&mut f, "deadline", cap(&UDEAD2, t, 1, 24).filter(|s| s.contains(['月', '-', '/'])), 24);
    fset(&mut f, "status", status, 12);
    fset_opt(&mut f, "provider", ctx.sig.clone(), 32);
    let mut a = Vec::new();
    push(&mut a, a_copy("复制户号", acct.as_deref()));
    push(&mut a, a_call(first_phone(ctx, &["landline", "hotline"]).map(|p| p.0).as_deref()));
    push(&mut a, a_url("访问网址", ctx.links.first_safe_url()));
    Some(mk("utility", 65, conf, status, Some(item), f, a))
}

// ---- missed call ----

regexes! {
    fn force_cards_8;
    MISSED = x(r"来电提醒|未接来电|漏接|呼叫提醒|来电通知");
    CNT = x(r"([0-9]{1,3})\s*次");
    OWN = x(r"关机|无法接通|不在服务区|停机|占线|拒接|未接听|通话中");
    CALL_TIME = x(r"([0-9]{1,2}月[0-9]{1,2}[日号]?\s*[0-9]{1,2}[:：][0-9]{2})");
}

pub fn missed_call(ctx: &Ctx) -> Option<Cand> {
    let t = ctx.t();
    if !ctx.has(&MISSED) {
        return None;
    }
    let (caller, _) = first_phone(ctx, &["mobile", "landline"])?;
    let mut conf = 70;
    if ctx.s.ent {
        conf += 10;
    }
    let times: Vec<String> = CALL_TIME.captures_iter(t).take(4).filter_map(|c| c.get(1)).map(|m| clean(m.as_str(), 32)).collect();
    let tms = when::times(t);
    if !times.is_empty() || !tms.is_empty() {
        conf += 10;
    }
    let cnt = cap(&CNT, t, 1, 4);
    if cnt.is_some() {
        conf += 10;
    }
    let mut f = F::new();
    fset(&mut f, "caller", &caller, 24);
    if let Some(first) = times.first() {
        fset(&mut f, "call_time_text", first, 32);
    } else if let Some(&(a, b, _, _)) = tms.first() {
        fset(&mut f, "call_time_text", t.get(a..b).unwrap_or(""), 32);
    }
    if let Some(second) = times.get(1) {
        fset(&mut f, "last_time_text", second, 32);
    }
    if let Some(c) = &cnt {
        if let Ok(n) = c.parse::<u32>() {
            f.insert("count".into(), json!(n));
        }
    }
    fset_opt(&mut f, "own_state", cap(&OWN, t, 0, 16), 16);
    let mut a = Vec::new();
    push(&mut a, a_call(Some(&caller)));
    push(&mut a, a_sms(Some(&caller)));
    Some(mk("missed_call", 70, conf, "missed", None, f, a))
}

// ---- generic code text ----

regexes! {
    fn force_cards_9;
    LABELCODE = x(r"(取餐码|取票码|取货码|提货码|兑换码|券码|核销码|预订码|预约码|消费码|团购码|自提码|领取码)[:：\s为是]*([A-Za-z0-9]{4,12})");
}

pub fn code_text(ctx: &Ctx) -> Option<Cand> {
    let c = LABELCODE.captures(ctx.t())?;
    let label = c.get(1)?.as_str();
    let code = c.get(2)?.as_str();
    let mut conf = 70;
    if ctx.s.ent {
        conf += 10;
    }
    if ctx.sig.is_some() {
        conf += 10;
    }
    let mut f = F::new();
    fset(&mut f, "label", label, 8);
    fset(&mut f, "code", code, 16);
    let mut a = Vec::new();
    push(&mut a, a_copy(&format!("复制{label}"), Some(code)));
    Some(mk("code_text", 70, conf, "code", ctx.sig.clone(), f, a))
}

/// All candidates in tie-break priority order (spec 5.5).
pub fn all(ctx: &Ctx) -> Vec<Cand> {
    let mut v = Vec::new();
    let sal = salary(ctx);
    let has_sal = sal.is_some();
    for c in [
        verification(ctx),
        sal,
        missed_call(ctx),
        train(ctx),
        flight(ctx),
        express(ctx),
        carrier(ctx),
        utility(ctx),
        if has_sal { None } else { bank(ctx) },
        code_text(ctx),
    ]
    .into_iter()
    .flatten()
    {
        v.push(c);
    }
    v
}
