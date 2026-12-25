use adblock::{lists::FilterSet, Engine};
use adblock::{lists::ParseOptions, resources::PermissionMask};
use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jint, jintArray, JNI_TRUE},
    JNIEnv,
};
use std::cell::RefCell;

// Each Java AdBlockNative owns one dedicated thread for its entire lifetime.
enum State {
    Empty,
    Building(FilterSet, bool),
    Ready(Engine),
}

thread_local! {
    static ENGINE: RefCell<State> = const { RefCell::new(State::Empty) };
}

fn run<T: Default>(mut env: JNIEnv, op: impl FnOnce(&mut JNIEnv) -> Result<T, String>) -> T {
    match std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| op(&mut env))) {
        Ok(Ok(value)) => value,
        result => {
            let message = match result {
                Ok(Err(message)) => message,
                _ => "Rust engine panicked".to_owned(),
            };
            if !env.exception_check().unwrap_or(true) {
                let _ = env.throw_new("java/lang/IllegalStateException", message);
            }
            T::default()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_begin(
    env: JNIEnv,
    _: JClass,
    diagnostic: jboolean,
) {
    run(env, |_| {
        ENGINE.with_borrow_mut(|state| {
            if !matches!(state, State::Empty) {
                return Err("engine already initialized".into());
            }
            *state = State::Building(FilterSet::new(diagnostic == JNI_TRUE), false);
            Ok(())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_add(
    env: JNIEnv,
    _: JClass,
    bytes: JByteArray,
    trusted: jboolean,
) {
    run(env, |env| {
        let mut text = String::from_utf8(env.convert_byte_array(bytes).map_err(|e| e.to_string())?)
            .map_err(|e| e.to_string())?;
        ENGINE.with_borrow_mut(|state| {
            let State::Building(lists, has_csp) = state else {
                return Err("engine is not building".into());
            };
            let mut options = ParseOptions::default();
            options.permissions = PermissionMask::from_bits(u8::from(trusted == JNI_TRUE));
            *has_csp |= crate::normalize_csp(&mut text, options);
            lists.add_filter_list(text, options);
            Ok(())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_compile(
    env: JNIEnv,
    _: JClass,
) -> jintArray {
    run(env, |env| {
        ENGINE.with_borrow_mut(|state| {
            if !matches!(state, State::Building(..)) {
                return Err("engine is not building".into());
            }
            if let State::Building(lists, has_csp) = std::mem::replace(state, State::Empty) {
                let engine = crate::from_filters(lists);
                let counts = engine
                    .get_debug_info()
                    .source_info
                    .iter()
                    .flat_map(|s| {
                        [
                            s.network_filter_count as i32,
                            s.cosmetic_filter_count as i32,
                        ]
                    })
                    .chain(std::iter::once(i32::from(has_csp)))
                    .collect::<Vec<_>>();
                let array = env
                    .new_int_array(counts.len() as jint)
                    .map_err(|e| e.to_string())?;
                env.set_int_array_region(&array, 0, &counts)
                    .map_err(|e| e.to_string())?;
                *state = State::Ready(engine);
                return Ok(array.into_raw());
            }
            Err("engine is not building".into())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_check(
    env: JNIEnv,
    _: JClass,
    url: JString,
    source: JString,
    kind: JString,
    method: JString,
) -> jni::sys::jstring {
    run(env, |env| {
        let mut string = |s: &JString| {
            env.get_string(s)
                .map(String::from)
                .map_err(|e| e.to_string())
        };
        let (url, source, kind, method) = (
            string(&url)?,
            string(&source)?,
            string(&kind)?,
            string(&method)?,
        );
        ENGINE.with_borrow(|state| {
            let State::Ready(engine) = state else {
                return Err("engine is not ready".into());
            };
            match crate::decision_if_matched(engine, &url, &source, &kind, &method)
                .map_err(|e| format!("invalid request: {e:?}"))?
            {
                None => Ok(std::ptr::null_mut()),
                Some(result) => env
                    .new_string(result.to_string())
                    .map(|s| s.into_raw())
                    .map_err(|e| e.to_string()),
            }
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_programs(
    env: JNIEnv,
    _: JClass,
    url: JString,
) -> jni::sys::jstring {
    run(env, |env| {
        let url: String = env.get_string(&url).map_err(|e| e.to_string())?.into();
        ENGINE.with_borrow(|state| {
            let State::Ready(engine) = state else {
                return Err("engine is not ready".into());
            };
            env.new_string(
                serde_json::json!({"MAIN": engine.url_cosmetic_resources(&url).injected_script})
                    .to_string(),
            )
            .map(|s| s.into_raw())
            .map_err(|e| e.to_string())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_validateRule(
    env: JNIEnv,
    _: JClass,
    rule: JString,
) {
    use adblock::{
        filters::cosmetic::CosmeticFilterMask,
        lists::{parse_filter, ParsedLine},
    };
    run(env, |env| {
        let rule: String = env.get_string(&rule).map_err(|e| e.to_string())?.into();
        match parse_filter(&rule, false, Default::default()) {
            Ok(ParsedLine::Cosmetic(filter))
                if filter.action.is_none()
                    && !filter.mask.contains(CosmeticFilterMask::SCRIPT_INJECT)
                    && filter.plain_css_selector().is_some() =>
            {
                Ok(())
            }
            _ => Err("Expected a declarative hiding selector".into()),
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_pagePlan(
    env: JNIEnv,
    _: JClass,
    url: JString,
    survey: JString,
) -> jni::sys::jstring {
    run(env, |env| {
        let url: String = env.get_string(&url).map_err(|e| e.to_string())?.into();
        let survey: String = env.get_string(&survey).map_err(|e| e.to_string())?.into();
        let (classes, ids): (Vec<String>, Vec<String>) =
            serde_json::from_str(&survey).map_err(|e| e.to_string())?;
        ENGINE.with_borrow(|state| {
            let State::Ready(engine) = state else {
                return Err("engine is not ready".into());
            };
            let plan = crate::cosmetic_plan(engine, &url, &classes, &ids);
            env.new_string(plan.to_string())
                .map(|s| s.into_raw())
                .map_err(|e| e.to_string())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_destroy(_: JNIEnv, _: JClass) {
    let _ = std::panic::catch_unwind(|| ENGINE.set(State::Empty));
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_loadSnapshot(
    env: JNIEnv,
    _: JClass,
    path: JString,
    key: JString,
) -> jni::sys::jstring {
    use std::io::Read;
    run(env, |env| {
        let path: String = env.get_string(&path).map_err(|e| e.to_string())?.into();
        let key: String = env.get_string(&key).map_err(|e| e.to_string())?.into();
        let mut file = std::fs::File::open(path).map_err(|e| e.to_string())?;
        let mut stored_key = vec![0; key.len()];
        file.read_exact(&mut stored_key)
            .map_err(|e| e.to_string())?;
        if stored_key != key.as_bytes() {
            return Err("snapshot key changed".into());
        }
        let mut length = [0; 4];
        file.read_exact(&mut length).map_err(|e| e.to_string())?;
        let length = u32::from_le_bytes(length) as usize;
        if length > 16 * 1024 * 1024 {
            return Err("snapshot metadata too large".into());
        }
        let mut meta = vec![0; length];
        let mut checksum = [0; 8];
        file.read_exact(&mut checksum).map_err(|e| e.to_string())?;
        file.read_exact(&mut meta).map_err(|e| e.to_string())?;
        if seahash::hash(&meta) != u64::from_le_bytes(checksum) {
            return Err("invalid snapshot metadata checksum".into());
        }
        let metadata = String::from_utf8(meta).map_err(|e| e.to_string())?;
        let remaining = file
            .metadata()
            .map_err(|e| e.to_string())?
            .len()
            .checked_sub((key.len() + 4 + checksum.len() + length) as u64)
            .ok_or("invalid snapshot length")?;
        if remaining > 256 * 1024 * 1024 {
            return Err("snapshot engine too large".into());
        }
        let mut bytes = vec![0; remaining as usize];
        file.read_exact(&mut bytes).map_err(|e| e.to_string())?;
        let mut engine = Engine::default();
        engine.deserialize(&bytes).map_err(|e| e.to_string())?;
        engine.use_resource_storage(crate::BundledScriptlets);
        let result = env.new_string(metadata).map_err(|e| e.to_string())?;
        ENGINE.set(State::Ready(engine));
        Ok(result.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_chromix_adblock_AdBlockNative_saveSnapshot(
    env: JNIEnv,
    _: JClass,
    path: JString,
    key: JString,
    metadata: JString,
) {
    use std::io::Write;
    run(env, |env| {
        let path: String = env.get_string(&path).map_err(|e| e.to_string())?.into();
        let key: String = env.get_string(&key).map_err(|e| e.to_string())?.into();
        let meta: String = env.get_string(&metadata).map_err(|e| e.to_string())?.into();
        ENGINE.with_borrow(|state| {
            let State::Ready(engine) = state else {
                return Err("engine is not ready".into());
            };
            if meta.len() > 16 * 1024 * 1024 {
                return Err("snapshot metadata too large".into());
            }
            let data = engine.serialize();
            if data.len() > 256 * 1024 * 1024 {
                return Err("snapshot engine too large".into());
            }
            // Java owns the temporary file and may unlink it if its wait times out.
            let mut file = std::fs::OpenOptions::new()
                .write(true)
                .truncate(true)
                .open(path)
                .map_err(|e| e.to_string())?;
            file.write_all(key.as_bytes())
                .and_then(|_| file.write_all(&(meta.len() as u32).to_le_bytes()))
                .and_then(|_| file.write_all(&seahash::hash(meta.as_bytes()).to_le_bytes()))
                .and_then(|_| file.write_all(meta.as_bytes()))
                .and_then(|_| file.write_all(&data))
                .map_err(|e| e.to_string())
        })
    })
}
