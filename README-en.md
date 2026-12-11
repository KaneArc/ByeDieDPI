<div align="center">
  <h1>ByeDieDPI Android</h1>
  <p>
    <a href="README.md">Русский</a> |
    English |
    <a href="README-tr.md">Türkçe</a>
  </p>
</div>

ByeDieDPI is a fork of [ByeByeDPI](https://github.com/romanvht/ByeByeDPI). It runs [ByeDPI](https://github.com/hufrea/byedpi) locally and redirects traffic through it using Android's VPN mode, and adds DNS filtering, an app firewall, upstream proxies, a Telegram proxy and more.

It is not a VPN service: it has no server of its own, does not encrypt your traffic and does not hide your IP address. Features you turn on that talk to a server of your choice (an upstream proxy, encrypted DNS, blocklist downloads, the Telegram WebSocket path) send traffic there.

For stable operation you may need to adjust the settings. See the [ByeDPI documentation](https://github.com/hufrea/byedpi/blob/main/README.md) for the available options.

---

### Features of the original app

* Starts the service automatically when the device boots
* Saves command-line parameter lists
* Improved compatibility with Android TV/BOX devices
* Per-app split tunneling
* Settings import and export

### Added in this fork

**DNS** (VPN mode)
* Built-in DNS engine with plain, DNS-over-TLS and DNS-over-HTTPS upstream servers, a primary and fallback servers, cache, timeout and a server speed test. Encrypted DNS can go through ByeDPI, so its handshake gets the DPI bypass.
* Blocklists: 13 built-in lists plus your own URLs, hosts, domain, wildcard and AdBlock formats, automatic updates, CNAME-cloaking check. The most specific rule wins and changes apply without reconnecting.
* Hosts editor: map, block or allow hosts, wildcards, import of hosts files.
* Inactive while Android Private DNS is set to a host name, because the system then bypasses VPN DNS.

**App firewall** (VPN mode): cut selected apps off from the internet. Blocked apps always go through the VPN, whatever the bypass list says, and IPv6 cannot be used to get around the block.

**Upstream proxies** (VPN mode)
* HTTP, HTTPS and SOCKS5 proxies with optional login, assigned per app and per domain, with a connection test. The proxy itself can be reached through ByeDPI.
* If a proxy fails, the connection fails instead of going out directly. UDP and IPv6 of proxied apps are blocked so nothing goes around the proxy. Domain rules need the DNS engine.
* Passwords are encrypted with the Android Keystore (Android 6+) and kept out of backups.

**Telegram WebSocket proxy**: a local MTProto proxy that carries Telegram over TLS WebSockets to `kws*.web.telegram.org`. It runs while the service runs, in VPN and proxy mode, and is added to Telegram with one button. Certificates are always verified.

**YouTube WS** (`googlevideo.com`): modes disabled, ws-fake, ws-disorder (default) and ws-disorder2, matched by domain rather than server IPs. The optional initial TCP window limit only approximates zapret2's packet-level `wssize`, which an Android app cannot do.

**Themes**: AMOLED, accent colors (or one matched to your picture) and a custom background picture with adjustable dimming. The original themes are unchanged.

**Compatibility and fixes**: settings can be exported and imported in both directions with the original ByeByeDPI. The strategy test now builds its arguments the same way a real run does, and applying a tested strategy switches the app to command mode.

**Under the hood**: the proxy gateway and the Telegram engine are written in Rust (tokio, rustls) and loaded through JNI.

### Usage

* Enable the corresponding option in the settings to use automatic startup.
* It is recommended to connect to the VPN once in order to accept the permission request.
* After that, the application starts the service when the device boots, in the selected mode: VPN or Proxy.
* The new features are in the settings. DNS, firewall and upstream proxies work in VPN mode.
* Community guide for the original app: [ByeByeDPI guide](https://byebyedpi.xyz)

### License

GPLv3, see [LICENSE](LICENSE). Third-party notices are in [NOTICE.md](NOTICE.md).

### References

**Based on**
* [romanvht/ByeByeDPI](https://github.com/romanvht/ByeByeDPI), which is based on [dovecoteescapee/ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)
* [hufrea/byedpi](https://github.com/hufrea/byedpi), the DPI bypass engine
* [heiher/hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel), the tunnel to SOCKS5 bridge

**Ideas and formats** (no code copied)
* [personalDNSfilter](https://github.com/IngoZenz/personaldnsfilter): DNS server and custom host rule syntax, list sources
* [zapret2](https://github.com/bol-van/zapret2) and [Flowseal/zapret-discord-youtube](https://github.com/Flowseal/zapret-discord-youtube): the `GooglevideoWS` profile
* [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy), [amurcanov/tg-ws-proxy-android](https://github.com/amurcanov/tg-ws-proxy-android) and [tg-ws-proxy-rs](https://crates.io/crates/tg-ws-proxy-rs): Telegram over WebSockets
* [EwenLoy/ByeByeDPI-x-tg](https://github.com/EwenLoy/ByeByeDPI-x-tg): running ByeDPI and a Telegram WebSocket proxy side by side

**Libraries**: [tokio](https://tokio.rs), [rustls](https://github.com/rustls/rustls), [webpki-roots](https://crates.io/crates/webpki-roots) and the [RustCrypto](https://github.com/RustCrypto) crates.
