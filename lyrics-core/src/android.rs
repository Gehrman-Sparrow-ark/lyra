#[path = "android_samples.rs"]
mod samples;
#[path = "android_state.rs"]
mod state;
use crate::search;
use jni::{
    objects::{JObject, JString},
    sys::{jdouble, jint, jstring},
    JNIEnv,
};
use serde_json::{json, Value};
use std::{
    panic::{catch_unwind, AssertUnwindSafe},
    sync::{
        atomic::{AtomicU64, Ordering},
        LazyLock, Mutex,
    },
};

static GENERATION: AtomicU64 = AtomicU64::new(0);
static ANDROID: LazyLock<Mutex<state::AndroidState>> = LazyLock::new(Mutex::default);

fn dispatch(input: &str) -> Value {
    let Ok(v) = serde_json::from_str::<Value>(input) else {
        return json!({"nativeError":"invalid request"});
    };
    if let Some(value) = state::parse_util(&v).or_else(|| samples::android_samples(&v)) {
        return value;
    }
    match v["op"].as_str() {
        Some("local") if obsolete(&v) => json!(search::SearchResult::default()),
        Some("local") => json!(search::local(&state::request(&v))),
        Some("online") => {
            static WORKER: LazyLock<Option<tokio::runtime::Runtime>> = LazyLock::new(|| {
                tokio::runtime::Builder::new_multi_thread()
                    .worker_threads(2)
                    .enable_all()
                    .build()
                    .ok()
            });
            match WORKER.as_ref() {
                Some(rt) => {
                    let request = state::request(&v);
                    let speed = v["speed"].as_u64().unwrap_or(100).clamp(50, 200) as u32;
                    json!(rt.block_on(async {
                        if obsolete(&v) { return search::SearchResult::default(); }
                        tokio::select! {
                            result = search::online_picker(&request, speed) => result,
                            () = async { while !obsolete(&v) { tokio::time::sleep(std::time::Duration::from_millis(80)).await; } } =>
                                search::SearchResult::default(),
                        }
                    }))
                }
                None => json!({"nativeError":"network worker unavailable"}),
            }
        }
        Some("writeEdit") => json!(state::write_edit(&v)),
        _ => ANDROID
            .lock()
            .map(|mut s| {
                let result = s.action(&v);
                if let Some(g) = result["g"].as_u64() {
                    GENERATION.store(g, Ordering::Relaxed);
                }
                result
            })
            .unwrap_or_else(|_| json!({"nativeError":"native state unavailable"})),
    }
}

fn obsolete(event: &Value) -> bool {
    event["g"]
        .as_u64()
        .is_some_and(|g| g != GENERATION.load(Ordering::Relaxed))
}

#[no_mangle]
pub extern "system" fn Java_com_lyricswidget_app_NativeLyrics_dispatch(
    mut env: JNIEnv,
    _obj: JObject,
    input: JString,
) -> jstring {
    let result = match env.get_string(&input) {
        Ok(s) => catch_unwind(AssertUnwindSafe(|| {
            let input: String = s.into();
            dispatch(&input).to_string()
        }))
        .unwrap_or_else(|_| "{\"nativeError\":\"lyrics engine error\"}".into()),
        Err(_) => return std::ptr::null_mut(),
    };
    env.new_string(result)
        .map(JString::into_raw)
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_lyricswidget_app_NativeLyrics_nativePosition(
    _env: JNIEnv,
    _obj: JObject,
    now: jdouble,
) -> jdouble {
    ANDROID.lock().map(|s| s.position(now)).unwrap_or(0.0)
}

#[no_mangle]
pub extern "system" fn Java_com_lyricswidget_app_NativeLyrics_nativeTick(
    _env: JNIEnv,
    _obj: JObject,
    now: jdouble,
) -> jint {
    ANDROID.lock().map(|mut s| s.tick(now)).unwrap_or(-1)
}
