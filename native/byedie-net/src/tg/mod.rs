//! Telegram WebSocket proxy: a local MTProto proxy that carries Telegram's traffic over TLS WebSockets to
//! `kwsN.web.telegram.org`, which passes where direct connections to Telegram's addresses are blocked.
//!
//! For each client: decode the obfuscated handshake with the proxy secret, find the DC, open a WebSocket to
//! that DC, send a fresh obfuscated init (the proxy's own keys, so Telegram needs no secret) and relay the stream,
//! re-encrypted and cut into one packet per WebSocket message. If the WebSocket path is refused, fall back to a
//! direct TCP connection to the configured DC address. Certificates are always verified.

pub mod obfs;
pub mod splitter;
pub mod ws;

use crate::upstream::{self, Hop};
use obfs::Ciphers;
use serde::Deserialize;
use splitter::Splitter;
use std::collections::HashMap;
use std::future::Future;
use std::io;
use std::net::Ipv4Addr;
use std::pin::Pin;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::runtime::Handle;
use tokio_util::sync::CancellationToken;
use ws::{DynRead, DynWrite, Event, Failure, WsPair, WsReader, WsWriter};

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(10);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(8);
const POOL_MAX_AGE: Duration = Duration::from_secs(25);
const REDIRECT_COOLDOWN: Duration = Duration::from_secs(300);
const CHUNK: usize = 16 * 1024;

/// Addresses that serve the WebSocket endpoints. DCs without an entry are reached by domain name.
const DEFAULT_DC_IPS: [(u32, &str); 3] = [(1, "149.154.175.205"), (2, "149.154.167.220"), (4, "149.154.167.220")];

#[derive(Deserialize, Clone, Debug)]
#[serde(rename_all = "camelCase")]
pub struct Config {
    pub port: u16,
    /// 32 hex characters, optionally with the `dd` mode byte in front.
    pub secret: String,
    #[serde(default)]
    pub dc_ips: HashMap<String, String>,
    /// Send the connections to Telegram through the local ByeDPI proxy.
    #[serde(default)]
    pub via_byedpi: bool,
    #[serde(default)]
    pub byedpi_host: String,
    #[serde(default)]
    pub byedpi_port: u16,
    #[serde(default)]
    pub pool_size: usize,
}

fn decode_hex(text: &str) -> Option<Vec<u8>> {
    if text.len() % 2 != 0 || !text.is_ascii() {
        return None;
    }
    (0..text.len()).step_by(2).map(|i| u8::from_str_radix(&text[i..i + 2], 16).ok()).collect()
}

/// DC 203 is a CDN DC that is served by DC 2.
fn ws_dc(dc: u32) -> u32 {
    if dc == 203 { 2 } else { dc }
}

fn domains(dc: u32, media: bool) -> [String; 2] {
    let plain = format!("kws{}.web.telegram.org", dc);
    let media_domain = format!("kws{}-1.web.telegram.org", dc);
    if media { [media_domain, plain] } else { [plain, media_domain] }
}

/// How the engine reaches Telegram. The real one is TLS (optionally through ByeDPI), tests use plain TCP.
pub trait Dialer: Send + Sync + 'static {
    fn open_ws<'a>(&'a self, target: &'a str, domain: &'a str) -> Pin<Box<dyn Future<Output = Result<WsPair, Failure>> + Send + 'a>>;
    fn open_tcp<'a>(&'a self, target: &'a str) -> Pin<Box<dyn Future<Output = io::Result<TcpStream>> + Send + 'a>>;
}

pub struct RealDialer {
    pub hop: Option<Hop>,
}

impl Dialer for RealDialer {
    fn open_ws<'a>(&'a self, target: &'a str, domain: &'a str) -> Pin<Box<dyn Future<Output = Result<WsPair, Failure>> + Send + 'a>> {
        Box::pin(async move {
            let tcp = upstream::dial(target, 443, self.hop.as_ref()).await.map_err(Failure::from)?;
            let tls = crate::tls::wrap(tcp, domain).await.map_err(Failure::from)?;
            ws::handshake(tls, domain, "/apiws").await
        })
    }

    fn open_tcp<'a>(&'a self, target: &'a str) -> Pin<Box<dyn Future<Output = io::Result<TcpStream>> + Send + 'a>> {
        Box::pin(async move { upstream::dial(target, 443, self.hop.as_ref()).await })
    }
}

#[derive(Default)]
pub struct Stats {
    pub accepted: AtomicU64,
    pub bad_handshake: AtomicU64,
    pub via_ws: AtomicU64,
    pub via_tcp: AtomicU64,
    pub failed: AtomicU64,
}

type PoolKey = (u32, bool);

struct Engine {
    secret: Vec<u8>,
    dc_ips: HashMap<u32, String>,
    dialer: Arc<dyn Dialer>,
    pool_size: usize,
    pool: Mutex<HashMap<PoolKey, Vec<(Instant, WsPair)>>>,
    cooldown: Mutex<HashMap<PoolKey, Instant>>,
    cancel: CancellationToken,
    stats: Stats,
}

/// A running engine. Dropping it stops it.
pub struct TgHandle {
    pub port: u16,
    cancel: CancellationToken,
    engine: Arc<Engine>,
}

impl TgHandle {
    pub fn stop(&self) {
        self.cancel.cancel();
    }

    pub fn stats(&self) -> &Stats {
        &self.engine.stats
    }
}

impl Drop for TgHandle {
    fn drop(&mut self) {
        self.cancel.cancel();
        let s = &self.engine.stats;
        log::info!(
            "Telegram proxy stopped: {} clients, {} bad handshakes, {} via WebSocket, {} via TCP, {} failed",
            s.accepted.load(Ordering::Relaxed),
            s.bad_handshake.load(Ordering::Relaxed),
            s.via_ws.load(Ordering::Relaxed),
            s.via_tcp.load(Ordering::Relaxed),
            s.failed.load(Ordering::Relaxed)
        );
    }
}

pub fn start(runtime: &Handle, config: Config) -> io::Result<TgHandle> {
    let hop = if config.via_byedpi && config.byedpi_port != 0 {
        Some(Hop { host: config.byedpi_host.clone(), port: config.byedpi_port })
    } else {
        None
    };
    start_with(runtime, config, Arc::new(RealDialer { hop }))
}

pub fn start_with(runtime: &Handle, config: Config, dialer: Arc<dyn Dialer>) -> io::Result<TgHandle> {
    let secret = decode_hex(config.secret.trim())
        .map(|raw| obfs::secret_key(&raw))
        .filter(|key| key.len() == 16)
        .ok_or_else(|| crate::socks::err("the secret must be 32 hex characters"))?;

    let mut dc_ips: HashMap<u32, String> = DEFAULT_DC_IPS.iter().map(|(dc, ip)| (*dc, ip.to_string())).collect();
    for (dc, ip) in &config.dc_ips {
        match (dc.trim().parse::<u32>(), ip.trim().parse::<Ipv4Addr>()) {
            (Ok(dc), Ok(ip)) => {
                dc_ips.insert(dc, ip.to_string());
            }
            _ => log::warn!("ignoring DC address {}:{}", dc, ip),
        }
    }

    let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, config.port))?;
    listener.set_nonblocking(true)?;
    let port = listener.local_addr()?.port();
    let listener = {
        let _guard = runtime.enter();
        TcpListener::from_std(listener)?
    };

    let cancel = CancellationToken::new();
    let engine = Arc::new(Engine {
        secret,
        dc_ips,
        dialer,
        pool_size: config.pool_size.min(8),
        pool: Mutex::new(HashMap::new()),
        cooldown: Mutex::new(HashMap::new()),
        cancel: cancel.clone(),
        stats: Stats::default(),
    });
    runtime.spawn(accept_loop(listener, engine.clone()));
    Ok(TgHandle { port, cancel, engine })
}

async fn accept_loop(listener: TcpListener, engine: Arc<Engine>) {
    loop {
        tokio::select! {
            _ = engine.cancel.cancelled() => break,
            accepted = listener.accept() => match accepted {
                Ok((client, _)) => {
                    engine.stats.accepted.fetch_add(1, Ordering::Relaxed);
                    let engine = engine.clone();
                    tokio::spawn(async move {
                        let cancel = engine.cancel.clone();
                        tokio::select! {
                            _ = cancel.cancelled() => {}
                            result = handle_client(client, engine.clone()) => {
                                if let Err(e) = result {
                                    engine.stats.failed.fetch_add(1, Ordering::Relaxed);
                                    log::debug!("Telegram connection ended: {}", e);
                                }
                            }
                        }
                    });
                }
                Err(e) => {
                    log::warn!("Telegram proxy accept failed: {}", e);
                    tokio::time::sleep(Duration::from_millis(100)).await;
                }
            }
        }
    }
}

impl Engine {
    fn in_cooldown(&self, key: PoolKey) -> bool {
        let mut map = self.cooldown.lock().unwrap_or_else(|e| e.into_inner());
        match map.get(&key) {
            Some(until) if *until > Instant::now() => true,
            Some(_) => {
                map.remove(&key);
                false
            }
            None => false,
        }
    }

    fn start_cooldown(&self, key: PoolKey) {
        self.cooldown.lock().unwrap_or_else(|e| e.into_inner()).insert(key, Instant::now() + REDIRECT_COOLDOWN);
    }

    fn take_pooled(&self, key: PoolKey) -> Option<WsPair> {
        let mut pool = self.pool.lock().unwrap_or_else(|e| e.into_inner());
        let entries = pool.get_mut(&key)?;
        while let Some((created, pair)) = entries.pop() {
            if created.elapsed() < POOL_MAX_AGE {
                return Some(pair);
            }
        }
        None
    }

    fn put_pooled(&self, key: PoolKey, pair: WsPair) {
        let mut pool = self.pool.lock().unwrap_or_else(|e| e.into_inner());
        let entries = pool.entry(key).or_default();
        entries.retain(|(created, _)| created.elapsed() < POOL_MAX_AGE);
        if entries.len() < self.pool_size {
            entries.push((Instant::now(), pair));
        }
    }

    async fn connect_ws(&self, dc: u32, media: bool, allow_pool: bool) -> Result<(WsPair, bool), Failure> {
        let key = (dc, media);
        if allow_pool {
            if let Some(pair) = self.take_pooled(key) {
                return Ok((pair, true));
            }
        }
        let mut last = Failure::Other("no endpoint".into());
        for domain in domains(dc, media) {
            let target = self.dc_ips.get(&dc).cloned().unwrap_or_else(|| domain.clone());
            match tokio::time::timeout(CONNECT_TIMEOUT, self.dialer.open_ws(&target, &domain)).await {
                Ok(Ok(pair)) => return Ok((pair, false)),
                Ok(Err(failure)) => last = failure,
                Err(_) => last = Failure::Other("timed out".into()),
            }
        }
        Err(last)
    }

    /// Keeps a warm connection ready for the next client of this DC.
    fn refill(self: &Arc<Self>, key: PoolKey) {
        if self.pool_size == 0 {
            return;
        }
        let engine = self.clone();
        tokio::spawn(async move {
            let have = engine.pool.lock().unwrap_or_else(|e| e.into_inner()).get(&key).map_or(0, |v| v.len());
            if have >= engine.pool_size {
                return;
            }
            let cancel = engine.cancel.clone();
            tokio::select! {
                _ = cancel.cancelled() => {}
                result = engine.connect_ws(key.0, key.1, false) => {
                    if let Ok((pair, _)) = result {
                        engine.put_pooled(key, pair);
                    }
                }
            }
        });
    }
}

async fn handle_client(mut client: TcpStream, engine: Arc<Engine>) -> io::Result<()> {
    let _ = client.set_nodelay(true);
    let mut init = [0u8; obfs::HANDSHAKE_LEN];
    tokio::time::timeout(HANDSHAKE_TIMEOUT, client.read_exact(&mut init))
        .await
        .map_err(|_| crate::socks::err("client handshake timed out"))??;

    let Some(handshake) = obfs::parse_handshake(&init, &engine.secret) else {
        engine.stats.bad_handshake.fetch_add(1, Ordering::Relaxed);
        return Ok(());
    };
    let dc = ws_dc(handshake.dc());
    let media = handshake.is_media();
    let key = (dc, media);
    let relay = obfs::relay_init(handshake.proto, handshake.dc_index);
    let ciphers = obfs::ciphers(&handshake, &engine.secret, &relay);

    if (1..=5).contains(&dc) && !engine.in_cooldown(key) {
        // A pooled connection may have been closed by the server meanwhile: retry once with a fresh one
        for attempt in 0..2 {
            match engine.connect_ws(dc, media, attempt == 0).await {
                Ok(((reader, mut writer), pooled)) => {
                    if writer.send_binary(&relay).await.is_err() {
                        if pooled {
                            continue;
                        }
                        break;
                    }
                    engine.stats.via_ws.fetch_add(1, Ordering::Relaxed);
                    engine.refill(key);
                    return bridge_ws(client, ciphers, handshake.proto, reader, writer).await;
                }
                Err(Failure::Redirect(code)) => {
                    log::info!("DC{} redirects the WebSocket ({}), using TCP for a while", dc, code);
                    engine.start_cooldown(key);
                    break;
                }
                Err(Failure::Other(message)) => {
                    log::debug!("WebSocket to DC{} failed: {}", dc, message);
                    break;
                }
            }
        }
    }

    // No WebSocket: straight TCP to the DC, which speaks the same obfuscated transport
    let Some(ip) = engine.dc_ips.get(&dc) else {
        return Err(crate::socks::err("no address configured for this DC"));
    };
    let mut upstream = tokio::time::timeout(CONNECT_TIMEOUT, engine.dialer.open_tcp(ip))
        .await
        .map_err(|_| crate::socks::err("connect timed out"))??;
    upstream.write_all(&relay).await?;
    engine.stats.via_tcp.fetch_add(1, Ordering::Relaxed);
    bridge_tcp(client, upstream, ciphers).await
}

async fn bridge_ws(
    client: TcpStream,
    ciphers: Ciphers,
    proto: obfs::Proto,
    mut reader: WsReader<DynRead>,
    mut writer: WsWriter<DynWrite>,
) -> io::Result<()> {
    let Ciphers { mut client_dec, mut client_enc, mut tg_enc, mut tg_dec } = ciphers;
    let (mut client_read, mut client_write) = client.into_split();
    let (control_tx, mut control_rx) = tokio::sync::mpsc::unbounded_channel::<Vec<u8>>();
    let mut splitter = Splitter::new(proto);

    let upload = async {
        use aes::cipher::StreamCipher;
        let mut buf = vec![0u8; CHUNK];
        loop {
            tokio::select! {
                read = client_read.read(&mut buf) => {
                    let n = read?;
                    if n == 0 {
                        break;
                    }
                    client_dec.apply_keystream(&mut buf[..n]);
                    for part in splitter.split_and_encrypt(&mut buf[..n], &mut tg_enc) {
                        writer.send_binary(&part).await?;
                    }
                }
                ping = control_rx.recv() => {
                    if let Some(payload) = ping {
                        writer.send_pong(&payload).await?;
                    }
                }
            }
        }
        for part in splitter.flush() {
            writer.send_binary(&part).await?;
        }
        let _ = writer.send_close().await;
        Ok::<(), io::Error>(())
    };

    let download = async {
        use aes::cipher::StreamCipher;
        loop {
            match reader.next().await? {
                Event::Data(mut data) => {
                    tg_dec.apply_keystream(&mut data);
                    client_enc.apply_keystream(&mut data);
                    client_write.write_all(&data).await?;
                }
                Event::Ping(payload) => {
                    let _ = control_tx.send(payload);
                }
                Event::Close => break,
            }
        }
        let _ = client_write.shutdown().await;
        Ok::<(), io::Error>(())
    };

    // Either side ending ends the connection, the other half is dropped and its socket closed
    tokio::select! {
        result = upload => result,
        result = download => result,
    }
}

async fn bridge_tcp(client: TcpStream, upstream: TcpStream, ciphers: Ciphers) -> io::Result<()> {
    let Ciphers { mut client_dec, mut client_enc, mut tg_enc, mut tg_dec } = ciphers;
    let (mut client_read, mut client_write) = client.into_split();
    let (mut up_read, mut up_write) = upstream.into_split();

    let upload = async {
        use aes::cipher::StreamCipher;
        let mut buf = vec![0u8; CHUNK];
        loop {
            let n = client_read.read(&mut buf).await?;
            if n == 0 {
                break;
            }
            client_dec.apply_keystream(&mut buf[..n]);
            tg_enc.apply_keystream(&mut buf[..n]);
            up_write.write_all(&buf[..n]).await?;
        }
        let _ = up_write.shutdown().await;
        Ok::<(), io::Error>(())
    };
    let download = async {
        use aes::cipher::StreamCipher;
        let mut buf = vec![0u8; CHUNK];
        loop {
            let n = up_read.read(&mut buf).await?;
            if n == 0 {
                break;
            }
            tg_dec.apply_keystream(&mut buf[..n]);
            client_enc.apply_keystream(&mut buf[..n]);
            client_write.write_all(&buf[..n]).await?;
        }
        let _ = client_write.shutdown().await;
        Ok::<(), io::Error>(())
    };
    tokio::select! {
        result = upload => result,
        result = download => result,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tg::obfs::tests::client_init;
    use aes::cipher::StreamCipher;

    #[test]
    fn hex_and_domains() {
        assert_eq!(decode_hex("00ff10"), Some(vec![0, 255, 16]));
        assert_eq!(decode_hex("0"), None);
        assert_eq!(decode_hex("zz"), None);
        assert_eq!(ws_dc(203), 2);
        assert_eq!(ws_dc(4), 4);
        assert_eq!(domains(2, false)[0], "kws2.web.telegram.org");
        assert_eq!(domains(2, true)[0], "kws2-1.web.telegram.org");
    }

    /// Stands in for Telegram: plain TCP instead of TLS, same WebSocket and MTProto layers.
    struct MockDialer {
        address: std::net::SocketAddr,
    }

    impl Dialer for MockDialer {
        fn open_ws<'a>(&'a self, _target: &'a str, domain: &'a str) -> Pin<Box<dyn Future<Output = Result<WsPair, Failure>> + Send + 'a>> {
            Box::pin(async move {
                let tcp = TcpStream::connect(self.address).await.map_err(Failure::from)?;
                ws::handshake(tcp, domain, "/apiws").await
            })
        }
        fn open_tcp<'a>(&'a self, _target: &'a str) -> Pin<Box<dyn Future<Output = io::Result<TcpStream>> + Send + 'a>> {
            Box::pin(async move { TcpStream::connect(self.address).await })
        }
    }

    fn server_frame(payload: &[u8]) -> Vec<u8> {
        let mut out = vec![0x82u8];
        if payload.len() < 126 {
            out.push(payload.len() as u8);
        } else {
            out.push(126);
            out.extend_from_slice(&(payload.len() as u16).to_be_bytes());
        }
        out.extend_from_slice(payload);
        out
    }

    fn intermediate(payload: &[u8]) -> Vec<u8> {
        let mut p = (payload.len() as u32).to_le_bytes().to_vec();
        p.extend_from_slice(payload);
        p
    }

    /// A fake Telegram WebSocket endpoint. Returns what it received per WebSocket message, decrypted.
    async fn mock_telegram(listener: tokio::net::TcpListener, messages: usize) -> (Vec<Vec<u8>>, i16) {
        let (mut sock, _) = listener.accept().await.unwrap();
        let head = upstream::read_head(&mut sock).await.unwrap();
        let key = head.lines().find_map(|l| l.strip_prefix("Sec-WebSocket-Key: ")).unwrap().trim().to_string();
        let reply = format!(
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {}\r\n\r\n",
            ws::accept_key(&key)
        );
        sock.write_all(reply.as_bytes()).await.unwrap();

        let (read, mut write) = tokio::io::split(sock);
        let mut reader = WsReader::for_test(read);
        // first message: the relay init, readable with the raw keys
        let Event::Data(init) = reader.next().await.unwrap() else { panic!("expected the init") };
        assert_eq!(init.len(), 64);
        let raw = &init;
        let mut plain = [0u8; 64];
        plain.copy_from_slice(raw);
        obfs::make(&raw[8..40], &raw[40..56]).apply_keystream(&mut plain);
        let dc = i16::from_le_bytes([plain[60], plain[61]]);

        let mut telegram_in = obfs::make(&raw[8..40], &raw[40..56]);
        telegram_in.apply_keystream(&mut [0u8; 64]);
        let mut rev = [0u8; 48];
        rev.copy_from_slice(&raw[8..56]);
        rev.reverse();
        let mut telegram_out = obfs::make(&rev[..32], &rev[32..]);

        let mut received = Vec::new();
        for _ in 0..messages {
            let Event::Data(mut data) = reader.next().await.unwrap() else { panic!("expected data") };
            telegram_in.apply_keystream(&mut data);
            // echo it back, encrypted for the client
            let mut echo = data.clone();
            telegram_out.apply_keystream(&mut echo);
            write.write_all(&server_frame(&echo)).await.unwrap();
            received.push(data);
        }
        (received, dc)
    }

    #[tokio::test]
    async fn relays_packets_one_per_websocket_message() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let telegram = tokio::spawn(mock_telegram(listener, 2));

        let secret = [0x42u8; 16];
        let config = Config {
            port: 0,
            secret: secret.iter().map(|b| format!("{:02x}", b)).collect(),
            dc_ips: HashMap::new(),
            via_byedpi: false,
            byedpi_host: String::new(),
            byedpi_port: 0,
            pool_size: 0,
        };
        let handle = start_with(&Handle::current(), config, Arc::new(MockDialer { address })).unwrap();

        let (init, mut enc, mut dec) = client_init(&secret, obfs::Proto::Intermediate, -2);
        let mut client = TcpStream::connect(("127.0.0.1", handle.port)).await.unwrap();
        client.write_all(&init).await.unwrap();

        // two packets in a single TCP write: Telegram must still see two messages
        let first = intermediate(b"first-packet-0123456789");
        let second = intermediate(b"second");
        let mut both = [first.clone(), second.clone()].concat();
        enc.apply_keystream(&mut both);
        client.write_all(&both).await.unwrap();

        let mut echoed = vec![0u8; first.len() + second.len()];
        tokio::time::timeout(Duration::from_secs(5), client.read_exact(&mut echoed)).await.unwrap().unwrap();
        dec.apply_keystream(&mut echoed);
        assert_eq!(echoed, [first.clone(), second.clone()].concat());

        let (received, dc) = telegram.await.unwrap();
        assert_eq!(received, vec![first, second]);
        assert_eq!(dc, -2, "the DC index reaches Telegram unchanged");
        assert_eq!(handle.stats().via_ws.load(Ordering::Relaxed), 1);
    }

    #[tokio::test]
    async fn a_wrong_secret_is_dropped_without_touching_telegram() {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let config = Config {
            port: 0,
            secret: "11".repeat(16),
            dc_ips: HashMap::new(),
            via_byedpi: false,
            byedpi_host: String::new(),
            byedpi_port: 0,
            pool_size: 0,
        };
        let handle = start_with(&Handle::current(), config, Arc::new(MockDialer { address })).unwrap();
        let (init, _, _) = client_init(&[0x22u8; 16], obfs::Proto::Padded, 2);
        let mut client = TcpStream::connect(("127.0.0.1", handle.port)).await.unwrap();
        client.write_all(&init).await.unwrap();
        let mut rest = Vec::new();
        let read = tokio::time::timeout(Duration::from_secs(5), client.read_to_end(&mut rest)).await.unwrap().unwrap();
        assert_eq!(read, 0);
        assert!(tokio::time::timeout(Duration::from_millis(200), listener.accept()).await.is_err());
        assert_eq!(handle.stats().bad_handshake.load(Ordering::Relaxed), 1);
    }

    #[test]
    fn a_bad_secret_is_refused_at_start() {
        let rt = tokio::runtime::Builder::new_current_thread().enable_all().build().unwrap();
        let config = Config {
            port: 0,
            secret: "not-hex".into(),
            dc_ips: HashMap::new(),
            via_byedpi: false,
            byedpi_host: String::new(),
            byedpi_port: 0,
            pool_size: 0,
        };
        assert!(start(rt.handle(), config).is_err());
    }
}
