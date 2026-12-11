//! Local SOCKS5 server that hev-socks5-tunnel talks to while upstream proxies are configured.
//!
//! A connection to a fake address (see [`crate::fake`]) goes through the proxy that owns it, every other
//! connection is handed to ByeDPI unchanged, so the DPI bypass behaves as it does without the gateway.
//! A connection meant for a proxy never falls back to a direct connection when the proxy fails.

use crate::fake::{self, FakeTable, Target};
use crate::socks;
use crate::upstream::{self, Hop, Profile, Route};
use std::collections::HashMap;
use std::io;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::Arc;
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::runtime::Handle;
use tokio_util::sync::CancellationToken;

const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(15);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const COPY_BUFFER: usize = 32 * 1024;

struct Shared {
    profiles: HashMap<String, Profile>,
    fake: Arc<FakeTable>,
    hop: Hop,
    cancel: CancellationToken,
    /// When set, clients must log in with this password (user name `byedie`).
    token: Option<String>,
}

/// A running gateway. Dropping it stops it.
pub struct Gateway {
    pub port: u16,
    pub fake: Arc<FakeTable>,
    cancel: CancellationToken,
}

impl Gateway {
    pub fn stop(&self) {
        self.cancel.cancel();
    }
}

impl Drop for Gateway {
    fn drop(&mut self) {
        self.cancel.cancel();
    }
}

/// Binds 127.0.0.1 on a free port and serves on [`runtime`].
/// With a [`token`] only a client that knows it may use the gateway; other apps on the phone can reach the
/// loopback port but not tunnel through the proxies configured here.
pub fn start(runtime: &Handle, routes: Vec<Route>, hop: Hop, token: Option<String>) -> io::Result<Gateway> {
    let listener = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, 0))?;
    listener.set_nonblocking(true)?;
    let port = listener.local_addr()?.port();
    let listener = {
        let _guard = runtime.enter();
        TcpListener::from_std(listener)?
    };

    let fake = Arc::new(FakeTable::new());
    let cancel = CancellationToken::new();
    let shared = Arc::new(Shared {
        profiles: routes.into_iter().map(|r| (r.proxy.id.clone(), r.proxy)).collect(),
        fake: fake.clone(),
        hop,
        cancel: cancel.clone(),
        token: token.filter(|t| !t.is_empty()),
    });
    runtime.spawn(accept_loop(listener, shared));
    Ok(Gateway { port, fake, cancel })
}

async fn accept_loop(listener: TcpListener, shared: Arc<Shared>) {
    loop {
        tokio::select! {
            _ = shared.cancel.cancelled() => break,
            accepted = listener.accept() => match accepted {
                Ok((stream, _)) => {
                    let shared = shared.clone();
                    tokio::spawn(async move {
                        let cancel = shared.cancel.clone();
                        tokio::select! {
                            _ = cancel.cancelled() => {}
                            result = serve(stream, shared) => {
                                if let Err(e) = result {
                                    log::debug!("gateway connection ended: {}", e);
                                }
                            }
                        }
                    });
                }
                Err(e) => {
                    log::warn!("gateway accept failed: {}", e);
                    tokio::time::sleep(Duration::from_millis(100)).await;
                }
            }
        }
    }
}

/// Compares without stopping at the first difference.
fn same_secret(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |diff, (x, y)| diff | (x ^ y)) == 0
}

enum Dest {
    V4([u8; 4], u16),
    V6([u8; 16], u16),
    Name(String, u16),
}

impl Dest {
    fn host(&self) -> String {
        match self {
            Dest::V4(ip, _) => Ipv4Addr::from(*ip).to_string(),
            Dest::V6(ip, _) => Ipv6Addr::from(*ip).to_string(),
            Dest::Name(name, _) => name.clone(),
        }
    }
    fn port(&self) -> u16 {
        match self {
            Dest::V4(_, p) | Dest::V6(_, p) | Dest::Name(_, p) => *p,
        }
    }
}

async fn read_dest(stream: &mut TcpStream, atyp: u8) -> io::Result<Dest> {
    let dest = match atyp {
        1 => {
            let mut ip = [0u8; 4];
            stream.read_exact(&mut ip).await?;
            Dest::V4(ip, 0)
        }
        4 => {
            let mut ip = [0u8; 16];
            stream.read_exact(&mut ip).await?;
            Dest::V6(ip, 0)
        }
        3 => {
            let len = stream.read_u8().await? as usize;
            let mut name = vec![0u8; len];
            stream.read_exact(&mut name).await?;
            Dest::Name(String::from_utf8_lossy(&name).into_owned(), 0)
        }
        _ => return Err(socks::err("unsupported address type")),
    };
    let port = stream.read_u16().await?;
    Ok(match dest {
        Dest::V4(ip, _) => Dest::V4(ip, port),
        Dest::V6(ip, _) => Dest::V6(ip, port),
        Dest::Name(name, _) => Dest::Name(name, port),
    })
}

async fn reply(stream: &mut TcpStream, code: u8) {
    let _ = stream.write_all(&[5, code, 0, 1, 0, 0, 0, 0, 0, 0]).await;
}

async fn serve(mut client: TcpStream, shared: Arc<Shared>) -> io::Result<()> {
    let _ = client.set_nodelay(true);
    let (command, dest) = tokio::time::timeout(HANDSHAKE_TIMEOUT, async {
        let mut greeting = [0u8; 2];
        client.read_exact(&mut greeting).await?;
        if greeting[0] != 5 {
            return Err(socks::err("not SOCKS5"));
        }
        let mut methods = vec![0u8; greeting[1] as usize];
        client.read_exact(&mut methods).await?;
        match &shared.token {
            None => client.write_all(&[5, 0]).await?,
            Some(token) => {
                if !methods.contains(&2) {
                    client.write_all(&[5, 0xFF]).await?;
                    return Err(socks::err("client did not offer authentication"));
                }
                client.write_all(&[5, 2]).await?;
                let version = client.read_u8().await?;
                let user_len = client.read_u8().await? as usize;
                let mut user = vec![0u8; user_len];
                client.read_exact(&mut user).await?;
                let pass_len = client.read_u8().await? as usize;
                let mut pass = vec![0u8; pass_len];
                client.read_exact(&mut pass).await?;
                if version != 1 || !same_secret(&pass, token.as_bytes()) {
                    client.write_all(&[1, 1]).await?;
                    return Err(socks::err("gateway login rejected"));
                }
                client.write_all(&[1, 0]).await?;
            }
        }
        let mut head = [0u8; 4];
        client.read_exact(&mut head).await?;
        let dest = read_dest(&mut client, head[3]).await?;
        Ok::<_, io::Error>((head[1], dest))
    })
    .await
    .map_err(|_| socks::err("handshake timed out"))??;

    match command {
        1 => connect(client, dest, shared).await,
        3 => associate(client, shared).await,
        _ => {
            reply(&mut client, 7).await;
            Ok(())
        }
    }
}

/// Opens the outbound side of a CONNECT: through the owning proxy for a fake address, otherwise to ByeDPI.
async fn open_outbound(shared: &Shared, dest: &Dest, target: Option<&Target>) -> io::Result<upstream::BoxIo> {
    match target {
        Some(target) => {
            let profile = shared
                .profiles
                .get(target.proxy_id())
                .ok_or_else(|| socks::err("proxy is not configured"))?;
            let host = match target {
                Target::Domain { name, .. } => name.clone(),
                Target::Address { ip, .. } => Ipv4Addr::from(*ip).to_string(),
            };
            upstream::open(profile, &host, dest.port(), Some(&shared.hop)).await
        }
        None => {
            // No rule: straight to ByeDPI, exactly as without the gateway
            let stream = upstream::dial(&dest.host(), dest.port(), Some(&shared.hop)).await?;
            Ok(Box::new(stream))
        }
    }
}

async fn connect(mut client: TcpStream, dest: Dest, shared: Arc<Shared>) -> io::Result<()> {
    let target = match &dest {
        Dest::V4(ip, _) => shared.fake.lookup(ip),
        _ => None,
    };

    let opened = tokio::time::timeout(CONNECT_TIMEOUT, open_outbound(&shared, &dest, target.as_ref())).await;
    let mut remote = match opened {
        Ok(Ok(stream)) => stream,
        Ok(Err(e)) => {
            log::debug!("connect to {}:{} failed: {}", dest.host(), dest.port(), e);
            reply(&mut client, 5).await;
            return Ok(());
        }
        Err(_) => {
            reply(&mut client, 4).await;
            return Ok(());
        }
    };

    client.write_all(&[5, 0, 0, 1, 0, 0, 0, 0, 0, 0]).await?;
    tokio::io::copy_bidirectional_with_sizes(&mut client, &mut remote, COPY_BUFFER, COPY_BUFFER).await?;
    Ok(())
}

/// UDP ASSOCIATE. Datagrams are relayed to ByeDPI as they are (both hops use the same SOCKS5 framing),
/// only datagrams for a fake address are dropped so those never leave the device.
async fn associate(mut client: TcpStream, shared: Arc<Shared>) -> io::Result<()> {
    let mut control = TcpStream::connect((shared.hop.host.as_str(), shared.hop.port)).await?;
    control.write_all(&[5, 1, 0]).await?;
    let mut method = [0u8; 2];
    control.read_exact(&mut method).await?;
    control.write_all(&[5, 3, 0, 1, 0, 0, 0, 0, 0, 0]).await?;
    let mut head = [0u8; 4];
    control.read_exact(&mut head).await?;
    if head[1] != 0 {
        reply(&mut client, 5).await;
        return Ok(());
    }
    let ip: IpAddr = match head[3] {
        4 => {
            let mut raw = [0u8; 16];
            control.read_exact(&mut raw).await?;
            IpAddr::V6(Ipv6Addr::from(raw))
        }
        _ => {
            let mut raw = [0u8; 4];
            control.read_exact(&mut raw).await?;
            IpAddr::V4(Ipv4Addr::from(raw))
        }
    };
    let relay_port = control.read_u16().await?;
    let relay_ip = if ip.is_unspecified() {
        control.peer_addr()?.ip()
    } else {
        ip
    };
    let relay = SocketAddr::new(relay_ip, relay_port);

    let local = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await?;
    let outward = UdpSocket::bind((Ipv4Addr::UNSPECIFIED, 0)).await?;
    let port = local.local_addr()?.port().to_be_bytes();
    client.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, port[0], port[1]]).await?;

    let mut from_client = vec![0u8; 65_535];
    let mut from_relay = vec![0u8; 65_535];
    let mut client_addr: Option<SocketAddr> = None;
    let mut sink = [0u8; 64];
    loop {
        tokio::select! {
            _ = shared.cancel.cancelled() => break,
            // the association lives as long as the client keeps its TCP connection open
            read = client.read(&mut sink) => if read? == 0 { break },
            received = local.recv_from(&mut from_client) => {
                let (len, from) = received?;
                client_addr = Some(from);
                let fake_destination = len > 8 && from_client[3] == 1
                    && fake::is_fake(&[from_client[4], from_client[5], from_client[6], from_client[7]]);
                if !fake_destination {
                    let _ = outward.send_to(&from_client[..len], relay).await;
                }
            }
            received = outward.recv_from(&mut from_relay) => {
                let (len, _) = received?;
                if let Some(to) = client_addr {
                    let _ = local.send_to(&from_relay[..len], to).await;
                }
            }
        }
    }
    drop(control);
    Ok(())
}
