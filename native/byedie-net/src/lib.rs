//! Networking for ByeDieDPI: upstream proxy gateway and the Telegram WebSocket proxy engine.
//!
//! The Android side calls in through JNI (see [`jni_api`]); everything else is plain Rust so it can be
//! tested on a normal computer with `cargo test`.

pub mod fake;
pub mod gateway;
pub mod socks;
pub mod tg;
pub mod tls;
pub mod upstream;

mod jni_api;

use std::sync::OnceLock;
use tokio::runtime::Runtime;

/// The one runtime of the process. Two workers are plenty: the work is I/O bound and the phone has little to spare.
pub fn runtime() -> &'static Runtime {
    static RUNTIME: OnceLock<Runtime> = OnceLock::new();
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("byedie-net")
            .enable_all()
            .build()
            .expect("the async runtime starts")
    })
}
