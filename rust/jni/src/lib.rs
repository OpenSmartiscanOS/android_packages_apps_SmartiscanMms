//! JNI shell of smartiscan_smsparse for `org.smartiscan.mms.parse.SmsParse` (spec 5.2.3).
//!
//! Static registration, no JNI_OnLoad. Nothing here throws into Java: every failure returns the empty string
//! or null. The Kotlin wrapper limits the input to 4096 chars before calling; Rust truncates by bytes again.

use jni::objects::{JClass, JObject, JObjectArray, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use smartiscan_smsparse as sp;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

const MAX_KEYWORD_ARRAY: jint = 400;

fn read(env: &mut JNIEnv, s: &JString) -> Option<String> {
    if s.as_raw().is_null() {
        return None;
    }
    match env.get_string(s) {
        Ok(js) => Some(String::from(js)),
        Err(_) => {
            let _ = env.exception_clear();
            None
        }
    }
}

fn to_jstring(env: &mut JNIEnv, s: &str) -> jstring {
    match env.new_string(s) {
        Ok(j) => j.into_raw(),
        Err(_) => {
            let _ = env.exception_clear();
            ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_org_smartiscan_mms_parse_SmsParse_nativeParse<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    sender: JString<'l>,
    body: JString<'l>,
    now_ms: jlong,
    tz_offset_min: jint,
    flags: jint,
) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| {
        let sender = read(&mut env, &sender).unwrap_or_default();
        let body = read(&mut env, &body)?;
        let input = sp::Input { sender: &sender, body: &body, now_ms, tz_offset_min, flags: flags as u32 };
        Some(sp::parse_to_string(&input))
    }));
    match r {
        Ok(Some(s)) => to_jstring(&mut env, &s),
        _ => to_jstring(&mut env, ""),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_smartiscan_mms_parse_SmsParse_nativeSetKeywords<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    keywords: JObjectArray<'l>,
) -> jint {
    let r = catch_unwind(AssertUnwindSafe(|| {
        let mut list: Vec<String> = Vec::new();
        if !keywords.as_raw().is_null() {
            let n = env.get_array_length(&keywords).unwrap_or(0).clamp(0, MAX_KEYWORD_ARRAY);
            for i in 0..n {
                let Ok(o) = env.get_object_array_element(&keywords, i) else {
                    let _ = env.exception_clear();
                    continue;
                };
                let js = JString::from(o);
                if let Some(s) = read(&mut env, &js) {
                    list.push(s);
                }
                let _ = env.delete_local_ref(JObject::from(js));
            }
        }
        sp::set_keywords(&list) as jint
    }));
    r.unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_org_smartiscan_mms_parse_SmsParse_nativeMatchKeyword<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    body: JString<'l>,
) -> jstring {
    let r = catch_unwind(AssertUnwindSafe(|| {
        let body = read(&mut env, &body)?;
        sp::match_keyword(&body)
    }));
    match r {
        Ok(Some(k)) => to_jstring(&mut env, &k),
        _ => ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_org_smartiscan_mms_parse_SmsParse_nativeVersion<'l>(_env: JNIEnv<'l>, _class: JClass<'l>) -> jint {
    sp::PARSE_VERSION as jint
}
