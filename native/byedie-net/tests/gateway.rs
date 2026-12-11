//! The gateway against mock upstream proxies and a mock ByeDPI, over real sockets.

use byedie_net::fake::Target;
use byedie_net::gateway;
use byedie_net::upstream::{Hop, Route};
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

type Seen = Arc<Mutex<Vec<String>>>;

/// SOCKS5 server that echoes. Records "<label> host:port [user]" for every CONNECT.
async fn socks_server(label: &'static str, require_auth: bool, seen: Seen) -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        loop {
            let Ok((mut s, _)) = listener.accept().await else { return };
            let seen = seen.clone();
            tokio::spawn(async move {
                let mut greeting = [0u8; 2];
                s.read_exact(&mut greeting).await.unwrap();
                let mut methods = vec![0u8; greeting[1] as usize];
                s.read_exact(&mut methods).await.unwrap();
                let mut user = String::new();
                if require_auth {
                    assert!(methods.contains(&2), "the client must offer username/password");
                    s.write_all(&[5, 2]).await.unwrap();
                    let mut ver = [0u8; 2];
                    s.read_exact(&mut ver).await.unwrap();
                    let mut u = vec![0u8; ver[1] as usize];
                    s.read_exact(&mut u).await.unwrap();
                    let plen = s.read_u8().await.unwrap() as usize;
                    let mut p = vec![0u8; plen];
                    s.read_exact(&mut p).await.unwrap();
                    user = String::from_utf8(u).unwrap();
                    let ok = p == b"secret";
                    s.write_all(&[1, if ok { 0 } else { 1 }]).await.unwrap();
                    if !ok {
                        return;
                    }
                } else {
                    s.write_all(&[5, 0]).await.unwrap();
                }
                let mut head = [0u8; 4];
                s.read_exact(&mut head).await.unwrap();
                let host = match head[3] {
                    1 => {
                        let mut ip = [0u8; 4];
                        s.read_exact(&mut ip).await.unwrap();
                        format!("{}.{}.{}.{}", ip[0], ip[1], ip[2], ip[3])
                    }
                    3 => {
                        let len = s.read_u8().await.unwrap() as usize;
                        let mut n = vec![0u8; len];
                        s.read_exact(&mut n).await.unwrap();
                        String::from_utf8(n).unwrap()
                    }
                    other => panic!("unexpected address type {}", other),
                };
                let port = s.read_u16().await.unwrap();
                seen.lock().unwrap().push(format!("{} {}:{} {}", label, host, port, user).trim().to_string());
                s.write_all(&[5, 0, 0, 1, 0, 0, 0, 0, 0, 0]).await.unwrap();
                let mut buf = [0u8; 1024];
                loop {
                    let n = s.read(&mut buf).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    s.write_all(&buf[..n]).await.unwrap();
                }
            });
        }
    });
    port
}

/// HTTP CONNECT proxy that echoes after the tunnel is up.
async fn http_server(seen: Seen) -> u16 {
    let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move {
        loop {
            let Ok((mut s, _)) = listener.accept().await else { return };
            let seen = seen.clone();
            tokio::spawn(async move {
                let mut head = Vec::new();
                while !head.ends_with(b"\r\n\r\n") {
                    head.push(s.read_u8().await.unwrap());
                }
                let text = String::from_utf8(head).unwrap();
                let first = text.lines().next().unwrap().to_string();
                let auth = text.lines().any(|l| l == "Proxy-Authorization: Basic dXNlcjpzZWNyZXQ=");
                seen.lock().unwrap().push(format!("http {} auth={}", first, auth));
                if !auth {
                    s.write_all(b"HTTP/1.1 407 Proxy Authentication Required\r\n\r\n").await.unwrap();
                    return;
                }
                s.write_all(b"HTTP/1.1 200 Connection established\r\n\r\n").await.unwrap();
                let mut buf = [0u8; 1024];
                loop {
                    let n = s.read(&mut buf).await.unwrap_or(0);
                    if n == 0 {
                        break;
                    }
                    s.write_all(&buf[..n]).await.unwrap();
                }
            });
        }
    });
    port
}

fn routes(socks_port: u16, http_port: u16) -> Vec<Route> {
    serde_json::from_str(&format!(
        r#"[
        {{"proxy":{{"id":"s","type":"SOCKS5","host":"127.0.0.1","port":{socks_port},"username":"bob","password":"secret"}},"apps":[]}},
        {{"proxy":{{"id":"h","type":"HTTP","host":"127.0.0.1","port":{http_port},"username":"user","password":"secret"}},"apps":[]}},
        {{"proxy":{{"id":"bad","type":"SOCKS5","host":"127.0.0.1","port":{socks_port},"username":"bob","password":"wrong"}},"apps":[]}}
        ]"#
    ))
    .unwrap()
}

/// Talks SOCKS5 to the gateway like hev-socks5-tunnel does and checks the echo.
async fn through_gateway(gateway_port: u16, atyp_ip: [u8; 4], port: u16) -> std::io::Result<()> {
    let mut s = TcpStream::connect(("127.0.0.1", gateway_port)).await?;
    s.write_all(&[5, 1, 0]).await?;
    let mut method = [0u8; 2];
    s.read_exact(&mut method).await?;
    let mut request = vec![5, 1, 0, 1];
    request.extend_from_slice(&atyp_ip);
    request.extend_from_slice(&port.to_be_bytes());
    s.write_all(&request).await?;
    let mut reply = [0u8; 10];
    s.read_exact(&mut reply).await?;
    if reply[1] != 0 {
        return Err(std::io::Error::new(std::io::ErrorKind::Other, format!("refused ({})", reply[1])));
    }
    s.write_all(b"ping").await?;
    let mut echo = [0u8; 4];
    s.read_exact(&mut echo).await?;
    assert_eq!(&echo, b"ping");
    Ok(())
}

#[tokio::test]
async fn routes_by_fake_address_and_passes_everything_else_to_byedpi() {
    let seen: Seen = Arc::new(Mutex::new(Vec::new()));
    let upstream_socks = socks_server("socks", true, seen.clone()).await;
    let upstream_http = http_server(seen.clone()).await;
    let byedpi = socks_server("byedpi", false, seen.clone()).await;

    let gateway = gateway::start(
        &tokio::runtime::Handle::current(),
        routes(upstream_socks, upstream_http),
        Hop { host: "127.0.0.1".into(), port: byedpi },
        None,
    )
    .unwrap();

    // 198.18.0.1: a domain through the authenticated SOCKS5 proxy, the proxy must receive the name
    gateway.fake.set(1, Target::Domain { name: "example.com".into(), proxy: "s".into() });
    through_gateway(gateway.port, [198, 18, 0, 1], 443).await.unwrap();

    // 198.18.0.2: a real address of a proxied app through the HTTP proxy
    gateway.fake.set(2, Target::Address { ip: [93, 184, 216, 34], proxy: "h".into() });
    through_gateway(gateway.port, [198, 18, 0, 2], 8443).await.unwrap();

    // no rule: straight to ByeDPI
    through_gateway(gateway.port, [1, 2, 3, 4], 80).await.unwrap();

    let seen = seen.lock().unwrap().clone();
    assert!(seen.contains(&"socks example.com:443 bob".to_string()), "{:?}", seen);
    assert!(seen.contains(&"http CONNECT 93.184.216.34:8443 HTTP/1.1 auth=true".to_string()), "{:?}", seen);
    assert!(seen.contains(&"byedpi 1.2.3.4:80".to_string()), "{:?}", seen);
}

#[tokio::test]
async fn a_failing_proxy_never_falls_back_to_a_direct_connection() {
    let seen: Seen = Arc::new(Mutex::new(Vec::new()));
    let upstream_socks = socks_server("socks", true, seen.clone()).await;
    let upstream_http = http_server(seen.clone()).await;
    let byedpi = socks_server("byedpi", false, seen.clone()).await;

    let gateway = gateway::start(
        &tokio::runtime::Handle::current(),
        routes(upstream_socks, upstream_http),
        Hop { host: "127.0.0.1".into(), port: byedpi },
        None,
    )
    .unwrap();

    // wrong password
    gateway.fake.set(3, Target::Domain { name: "blocked.example".into(), proxy: "bad".into() });
    assert!(through_gateway(gateway.port, [198, 18, 0, 3], 443).await.is_err());
    // unknown proxy id
    gateway.fake.set(4, Target::Domain { name: "x.example".into(), proxy: "missing".into() });
    assert!(through_gateway(gateway.port, [198, 18, 0, 4], 443).await.is_err());

    let seen = seen.lock().unwrap().clone();
    assert!(!seen.iter().any(|entry| entry.starts_with("byedpi")), "ByeDPI must not see these: {:?}", seen);
}

#[tokio::test]
async fn stopping_the_gateway_closes_the_listener_and_open_connections() {
    let seen: Seen = Arc::new(Mutex::new(Vec::new()));
    let byedpi = socks_server("byedpi", false, seen.clone()).await;
    let gateway = gateway::start(
        &tokio::runtime::Handle::current(),
        Vec::new(),
        Hop { host: "127.0.0.1".into(), port: byedpi },
        None,
    )
    .unwrap();
    let port = gateway.port;

    // an open tunnel
    let mut s = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
    s.write_all(&[5, 1, 0]).await.unwrap();
    let mut method = [0u8; 2];
    s.read_exact(&mut method).await.unwrap();
    s.write_all(&[5, 1, 0, 1, 1, 2, 3, 4, 0, 80]).await.unwrap();
    let mut reply = [0u8; 10];
    s.read_exact(&mut reply).await.unwrap();

    gateway.stop();
    let mut rest = Vec::new();
    let end = tokio::time::timeout(std::time::Duration::from_secs(5), s.read_to_end(&mut rest)).await;
    assert!(end.is_ok(), "the open connection must be closed after stop");

    tokio::time::sleep(std::time::Duration::from_millis(200)).await;
    assert!(TcpStream::connect(("127.0.0.1", port)).await.is_err() || {
        // a connection that sneaks into the backlog is dropped without a SOCKS5 answer
        let mut c = TcpStream::connect(("127.0.0.1", port)).await.unwrap();
        c.write_all(&[5, 1, 0]).await.ok();
        let mut m = [0u8; 2];
        c.read_exact(&mut m).await.is_err()
    });
}

#[tokio::test]
async fn only_a_client_with_the_token_may_use_the_gateway() {
    let seen: Seen = Arc::new(Mutex::new(Vec::new()));
    let byedpi = socks_server("byedpi", false, seen.clone()).await;
    let gateway = gateway::start(
        &tokio::runtime::Handle::current(),
        Vec::new(),
        Hop { host: "127.0.0.1".into(), port: byedpi },
        Some("s3cret-token".into()),
    )
    .unwrap();

    // another app: offers no login
    let mut anonymous = TcpStream::connect(("127.0.0.1", gateway.port)).await.unwrap();
    anonymous.write_all(&[5, 1, 0]).await.unwrap();
    let mut answer = [0u8; 2];
    anonymous.read_exact(&mut answer).await.unwrap();
    assert_eq!(answer, [5, 0xFF]);

    // another app: wrong password
    let mut wrong = TcpStream::connect(("127.0.0.1", gateway.port)).await.unwrap();
    wrong.write_all(&[5, 1, 2]).await.unwrap();
    wrong.read_exact(&mut answer).await.unwrap();
    assert_eq!(answer, [5, 2]);
    let mut login = vec![1u8, 6];
    login.extend_from_slice(b"byedie");
    login.push(5);
    login.extend_from_slice(b"wrong");
    wrong.write_all(&login).await.unwrap();
    wrong.read_exact(&mut answer).await.unwrap();
    assert_eq!(answer, [1, 1]);

    // hev-socks5-tunnel with the token
    let mut good = TcpStream::connect(("127.0.0.1", gateway.port)).await.unwrap();
    good.write_all(&[5, 1, 2]).await.unwrap();
    good.read_exact(&mut answer).await.unwrap();
    let mut login = vec![1u8, 6];
    login.extend_from_slice(b"byedie");
    login.push(12);
    login.extend_from_slice(b"s3cret-token");
    good.write_all(&login).await.unwrap();
    good.read_exact(&mut answer).await.unwrap();
    assert_eq!(answer, [1, 0]);
    good.write_all(&[5, 1, 0, 1, 1, 2, 3, 4, 0, 80]).await.unwrap();
    let mut reply = [0u8; 10];
    good.read_exact(&mut reply).await.unwrap();
    assert_eq!(reply[1], 0);
    good.write_all(b"ping").await.unwrap();
    let mut echo = [0u8; 4];
    good.read_exact(&mut echo).await.unwrap();
    assert_eq!(&echo, b"ping");
    assert!(seen.lock().unwrap().contains(&"byedpi 1.2.3.4:80".to_string()));
}
