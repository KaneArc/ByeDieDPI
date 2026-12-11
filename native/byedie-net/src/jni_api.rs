//! JNI entry points of `io.github.romanvht.byedpi.core.RustNet`. Nothing here may panic across the boundary,
//! so every call is wrapped; failures are reported as a null/zero result plus [`last_error`].

use crate::gateway::{self, Gateway};
use crate::tg::{self, TgHandle};
use crate::upstream::{self, Hop, Profile, Route};
use crate::{fake, runtime};
use jni::objects::{JByteArray, JObject, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};

enum Running {
    Gateway(Gateway),
    Telegram(TgHandle),
}

fn registry() -> &'static Mutex<HashMap<i64, Running>> {
    static REGISTRY: OnceLock<Mutex<HashMap<i64, Running>>> = OnceLock::new();
    REGISTRY.get_or_init(|| Mutex::new(HashMap::new()))
}

fn last_error_cell() -> &'static Mutex<String> {
    static ERROR: OnceLock<Mutex<String>> = OnceLock::new();
    ERROR.get_or_init(|| Mutex::new(String::new()))
}

fn set_error(message: impl Into<String>) {
    *last_error_cell().lock().unwrap_or_else(|e| e.into_inner()) = message.into();
}

static NEXT_HANDLE: AtomicI64 = AtomicI64::new(1);

fn register(running: Running) -> i64 {
    let handle = NEXT_HANDLE.fetch_add(1, Ordering::Relaxed);
    registry().lock().unwrap_or_else(|e| e.into_inner()).insert(handle, running);
    handle
}

/// Runs [`body`], turning a panic into [`fallback`].
fn guarded<T>(fallback: T, body: impl FnOnce() -> T) -> T {
    match catch_unwind(AssertUnwindSafe(body)) {
        Ok(value) => value,
        Err(_) => {
            set_error("internal error");
            fallback
        }
    }
}

fn read_string(env: &mut JNIEnv, value: &JString) -> Option<String> {
    env.get_string(value).ok().map(|s| s.into())
}

fn to_jstring(env: &mut JNIEnv, value: &str) -> jstring {
    env.new_string(value).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeInit(_env: JNIEnv, _this: JObject) {
    #[cfg(target_os = "android")]
    android_logger::init_once(
        android_logger::Config::default().with_max_level(log::LevelFilter::Info).with_tag("ByeDieNet"),
    );
}

#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeLastError(mut env: JNIEnv, _this: JObject) -> jstring {
    let message = last_error_cell().lock().unwrap_or_else(|e| e.into_inner()).clone();
    to_jstring(&mut env, &message)
}

/// Starts the upstream proxy gateway. Returns a handle, or 0 on failure.
#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeGatewayStart(
    mut env: JNIEnv,
    _this: JObject,
    routes_json: JString,
    hop_host: JString,
    hop_port: jint,
    token: JString,
) -> jlong {
    guarded(0, || {
        let token = read_string(&mut env, &token).filter(|t| !t.is_empty());
        let (Some(json), Some(host)) = (read_string(&mut env, &routes_json), read_string(&mut env, &hop_host)) else {
            set_error("invalid arguments");
            return 0;
        };
        let routes: Vec<Route> = match serde_json::from_str(&json) {
            Ok(routes) => routes,
            Err(e) => {
                set_error(format!("invalid proxy configuration: {}", e));
                return 0;
            }
        };
        let hop = Hop { host, port: hop_port as u16 };
        match gateway::start(runtime().handle(), routes, hop, token) {
            Ok(gateway) => register(Running::Gateway(gateway)),
            Err(e) => {
                set_error(format!("cannot start the gateway: {}", e));
                0
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeGatewayPort(_env: JNIEnv, _this: JObject, handle: jlong) -> jint {
    guarded(0, || match registry().lock().unwrap_or_else(|e| e.into_inner()).get(&handle) {
        Some(Running::Gateway(gateway)) => gateway.port as jint,
        _ => 0,
    })
}

/// Tells the gateway what a fake address stands for. `name` is a domain, or empty when `ip` carries the real address.
#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeFakeSet(
    mut env: JNIEnv,
    _this: JObject,
    slot: jint,
    name: JString,
    ip: JByteArray,
    proxy_id: JString,
) {
    guarded((), || {
        let (Some(name), Some(proxy)) = (read_string(&mut env, &name), read_string(&mut env, &proxy_id)) else { return };
        let target = if name.is_empty() {
            let Ok(raw) = env.convert_byte_array(&ip) else { return };
            let Ok(ip) = <[u8; 4]>::try_from(raw.as_slice()) else { return };
            fake::Target::Address { ip, proxy }
        } else {
            fake::Target::Domain { name, proxy }
        };
        let slot = slot as u16;
        for running in registry().lock().unwrap_or_else(|e| e.into_inner()).values() {
            if let Running::Gateway(gateway) = running {
                gateway.fake.set(slot, target.clone());
            }
        }
    })
}

/// Checks a proxy profile: connects through it to a host and reports `OK:<ms>` or `ERR:<reason>`.
/// Blocks, call it from a worker thread.
#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeProxyTest(
    mut env: JNIEnv,
    _this: JObject,
    profile_json: JString,
    host: JString,
    port: jint,
    timeout_ms: jint,
) -> jstring {
    let result = guarded("ERR:internal error".to_string(), || {
        let (Some(json), Some(host)) = (read_string(&mut env, &profile_json), read_string(&mut env, &host)) else {
            return "ERR:invalid arguments".to_string();
        };
        let profile: Profile = match serde_json::from_str(&json) {
            Ok(profile) => profile,
            Err(e) => return format!("ERR:{}", e),
        };
        let started = Instant::now();
        let limit = Duration::from_millis(timeout_ms.max(1000) as u64);
        let outcome = runtime().block_on(async {
            tokio::time::timeout(limit, upstream::open(&profile, &host, port as u16, None)).await
        });
        match outcome {
            Ok(Ok(_stream)) => format!("OK:{}", started.elapsed().as_millis()),
            Ok(Err(e)) => format!("ERR:{}", e),
            Err(_) => "ERR:timed out".to_string(),
        }
    });
    to_jstring(&mut env, &result)
}

/// Starts the Telegram proxy engine. Returns a handle, or 0 on failure.
#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeTgStart(
    mut env: JNIEnv,
    _this: JObject,
    config_json: JString,
) -> jlong {
    guarded(0, || {
        let Some(json) = read_string(&mut env, &config_json) else {
            set_error("invalid arguments");
            return 0;
        };
        let config: tg::Config = match serde_json::from_str(&json) {
            Ok(config) => config,
            Err(e) => {
                set_error(format!("invalid Telegram proxy configuration: {}", e));
                return 0;
            }
        };
        match tg::start(runtime().handle(), config) {
            Ok(handle) => register(Running::Telegram(handle)),
            Err(e) => {
                set_error(format!("cannot start the Telegram proxy: {}", e));
                0
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeTgPort(_env: JNIEnv, _this: JObject, handle: jlong) -> jint {
    guarded(0, || match registry().lock().unwrap_or_else(|e| e.into_inner()).get(&handle) {
        Some(Running::Telegram(tg)) => tg.port as jint,
        _ => 0,
    })
}

/// Stops a gateway or Telegram engine. Open connections end, their sockets are closed.
#[no_mangle]
pub extern "system" fn Java_io_github_romanvht_byedpi_core_RustNet_nativeStop(_env: JNIEnv, _this: JObject, handle: jlong) {
    guarded((), || {
        let removed = registry().lock().unwrap_or_else(|e| e.into_inner()).remove(&handle);
        if let Some(running) = removed {
            match &running {
                Running::Gateway(gateway) => gateway.stop(),
                Running::Telegram(tg) => tg.stop(),
            }
            drop(running);
        }
    })
}
