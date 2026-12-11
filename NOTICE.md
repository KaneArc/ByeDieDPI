# Notices

ByeDieDPI is a fork of [ByeByeDPI](https://github.com/romanvht/ByeByeDPI) by romanvht (GPLv3).

It builds on:
- [ByeDPI](https://github.com/hufrea/byedpi), the DPI bypass engine (MIT),
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel), the tunnel to SOCKS5 bridge (MIT).

Ideas, formats and public data taken from other projects (no code copied from them):
- [personalDNSfilter](https://github.com/IngoZenz/personaldnsfilter) (GPLv2 or later): upstream server and custom host rule syntax, list sources.
- [zapret2](https://github.com/bol-van/zapret2) and [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube): the `GooglevideoWS` profile that the YouTube WS modes follow.
- [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) (MIT), [amurcanov/tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android) (GPLv3) and the
  [tg-ws-proxy-rs](https://crates.io/crates/tg-ws-proxy-rs) port: the approach of carrying Telegram's MTProto over WebSockets to
  `kws*.web.telegram.org`. The Rust engine in `native/byedie-net/src/tg` is a separate implementation written for this project from that
  approach and the public MTProto transport description. Unlike the Python original it always verifies TLS certificates.
- [EwenLoy/ByeByeDPI-x-tg](https://github.com/EwenLoy/ByeByeDPI-x-tg): the idea of running ByeDPI and a Telegram WebSocket proxy side by side.

The networking library in `native/byedie-net` uses [tokio](https://tokio.rs), [rustls](https://github.com/rustls/rustls) (with the `ring` provider),
[webpki-roots](https://crates.io/crates/webpki-roots) and the [RustCrypto](https://github.com/RustCrypto) AES, SHA-1 and SHA-2 crates.
Their licenses are listed by `cargo license` and are compatible with GPLv3.
