//! Upstream proxies: SOCKS5, HTTP CONNECT and HTTP CONNECT over TLS, with optional authentication,
//! optionally reached through the local ByeDPI proxy.

use crate::socks::{self, err};
use crate::tls;
use base64::Engine as _;
use serde::Deserialize;
use std::io;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;

/// Any bidirectional byte stream, so plain and TLS connections can be handled the same way.
pub trait Io: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> Io for T {}
pub type BoxIo = Box<dyn Io>;

#[derive(Deserialize, Clone, Copy, Debug, PartialEq, Eq)]
#[serde(rename_all = "UPPERCASE")]
pub enum Kind {
    Http,
    Https,
    Socks5,
}

/// An upstream proxy profile. Field names match what the Android side serializes.
#[derive(Deserialize, Clone, Debug)]
pub struct Profile {
    pub id: String,
    #[serde(rename = "type")]
    pub kind: Kind,
    pub host: String,
    pub port: u16,
    #[serde(default)]
    pub username: String,
    #[serde(default)]
    pub password: String,
    #[serde(default, rename = "viaByeDpi")]
    pub via_byedpi: bool,
}

/// A proxy together with the apps that use it, as sent by the Android side.
#[derive(Deserialize, Clone, Debug)]
pub struct Route {
    pub proxy: Profile,
    #[serde(default)]
    pub apps: Vec<String>,
}

/// The local ByeDPI SOCKS5 server.
#[derive(Clone, Debug)]
pub struct Hop {
    pub host: String,
    pub port: u16,
}

/// Opens a plain TCP connection to [`host`]:[`port`], directly or through the ByeDPI hop.
pub async fn dial(host: &str, port: u16, hop: Option<&Hop>) -> io::Result<TcpStream> {
    match hop {
        Some(hop) => {
            let mut stream = TcpStream::connect((hop.host.as_str(), hop.port)).await?;
            let _ = stream.set_nodelay(true);
            socks::client_connect(&mut stream, host, port, None).await?;
            Ok(stream)
        }
        None => {
            let stream = TcpStream::connect((host, port)).await?;
            let _ = stream.set_nodelay(true);
            Ok(stream)
        }
    }
}

/// Returns a stream whose bytes go to [`host`]:[`port`] through [`profile`].
/// The caller is responsible for the overall timeout.
pub async fn open(profile: &Profile, host: &str, port: u16, hop: Option<&Hop>) -> io::Result<BoxIo> {
    let base = dial(&profile.host, profile.port, if profile.via_byedpi { hop } else { None }).await?;
    let mut stream: BoxIo = if profile.kind == Kind::Https {
        Box::new(tls::wrap(base, &profile.host).await?)
    } else {
        Box::new(base)
    };

    let auth = Some((profile.username.as_str(), profile.password.as_str()));
    match profile.kind {
        Kind::Socks5 => socks::client_connect(&mut stream, host, port, auth).await?,
        Kind::Http | Kind::Https => http_connect(&mut stream, host, port, auth).await?,
    }
    Ok(stream)
}

/// HTTP CONNECT. Reads the answer byte by byte so none of the tunneled data is consumed.
pub async fn http_connect<S>(stream: &mut S, host: &str, port: u16, auth: Option<(&str, &str)>) -> io::Result<()>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let target = if host.contains(':') && !host.starts_with('[') {
        format!("[{}]:{}", host, port)
    } else {
        format!("{}:{}", host, port)
    };
    let mut request = format!("CONNECT {t} HTTP/1.1\r\nHost: {t}\r\nProxy-Connection: keep-alive\r\n", t = target);
    if let Some((user, pass)) = auth.filter(|a| !a.0.is_empty()) {
        let token = base64::engine::general_purpose::STANDARD.encode(format!("{}:{}", user, pass));
        request.push_str(&format!("Proxy-Authorization: Basic {}\r\n", token));
    }
    request.push_str("\r\n");
    stream.write_all(request.as_bytes()).await?;

    let head = read_head(stream).await?;
    let status = head
        .lines()
        .next()
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|code| code.parse::<u16>().ok())
        .ok_or_else(|| err("bad proxy response"))?;
    if !(200..300).contains(&status) {
        return Err(err(format!("proxy replied HTTP {}", status)));
    }
    Ok(())
}

pub(crate) async fn read_head<S: AsyncRead + Unpin>(stream: &mut S) -> io::Result<String> {
    let mut data: Vec<u8> = Vec::with_capacity(256);
    loop {
        let byte = stream.read_u8().await?;
        data.push(byte);
        if data.ends_with(b"\r\n\r\n") {
            break;
        }
        if data.len() > 16 * 1024 {
            return Err(err("response header too large"));
        }
    }
    Ok(String::from_utf8_lossy(&data).into_owned())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_what_the_android_side_sends() {
        let json = r#"[{"proxy":{"id":"p1","name":"x","type":"SOCKS5","host":"h","port":1080,"username":"u",
            "password":"p","viaByeDpi":true,"enabled":true,"domains":["a.com"]},"apps":["a.b"]}]"#;
        let routes: Vec<Route> = serde_json::from_str(json).unwrap();
        assert_eq!(routes[0].proxy.kind, Kind::Socks5);
        assert!(routes[0].proxy.via_byedpi);
        assert_eq!(routes[0].apps, vec!["a.b".to_string()]);

        let https: Profile = serde_json::from_str(r#"{"id":"i","type":"HTTPS","host":"h","port":443}"#).unwrap();
        assert_eq!(https.kind, Kind::Https);
        assert!(https.username.is_empty());
    }

    #[tokio::test]
    async fn http_connect_sends_credentials_and_checks_status() {
        use tokio::io::duplex;
        let (mut client, mut server) = duplex(4096);
        let task = tokio::spawn(async move {
            let head = read_head(&mut server).await.unwrap();
            server.write_all(b"HTTP/1.1 200 Connection established\r\n\r\nTUNNEL").await.unwrap();
            head
        });
        http_connect(&mut client, "example.com", 443, Some(("user", "pass"))).await.unwrap();
        let mut rest = [0u8; 6];
        client.read_exact(&mut rest).await.unwrap();
        assert_eq!(&rest, b"TUNNEL");
        let head = task.await.unwrap();
        assert!(head.starts_with("CONNECT example.com:443 HTTP/1.1\r\n"));
        assert!(head.contains("Proxy-Authorization: Basic dXNlcjpwYXNz\r\n"));
    }

    #[tokio::test]
    async fn http_connect_rejects_error_status() {
        use tokio::io::duplex;
        let (mut client, mut server) = duplex(4096);
        tokio::spawn(async move {
            let _ = read_head(&mut server).await;
            let _ = server.write_all(b"HTTP/1.1 407 Proxy Authentication Required\r\n\r\n").await;
        });
        let result = http_connect(&mut client, "example.com", 443, None).await;
        assert!(result.unwrap_err().to_string().contains("407"));
    }
}
