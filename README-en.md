<div align="center">
  <p>
    <img src="https://github.com/romanvht/ByeDPIAndroid/raw/master/.github/images/app.svg" alt="Логотип ByeDPI" width="200" />
  </p>
  <h1>ByeDieDPI Android</h1>
  <p>
    <a href="README.md">Русский</a> |
    English |
    <a href="README-tr.md">Türkçe</a>
  </p>
  <p>
    <a href="https://github.com/romanvht/ByeByeDPI/releases/latest"><img src="https://img.shields.io/github/v/release/romanvht/ByeByeDPI" alt="Latest Release" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI/releases"><img src="https://img.shields.io/github/downloads/romanvht/ByeByeDPI/total" alt="Downloads" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI/blob/master/LICENSE"><img src="https://img.shields.io/github/license/romanvht/ByeByeDPI" alt="License" /></a>
    <a href="https://github.com/romanvht/ByeByeDPI"><img src="https://img.shields.io/github/languages/code-size/romanvht/ByeByeDPI" alt="GitHub code size in bytes"/></a>
  </p>
</div>

An Android application that runs ByeDPI locally and redirects all traffic through it.

For stable operation, you may need to adjust the settings. More information about the available options can be found in the [ByeDPI documentation](https://github.com/hufrea/byedpi/blob/main/README.md).

This application is not a VPN. It uses Android’s VPN mode to redirect traffic, but it does not send any data to a remote server. It does not encrypt your traffic or hide your IP address.

The application has only one official website:
https://byebyedpi.xyz

---

### Features

* Automatically starts the service when the device boots
* Saves command-line parameter lists
* Improved compatibility with Android TV/BOX devices
* Per-app split tunneling
* Settings import and export

### Usage

* Enable the corresponding option in the settings to use automatic startup.
* It is recommended to connect to the VPN once in order to accept the permission request.
* After that, the application will automatically start the service when the device boots, depending on the selected mode: VPN or Proxy.
* Comprehensive community guide: [ByeDieDPI-Manual](https://byebyedpi.xyz)

### Building

1. Clone the repository with its submodules:

```bash
git clone --recurse-submodules
```

2. Run the build script from the repository root:

```bash
./gradlew assembleRelease
```

3. The APK will be located in:
   `app/build/outputs/apk/release/`

> Note: hev_socks5_tunnel cannot be built on Windows. You will need to use WSL.

### Signing Certificate Hash

SHA-256:
`77:45:10:75:AC:EA:40:64:06:47:5D:74:D4:59:88:3A:49:A6:40:51:FA:F3:2E:42:F7:18:F3:F9:77:7A:8D:FB`

### Dependencies

* [ByeDPI](https://github.com/hufrea/byedpi)
* [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)

### Acknowledgements

* [hufrea](https://github.com/hufrea) — for [ByeDPI](https://github.com/hufrea/byedpi)
* [dovecoteescapee](https://github.com/dovecoteescapee) — for the original implementation of [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid)

## DNS filtering, hosts editor and app blocking

These features work in VPN mode and are configured in Settings → "DNS and filtering" and "Block internet for apps".

- **Advanced DNS** answers DNS queries inside the tunnel. Upstream servers can be plain DNS, DNS-over-TLS or DNS-over-HTTPS, with a primary server and ordered fallbacks. By default DoH/DoT connections go through the ByeDPI proxy, so their TLS handshake gets the same DPI bypass as other traffic.
- **Blocklists** (hosts, domain, wildcard and `||domain^` formats) can be enabled, added by URL and updated automatically. The most specific rule wins, so `!sub.example.com` allows a host even when its parent domain is blocked.
- **Hosts editor** manages custom rules in personalDNSfilter syntax (`>host ip`, `host`, `!host`, `*` wildcards) and imports hosts files. Rule and list changes apply live, without reconnecting.
- **Block internet for apps** cuts the selected apps off while the VPN runs. Blocked apps are always routed into the VPN and never bypass it, whatever the bypass/only-selected app list says.

When any of these is active, the VPN interface is read by a small packet filter (`core/tunnel/TunnelFilter.kt`) that hands everything it does not handle itself to hev-socks5-tunnel through a datagram socket pair. With none of the features enabled the original direct path is used.
Android Private DNS in strict mode bypasses VPN DNS, so the DNS engine is inactive then (app blocking still works).

## About this fork

ByeDieDPI is a fork of [ByeByeDPI](https://github.com/romanvht/ByeByeDPI) by romanvht, built on [ByeDPI](https://github.com/hufrea/byedpi) and [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel). The application id is `app.byediedpi`, so it installs next to the original app. The Kotlin package name is unchanged on purpose: the native JNI symbols depend on it.

## Building

Local: `git submodule update --init --recursive`, then `./gradlew assembleDebug` (needs JDK 17, Android SDK, NDK and CMake 3.22.1).

GitHub Actions (`.github/workflows/build.yml`) builds on every push and pull request, runs the unit tests and uploads the APKs as artifacts. Pushing a tag such as `v1.8.2` publishes a GitHub release. To get a signed release APK, add these repository secrets: `KEYSTORE_BASE64` (base64 of the keystore file), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## YouTube WS (googlevideo.com)

Inspired by the `GooglevideoWS` profile of zapret2 as used in Flowseal's zapret-discord-youtube. Settings → "YouTube WS".

Modes: `disabled`, `ws-fake`, `ws-disorder` (default), `ws-disorder2`. When disabled, nothing is added and no native code is active.

**What it does**
- Adds a ByeDPI group in front of yours that only matches TLS on port 443 to `googlevideo.com` and its subdomains. ByeDPI matches the SNI, no server IPs are hardcoded.
- `ws-disorder` cuts the ClientHello after byte 1 and at *middle of the second level domain minus 1* (`-d1 -d-11+se`), the zapret2 `multidisorder:pos=1,midsld-1`. `ws-fake` adds a fake part from four zero bytes. `ws-disorder2` uses a different cut (`-d1 -d0+sm`).
- "Limit initial TCP window": the proxy sets `TCP_WINDOW_CLAMP` before connecting to addresses that the DNS engine resolved for googlevideo.com, so the SYN carries a small window (measured: 1152 bytes, scale 0 instead of 65495, scale 9).

**What it is not**
- zapret2's `wssize` rewrites TCP window and scale fields of packets on the wire (`wsize=1:scale=1`), with `wssize_first_retry` and `wssize_compensate` adjusting later packets. An unprivileged Android app cannot do that: hev-socks5-tunnel terminates the app's TCP, and the server-facing connection is an ordinary kernel socket of the proxy. The clamp only shapes the initial window; Linux receive autotuning raises it again as soon as data flows (measured: 1152 → 52416 → 65535 within the first ACKs). The window scale chosen for the SYN caps the connection at 64 KiB afterwards.
- ByeDPI's `--disorder` is not zapret2's `multidisorder`, and `ip_id=zero` has no equivalent.
- The exact parameters of upstream `ws-fake` and `ws-disorder2` could not be read, the cut points are this project's own choice.
- The window limit needs Advanced DNS (VPN mode) to learn the addresses, so the first connection to an address resolved before the VPN started is not limited.

Tests: `app/src/test/native/run.sh` (needs root, run in CI) checks the native hook on Linux; `YoutubeWsTest` checks the generated arguments.
