//! Sample table (spec 5.14) and fuzz / boundary tests.

use super::*;
use serde_json::Value;
use std::time::Instant;

const TZ: i32 = 480;

fn now() -> i64 {
    when::to_ms(2026, 10, 1, 8, 0, TZ)
}

fn run(sender: &str, body: &str) -> Value {
    run_f(sender, body, 0)
}

fn run_f(sender: &str, body: &str, flags: u32) -> Value {
    let s = parse_to_string(&Input { sender, body, now_ms: now(), tz_offset_min: TZ, flags });
    serde_json::from_str(&s).unwrap_or_else(|e| panic!("invalid JSON ({e}) for {s}"))
}

enum E {
    S(&'static str),
    Abs,
    Ge(i64),
    Le(i64),
    Has(&'static str),
    B(bool),
    N(i64),
}
use E::*;

struct Sample {
    id: &'static str,
    sender: &'static str,
    body: String,
    exp: Vec<(&'static str, E)>,
}

fn s(id: &'static str, sender: &'static str, body: &str, exp: Vec<(&'static str, E)>) -> Sample {
    Sample { id, sender, body: body.to_string(), exp }
}

fn show(v: &Value) -> String {
    match v {
        Value::String(s) => s.clone(),
        other => other.to_string(),
    }
}

fn check(sm: &Sample, v: &Value) -> Vec<String> {
    let mut errs = Vec::new();
    for (path, e) in &sm.exp {
        let got = v.pointer(path);
        let ok = match (e, got) {
            (Abs, g) => g.is_none() || g == Some(&Value::Null),
            (_, None) => false,
            (S(x), Some(g)) => show(g) == *x,
            (Has(x), Some(g)) => show(g).contains(x),
            (Ge(n), Some(g)) => g.as_i64().is_some_and(|k| k >= *n),
            (Le(n), Some(g)) => g.as_i64().is_some_and(|k| k <= *n),
            (N(n), Some(g)) => g.as_i64() == Some(*n),
            (B(b), Some(g)) => g.as_bool() == Some(*b),
        };
        if !ok {
            errs.push(format!("{}: {} expected {} got {:?}", sm.id, path, describe(e), got));
        }
    }
    errs
}

fn describe(e: &E) -> String {
    match e {
        S(x) => format!("= {x}"),
        Abs => "absent".into(),
        Ge(n) => format!(">= {n}"),
        Le(n) => format!("<= {n}"),
        Has(x) => format!("contains {x}"),
        B(b) => format!("= {b}"),
        N(n) => format!("= {n}"),
    }
}

fn samples() -> Vec<Sample> {
    vec![
        // ---- verification codes ----
        s("V1", "106900001", "【某平台】您的验证码是123456，5分钟内有效，请勿泄露给他人。",
          vec![("/code/value", S("123456")), ("/code/conf", Ge(90)), ("/code/validity_min", N(5)), ("/card/type", S("verification")), ("/sig", S("某平台"))]),
        s("V2", "95588", "您的动态密码为 847362，请在页面输入。【某银行】",
          vec![("/code/value", S("847362")), ("/code/label", S("动态密码"))]),
        s("V3", "106900002", "【示例】验证码：4821，用于登录，10分钟内有效",
          vec![("/code/value", S("4821")), ("/code/purpose", S("login")), ("/code/validity_min", N(10))]),
        s("V4", "ExampleCo", "Your code is 556677. Do not share it.",
          vec![("/code/value", S("556677")), ("/code/label", S("验证码")), ("/sender/cls", S("alpha"))]),
        s("V5", "106900003", "123456是您的验证码，切勿告诉他人", vec![("/code/value", S("123456")), ("/code/s", N(0)), ("/code/e", N(6))]),
        s("V6", "106900004", "【某网】G-482913是您的谷歌验证码", vec![("/code/value", S("482913"))]),
        s("V7", "106900005", "您的验证码为 A7K93Q，有效期5分钟", vec![("/code/value", S("A7K93Q"))]),
        s("V8", "106900006", "验证码 123-456，勿转发", vec![("/code/value", S("123456")), ("/code/s", N(4)), ("/code/e", N(11))]),
        s("V9", "95588", "【某银行】您尾号1234的卡消费支出38.00元，如非本人操作请致电95588。",
          vec![("/code", Abs), ("/card/type", S("bank")), ("/card/f/amount", S("38.00")), ("/card/f/card_tail", S("1234")), ("/card/f/direction", S("expense"))]),
        s("V10", "106900007", "【某商城】无需验证码，点击链接直接登录 http://a.example.cn/x", vec![("/code", Abs)]),
        s("V11", "106900008", "客服电话10086，验证码请勿透露", vec![("/code", Abs)]),
        s("V12", "106900009", "您的验证码已发送，请于2024年10月1日前使用", vec![("/code", Abs)]),
        s("V13", "106900010", "【某平台】验证码 123456，如非本人操作请联系客服 400123456", vec![("/code/value", S("123456"))]),
        s("V14", "106900011", "您的验证码是123456和654321", vec![("/code/value", S("123456"))]),
        s("V15", "13800138000", "验证码 889900", vec![("/code/value", S("889900")), ("/code/conf", Le(85)), ("/sender/cls", S("person"))]),
        // ---- express ----
        s("E1", "10690000", "【菜鸟驿站】您的包裹已到幸福小区东门驿站，取件码3-2-1234，请于18:00前取走",
          vec![("/card/type", S("express")), ("/card/sub", S("pickup")), ("/card/f/pickup_code", S("3-2-1234")), ("/card/f/address", S("幸福小区东门驿站")),
               ("/card/f/deadline", S("18:00前")), ("/card/conf", Ge(85)), ("/card/title", S("菜鸟驿站")), ("/card/f/state_text", S("待取件")),
               ("/card/act/0/id", S("copy")), ("/card/act/0/label", S("复制取件码")), ("/card/act/1/id", S("geo"))]),
        s("E2", "10690001", "【顺丰速运】您的快递SF1234567890123正在派送，派送员13800138000",
          vec![("/card/type", S("express")), ("/card/sub", S("sending")), ("/card/f/tracking_no", S("SF1234567890123")), ("/card/f/phone", S("13800138000")), ("/card/f/phone_kind", S("courier"))]),
        s("E3", "10690002", "您的快递已由本人签收，运单号：731234567890123，感谢使用中通快递",
          vec![("/card/type", S("express")), ("/card/sub", S("signed")), ("/card/f/tracking_no", S("731234567890123")), ("/card/f/company", S("中通快递"))]),
        s("E4", "10690003", "【丰巢】取件码：A1234 请凭码取件", vec![("/card/type", S("express")), ("/card/sub", S("pickup")), ("/card/f/pickup_code", S("A1234"))]),
        s("E5", "13800138000", "我寄了快递，单号SF1234567890123", vec![("/card", Abs)]),
        // ---- flight ----
        s("F1", "10690010", "【某航空】您预订的MU5301航班，北京首都T2-上海虹桥T2，10月1日08:30起飞，登机口：B12，座位：23A",
          vec![("/card/type", S("flight")), ("/card/f/flight_no", S("MU5301")), ("/card/f/depart_city", S("北京首都")), ("/card/f/arrive_city", S("上海虹桥")),
               ("/card/f/terminal", S("T2")), ("/card/f/depart_time", S("08:30")), ("/card/f/depart_date", S("2026-10-01")), ("/card/f/gate", S("B12")), ("/card/f/seat", S("23A")),
               ("/card/conf", Ge(85)), ("/card/f/airline", S("东航"))]),
        s("F2", "10690011", "您的航班MU5301因故取消，请点击 http://t.cn/AbCd 办理改签退款",
          vec![("/card/type", S("flight")), ("/card/f/state", S("cancel")), ("/card/warn", S("fraud_flight")), ("/spans/0/k", S("url")), ("/spans/0/warn", B(true))]),
        s("F3", "95530", "航班CA1234延误，预计10:40起飞，详询95583", vec![("/card/type", S("flight")), ("/card/f/state", S("delay")), ("/card/warn", Abs)]),
        // ---- train ----
        s("T1", "12306", "【铁路12306】订单EC12345678，您已购10月1日G1234次列车，北京南站-上海虹桥站，09:30开，二等座12车05A号，检票口12B",
          vec![("/card/type", S("train")), ("/card/f/train_no", S("G1234")), ("/card/f/depart_station", S("北京南站")), ("/card/f/arrive_station", S("上海虹桥站")),
               ("/card/f/depart_time", S("09:30")), ("/card/f/seat_class", S("二等座")), ("/card/f/carriage", S("12")), ("/card/f/seat_no", S("05A")),
               ("/card/f/gate", S("12B")), ("/card/f/order_no", S("EC12345678")), ("/card/f/depart_ms", N(when::to_ms(2026, 10, 1, 9, 30, TZ)))]),
        s("T2", "12306", "订单EC12345678，请在30分钟内支付", vec![("/card", Abs)]),
        // ---- bank ----
        s("B1", "95588", "【某银行】您尾号1234的储蓄卡于10月1日09:30存入人民币12,000.00元，余额15,320.50元",
          vec![("/card/type", S("bank")), ("/card/f/direction", S("income")), ("/card/f/amount", S("12,000.00")), ("/card/f/balance", S("15,320.50")),
               ("/card/f/time_text", Has("10月1日")), ("/card/f/card_type", S("debit"))]),
        s("B2", "95588", "【某银行】信用卡尾号1234本期账单应还4,200.00元，最低还款额500.00元，到期还款日为10月25日",
          vec![("/card/type", S("bank")), ("/card/f/direction", S("bill")), ("/card/f/bill_amount", S("4,200.00")), ("/card/f/min_due", S("500.00")),
               ("/card/f/due_date", S("10-25")), ("/card/f/due_ms", N(when::to_ms(2026, 10, 25, 0, 0, TZ))), ("/card/f/card_type", S("credit")), ("/card/act/0/id", S("calendar")), ("/card/act/0/a/begin", N(when::to_ms(2026, 10, 25, 9, 0, TZ)))]),
        s("B3", "95588", "【某银行】办理信用卡分期享立减，详情 http://b.example.cn", vec![("/card", Abs)]),
        // ---- salary ----
        s("S1", "95588", "【某银行】您尾号1234的账户于10月1日代发工资入账人民币12,000.00元，余额¥15,320.50",
          vec![("/salary/conf", Ge(90)), ("/card/type", S("salary")), ("/salary/spans/0/0", N(27)), ("/salary/spans/0/1", N(40)), ("/salary/spans/1/0", N(43))]),
        s("S2", "10690020", "【某公司】您的9月工资8000元已发放", vec![("/salary/conf", Ge(70)), ("/salary/spans/0/0", N(11)), ("/salary/spans/0/1", N(16)), ("/salary/spans/1", Abs), ("/card/type", S("salary"))]),
        // ---- carrier ----
        s("C1", "10086", "【中国移动】您的话费余额为35.20元，本月已使用流量3.5GB，剩余6.5GB",
          vec![("/card/type", S("carrier")), ("/card/f/kind", S("data")), ("/card/f/used_mb", N(3584)), ("/card/f/left_mb", N(6656)), ("/card/f/balance", S("35.20")), ("/card/f/carrier", S("中国移动"))]),
        s("C2", "10086", "【中国移动】您的话费余额不足10元，请及时充值", vec![("/card/type", S("carrier")), ("/card/f/kind", S("arrears"))]),
        s("C3", "10086", "【中国移动】办理新套餐赠流量包，回复TD退订", vec![("/card", Abs), ("/td/cmd", S("TD")), ("/td/block_ok", B(true))]),
        // ---- utility, missed call, code text ----
        s("U1", "95598", "您的户号1234567890本月电费应缴128.50元，请于10月15日前缴费",
          vec![("/card/type", S("utility")), ("/card/f/item", S("电费")), ("/card/f/account_no", S("1234567890")), ("/card/f/amount", S("128.50")), ("/card/f/status", S("notice"))]),
        s("M1", "10086", "【来电提醒】您的手机在10月1日 08:12 无法接通，期间有1个号码来电：13800138000(1次)",
          vec![("/card/type", S("missed_call")), ("/card/f/caller", S("13800138000")), ("/card/f/count", N(1)), ("/card/f/own_state", S("无法接通"))]),
        s("K1", "10690030", "【某茶饮】您的取餐码：A0238，请到柜台领取", vec![("/card/type", S("code_text")), ("/card/f/label", S("取餐码")), ("/card/f/code", S("A0238"))]),
        // ---- unsubscribe ----
        s("D1", "10690040", "【某商城】会员日5折，回复TD退订", vec![("/card", Abs), ("/td/cmd", S("TD")), ("/td/block_ok", B(true)), ("/td/conf", Ge(85))]),
        s("D2", "10690041", "【某快递】您的包裹已签收。回复T退订", vec![("/card/type", S("express")), ("/card/sub", S("signed")), ("/td/cmd", S("T")), ("/td/block_ok", B(false))]),
        s("D3", "10690042", "回复验证码退订", vec![("/td", Abs)]),
        // ---- adversarial (X*) ----
        s("X1", "10690050", &"a".repeat(4096), vec![("/code", Abs), ("/card", Abs), ("/td", Abs), ("/salary", Abs), ("/trunc", B(false))]),
        s("X2", "10690051", &"验证码".repeat(1300), vec![("/code", Abs), ("/card", Abs)]),
        s("X3", "10690052", &"1".repeat(5000), vec![("/trunc", B(true)), ("/code", Abs), ("/card", Abs)]),
        s("X4", "10690053", &"【".repeat(2000), vec![("/v", N(1)), ("/sig", Abs)]),
        s("X5", "10690054", "验\u{200b}证码是123456", vec![("/code/value", S("123456")), ("/code/s", N(5)), ("/code/e", N(11))]),
        s("X6", "10690055", "验证码：１２３４５６", vec![("/code/value", S("123456")), ("/code/s", N(4)), ("/code/e", N(10))]),
        // ---- extra coverage ----
        s("N1", "10690060", "【某平台】验证码：1234，请勿泄露。如需帮助请拨打 http://x.example.com/help",
          vec![("/code/value", S("1234")), ("/spans/0/k", S("code"))]),
        s("N2", "+14155550100", "Your verification code is 998877", vec![("/code/value", S("998877")), ("/sender/cls", S("intl"))]),
        s("N3", "10690061", "您的验证码是123456，请在支付金额1234.00元时输入", vec![("/code/value", S("123456"))]),
        s("N4", "10690062", "【某平台】用于修改密码的验证码为 7788，15分钟内有效", vec![("/code/value", S("7788")), ("/code/purpose", S("change_pw")), ("/code/validity_min", N(15))]),
        s("N5", "10690063", "您好，这是一条普通的通知短信，没有任何特殊内容。", vec![("/code", Abs), ("/card", Abs), ("/td", Abs), ("/salary", Abs)]),
        s("N6", "10690064", "【某航空】MU5301 航班已改签，请登录 http://192.168.1.1/flight 核实，客服 4001234567",
          vec![("/card/type", S("flight")), ("/card/f/state", S("change")), ("/card/warn", S("fraud_flight"))]),
        s("N7", "10690065", "【某物业】您的物业费已缴费成功，户号 12345678，金额 300元", vec![("/card/type", S("utility")), ("/card/f/status", S("paid"))]),
        s("N8", "10010", "【中国联通】您的话费余额为8.00元，已欠费，请及时充值 http://u.example.cn", vec![("/card/type", S("carrier")), ("/card/f/kind", S("arrears")), ("/card/act/0/id", S("url"))]),
        s("N9", "10690066", "【某食堂】您的取餐码：B77C，请凭码领取。回复N退订", vec![("/card/type", S("code_text")), ("/td/cmd", S("N"))]),
        s("N10", "95555", "【某银行】您尾号8888的信用卡于10月1日12:00在某超市消费支出88.50元", vec![("/card/type", S("bank")), ("/card/f/merchant", S("某超市")), ("/card/f/card_type", S("credit"))]),
        s("N11", "10690067", "您的快递已被门卫代收，运单号 YT1234567890123，派件员 021-12345678", vec![("/card/type", S("express"))]),
        s("N12", "10690068", "\u{3000}验证码：１２３４５６ \n请勿泄露", vec![("/code/value", S("123456"))]),
        s("EMPTY", "", "", vec![("/v", N(1))]),
        s("TM", "95588", "【某银行】您尾号1234的储蓄卡于10月1日09:30存入人民币12,000.00元", vec![("/card/f/depart_ms", Abs)]),
        s("TS", "10690099", "x", vec![("/v", N(1)), ("/sender/cls", S("service"))]),
    ]
}

#[test]
fn regexes_all_compile() {
    assert!(super::all_regexes_compile());
}

#[test]
fn sample_table() {
    let all = samples();
    assert!(all.len() >= 50, "need at least 50 samples, have {}", all.len());
    let mut errs = Vec::new();
    for sm in &all {
        let t = Instant::now();
        let v = run(sm.sender, &sm.body);
        let el = t.elapsed().as_millis();
        if el > 50 {
            errs.push(format!("{}: took {el} ms", sm.id));
        }
        errs.extend(check(sm, &v));
    }
    assert!(errs.is_empty(), "{} failures out of {}:\n{}", errs.len(), all.len(), errs.join("\n"));
    println!("{} samples passed", all.len());
}

#[test]
fn offsets_are_utf16_of_original() {
    // Emoji (2 UTF-16 units) before the code.
    let body = "😀验证码：123456";
    let v = run("10690000", body);
    let (s, e) = (v["code"]["s"].as_u64().unwrap_or(0) as usize, v["code"]["e"].as_u64().unwrap_or(0) as usize);
    let units: Vec<u16> = body.encode_utf16().collect();
    assert_eq!(String::from_utf16_lossy(&units[s..e]), "123456");
}

#[test]
fn crlf_and_formfeed() {
    let v = run("10690000", "验证码\r\n123456\x0c");
    // A newline between trigger and token is a sentence break only for punctuation; value must still be found
    // or cleanly absent, never a wrong value.
    if let Some(c) = v.get("code") {
        assert_eq!(c["value"], "123456");
    }
}

#[test]
fn truncation_is_on_char_boundary() {
    let body = "验".repeat(2000); // 6000 bytes
    let v = run("10690000", &body);
    assert_eq!(v["trunc"], true);
    let v = run("1".repeat(200).as_str(), "x");
    assert_eq!(v["v"], 1);
}

#[test]
fn flags_notify_and_filter() {
    let body = "【某银行】您尾号1234的账户于10月1日代发工资入账人民币12,000.00元，验证码123456 回复TD退订";
    let n = run_f("95588", body, FLAG_NOTIFY);
    assert!(n.get("salary").is_some());
    assert!(n.get("card").is_none() && n.get("spans").is_none() && n.get("td").is_none());
    let f = run_f("95588", body, FLAG_FILTER);
    assert!(f.get("td").is_some());
    assert!(f["card"].get("act").is_none());
    assert!(f.get("spans").is_none());
}

#[test]
fn invalid_utf8_is_lossy() {
    let mut body = "验证码是123456".as_bytes().to_vec();
    body.extend_from_slice(&[0xff, 0xfe, 0xc0, 0x80, 0xe4, 0xb8]);
    let s = parse_bytes(b"1069\xff0000", &body, now(), TZ, 0);
    let v: Value = serde_json::from_str(&s).expect("valid json");
    assert_eq!(v["code"]["value"], "123456");
    let s = parse_bytes(&[0xff; 10_000], &[0xff; 10_000], now(), TZ, 0);
    let v: Value = serde_json::from_str(&s).expect("valid json");
    assert_eq!(v["trunc"], true);
}

fn adversarial() -> Vec<(String, String)> {
    let mut v: Vec<(String, String)> = Vec::new();
    let senders = ["10690000", "13800138000", "ExampleCo", "+4415550100", ""];
    let bodies: Vec<String> = vec![
        "a".repeat(4096),
        "1".repeat(4096),
        "1".repeat(5000),
        "验证码".repeat(1300),
        "(".repeat(4000),
        "【".repeat(2000),
        "【a】".repeat(1000),
        "http://".repeat(600),
        "www.a.b/".repeat(500),
        "13800138000".repeat(300),
        "13800138000,".repeat(300),
        "验证码 123456 ".repeat(300),
        "回复TD退订 ".repeat(400),
        "取件码".repeat(1300),
        "¥1,234.56元 ".repeat(300),
        "尾号1234 消费 ".repeat(300),
        "SF1234567890123 ".repeat(250),
        "G1234 北京站-上海站 ".repeat(200),
        "MU5301 航班 起飞 08:30 ".repeat(150),
        "\u{200b}".repeat(4000),
        "１２３４５６".repeat(500),
        "\r\n\r\n".repeat(1000),
        "😀".repeat(1500),
        "月日年".repeat(1300),
        "99999999999999999999月99日".repeat(100),
        "-".repeat(4000),
        "9".repeat(2000) + "验证码",
    ];
    for s in senders {
        for b in &bodies {
            v.push((s.to_string(), b.clone()));
        }
    }
    v
}

#[test]
fn adversarial_inputs_are_fast_and_valid() {
    for (i, (s, b)) in adversarial().iter().enumerate() {
        for flags in [0u32, FLAG_NOTIFY, FLAG_FILTER] {
            let t = Instant::now();
            let out = parse_to_string(&Input { sender: s, body: b, now_ms: now(), tz_offset_min: TZ, flags });
            let el = t.elapsed().as_millis();
            assert!(el < 200, "case {i} flags {flags}: {el} ms");
            assert!(out.len() <= MAX_JSON_BYTES);
            let v: Value = serde_json::from_str(&out).unwrap_or_else(|e| panic!("case {i}: bad json {e}"));
            assert_eq!(v["v"], 1, "case {i}");
            if let Some(sp) = v.get("spans").and_then(|s| s.as_array()) {
                assert!(sp.len() <= 64);
            }
            if let Some(a) = v.pointer("/card/act").and_then(|a| a.as_array()) {
                assert!(a.len() <= 6);
            }
        }
    }
}

#[test]
fn many_keywords_in_body() {
    // Body with thousands of keyword hits and 500 offered keywords (cap 200).
    let kws: Vec<String> = (0..500).map(|i| format!("kw{i}x")).collect();
    let n = set_keywords(&kws);
    assert_eq!(n, 200);
    let body = "kw7x ".repeat(2000);
    assert_eq!(match_keyword(&body).as_deref(), Some("kw7x"));
    assert_eq!(match_keyword("nothing here"), None);
    // case-insensitive, full-width normalized, long / empty keywords dropped
    let n = set_keywords(&["  优惠  ", "ABC", "x".repeat(33).as_str(), "", "abc", &"汉".repeat(40)]);
    assert_eq!(n, 2);
    assert_eq!(match_keyword("hello aBc").as_deref(), Some("ABC"));
    assert_eq!(match_keyword("ＡＢＣ"), Some("ABC".to_string()));
    assert_eq!(match_keyword("限时优惠").as_deref(), Some("优惠"));
    assert_eq!(set_keywords::<&str>(&[]), 0);
    assert_eq!(match_keyword("优惠"), None);
}

#[test]
fn many_keywords_each_giant_body() {
    let kws: Vec<String> = (0..200).map(|i| format!("{i}{}", "关".repeat(10))).collect();
    set_keywords(&kws);
    let body = "关".repeat(5000);
    let t = Instant::now();
    assert!(match_keyword(&body).is_none());
    assert!(t.elapsed().as_millis() < 200);
    set_keywords::<&str>(&[]);
}

#[test]
fn all_digit_inputs() {
    for n in [1usize, 3, 4, 8, 9, 11, 4096, 6000] {
        let body = "7".repeat(n);
        let v = run("10690000", &body);
        assert!(v.get("code").is_none(), "n={n}");
        let body = format!("验证码{}", "7".repeat(n));
        let v = run("10690000", &body);
        let ok = (4..=8).contains(&n);
        assert_eq!(v.get("code").is_some(), ok, "n={n}");
    }
}

#[test]
fn date_math() {
    assert_eq!(when::days_from_civil(1970, 1, 1), 0);
    assert_eq!(when::civil_from_days(0), (1970, 1, 1));
    assert_eq!(when::local_ymd(when::to_ms(2024, 2, 29, 23, 59, 480), 480), (2024, 2, 29));
    assert!(when::valid(2024, 2, 29) && !when::valid(2025, 2, 29) && !when::valid(2026, 4, 31));
    // year-less past date rolls back, far-future date rolls forward
    let n = now();
    let past = when::resolve(None, 12, 31, 10, 0, when::Dir::Past, n, TZ).unwrap_or(0);
    assert!(past < n);
    let fut = when::resolve(None, 1, 2, 10, 0, when::Dir::Future, n, TZ).unwrap_or(0);
    assert!(fut > n);
    assert!(when::resolve(None, 2, 30, 10, 0, when::Dir::Future, n, TZ).is_none());
    assert!(when::resolve(Some(2026), 1, 1, 24, 0, when::Dir::Future, n, TZ).is_none());
}

#[test]
fn salary_hidden_spans_do_not_overlap_code() {
    let v = run("95588", "【某银行】代发工资入账人民币8,000.00元 验证码123456");
    let spans = v["spans"].as_array().cloned().unwrap_or_default();
    for (i, a) in spans.iter().enumerate() {
        for b in spans.iter().skip(i + 1) {
            let (as_, ae, bs, be) = (a["s"].as_u64(), a["e"].as_u64(), b["s"].as_u64(), b["e"].as_u64());
            assert!(ae <= bs || be <= as_, "overlap {a} {b}");
        }
    }
}
