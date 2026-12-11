//! Minimal WebSocket client (RFC 6455): the upgrade handshake and binary framing, nothing else.
//! The stream is used as two halves so uploads and downloads never wait for each other.

use crate::socks::err;
use crate::upstream::read_head;
use base64::Engine as _;
use sha1::{Digest, Sha1};
use std::io;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

const GUID: &str = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
/// Largest frame or message accepted, Telegram sends at most 1 MiB parts.
const MAX_MESSAGE: usize = 4 * 1024 * 1024;

#[derive(Debug)]
pub enum Failure {
    /// The server answered with a redirect: Telegram has taken the WebSocket path away for this DC.
    Redirect(u16),
    Other(String),
}

impl From<io::Error> for Failure {
    fn from(e: io::Error) -> Self {
        Failure::Other(e.to_string())
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum Event {
    Data(Vec<u8>),
    Ping(Vec<u8>),
    Close,
}

pub type DynRead = Box<dyn AsyncRead + Unpin + Send>;
pub type DynWrite = Box<dyn AsyncWrite + Unpin + Send>;
pub type WsPair = (WsReader<DynRead>, WsWriter<DynWrite>);

pub struct WsReader<R> {
    io: R,
    message: Vec<u8>,
}

pub struct WsWriter<W> {
    io: W,
}

fn random_bytes<const N: usize>() -> [u8; N] {
    let mut out = [0u8; N];
    getrandom::getrandom(&mut out).expect("the system random generator is available");
    out
}

pub(crate) fn accept_key(key: &str) -> String {
    let mut hash = Sha1::new();
    hash.update(key.as_bytes());
    hash.update(GUID.as_bytes());
    base64::engine::general_purpose::STANDARD.encode(hash.finalize())
}

/// Performs the upgrade on a connected (TLS) stream. Telegram wants the `binary` subprotocol and the
/// web client's Origin.
pub async fn handshake<S>(mut stream: S, host: &str, path: &str) -> Result<WsPair, Failure>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let key = base64::engine::general_purpose::STANDARD.encode(random_bytes::<16>());
    let request = format!(
        "GET {path} HTTP/1.1\r\nHost: {host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n\
         Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: binary\r\n\
         Origin: https://web.telegram.org\r\n\
         User-Agent: Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36\r\n\r\n"
    );
    stream.write_all(request.as_bytes()).await.map_err(Failure::from)?;
    let head = read_head(&mut stream).await.map_err(Failure::from)?;

    let status = head
        .lines()
        .next()
        .and_then(|line| line.split_whitespace().nth(1))
        .and_then(|code| code.parse::<u16>().ok())
        .ok_or_else(|| Failure::Other("bad HTTP response".into()))?;
    if matches!(status, 301 | 302 | 303 | 307 | 308) {
        return Err(Failure::Redirect(status));
    }
    if status != 101 {
        return Err(Failure::Other(format!("unexpected HTTP status {}", status)));
    }
    let expected = accept_key(&key);
    let accepted = head.lines().any(|line| {
        line.split_once(':')
            .map(|(name, value)| name.trim().eq_ignore_ascii_case("sec-websocket-accept") && value.trim() == expected)
            .unwrap_or(false)
    });
    if !accepted {
        return Err(Failure::Other("invalid Sec-WebSocket-Accept".into()));
    }

    let (read, write) = tokio::io::split(stream);
    let read: DynRead = Box::new(read);
    let write: DynWrite = Box::new(write);
    Ok((WsReader { io: read, message: Vec::new() }, WsWriter { io: write }))
}

impl<W: AsyncWrite + Unpin> WsWriter<W> {
    async fn frame(&mut self, opcode: u8, payload: &[u8]) -> io::Result<()> {
        let mut out = Vec::with_capacity(payload.len() + 14);
        out.push(0x80 | opcode);
        let len = payload.len();
        if len < 126 {
            out.push(0x80 | len as u8);
        } else if len <= 0xffff {
            out.push(0x80 | 126);
            out.extend_from_slice(&(len as u16).to_be_bytes());
        } else {
            out.push(0x80 | 127);
            out.extend_from_slice(&(len as u64).to_be_bytes());
        }
        let mask = random_bytes::<4>();
        out.extend_from_slice(&mask);
        out.extend(payload.iter().enumerate().map(|(i, b)| b ^ mask[i % 4]));
        self.io.write_all(&out).await?;
        self.io.flush().await
    }

    pub async fn send_binary(&mut self, payload: &[u8]) -> io::Result<()> {
        self.frame(0x2, payload).await
    }

    pub async fn send_pong(&mut self, payload: &[u8]) -> io::Result<()> {
        // control frames carry at most 125 bytes
        self.frame(0xA, &payload[..payload.len().min(125)]).await
    }

    pub async fn send_close(&mut self) -> io::Result<()> {
        self.frame(0x8, &[0x03, 0xE8]).await
    }
}

impl<R> WsReader<R> {
    #[cfg(test)]
    pub(crate) fn for_test(io: R) -> Self {
        WsReader { io, message: Vec::new() }
    }
}

impl<R: AsyncRead + Unpin> WsReader<R> {
    /// The next event. Fragmented messages are reassembled; text messages are delivered as data.
    pub async fn next(&mut self) -> io::Result<Event> {
        loop {
            let mut head = [0u8; 2];
            match self.io.read_exact(&mut head).await {
                Ok(_) => {}
                Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(Event::Close),
                Err(e) => return Err(e),
            }
            let fin = head[0] & 0x80 != 0;
            let opcode = head[0] & 0x0f;
            let masked = head[1] & 0x80 != 0;
            let len = match head[1] & 0x7f {
                126 => self.io.read_u16().await? as usize,
                127 => {
                    let wide = self.io.read_u64().await?;
                    if wide > MAX_MESSAGE as u64 {
                        return Err(err("frame too large"));
                    }
                    wide as usize
                }
                short => short as usize,
            };
            if len > MAX_MESSAGE || self.message.len() + len > MAX_MESSAGE {
                return Err(err("message too large"));
            }
            let mut mask = [0u8; 4];
            if masked {
                self.io.read_exact(&mut mask).await?;
            }
            let mut payload = vec![0u8; len];
            self.io.read_exact(&mut payload).await?;
            if masked {
                for (i, byte) in payload.iter_mut().enumerate() {
                    *byte ^= mask[i % 4];
                }
            }

            match opcode {
                0x0 | 0x1 | 0x2 => {
                    self.message.extend_from_slice(&payload);
                    if fin {
                        return Ok(Event::Data(std::mem::take(&mut self.message)));
                    }
                }
                0x8 => return Ok(Event::Close),
                0x9 => return Ok(Event::Ping(payload)),
                0xA => {}
                _ => return Err(err("unsupported WebSocket opcode")),
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::duplex;

    /// An unmasked server frame.
    fn server_frame(opcode: u8, fin: bool, payload: &[u8]) -> Vec<u8> {
        let mut out = vec![if fin { 0x80 } else { 0 } | opcode];
        if payload.len() < 126 {
            out.push(payload.len() as u8);
        } else {
            out.push(126);
            out.extend_from_slice(&(payload.len() as u16).to_be_bytes());
        }
        out.extend_from_slice(payload);
        out
    }

    #[test]
    fn accept_key_matches_the_rfc_example() {
        assert_eq!(accept_key("dGhlIHNhbXBsZSBub25jZQ=="), "s3pPLMBiTxaQ9kYGzzhZRbK+xOo=");
    }

    #[tokio::test]
    async fn handshake_and_frames_against_a_mock_server() {
        let (client, mut server) = duplex(65536);
        let task = tokio::spawn(async move {
            let head = read_head(&mut server).await.unwrap();
            let key = head
                .lines()
                .find_map(|l| l.strip_prefix("Sec-WebSocket-Key: "))
                .unwrap()
                .trim()
                .to_string();
            assert!(head.starts_with("GET /apiws HTTP/1.1\r\n"));
            assert!(head.contains("Host: kws2.web.telegram.org\r\n"));
            assert!(head.contains("Sec-WebSocket-Protocol: binary\r\n"));
            assert!(head.contains("Origin: https://web.telegram.org\r\n"));
            let reply = format!(
                "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {}\r\n\r\n",
                accept_key(&key)
            );
            server.write_all(reply.as_bytes()).await.unwrap();

            // a client frame must be masked
            let mut head2 = [0u8; 2];
            server.read_exact(&mut head2).await.unwrap();
            assert_eq!(head2[0], 0x82);
            assert_ne!(head2[1] & 0x80, 0);
            let len = (head2[1] & 0x7f) as usize;
            let mut mask = [0u8; 4];
            server.read_exact(&mut mask).await.unwrap();
            let mut payload = vec![0u8; len];
            server.read_exact(&mut payload).await.unwrap();
            for (i, b) in payload.iter_mut().enumerate() {
                *b ^= mask[i % 4];
            }
            assert_eq!(payload, b"ping-data");

            // fragmented message, a ping in between, then a close
            server.write_all(&server_frame(0x2, false, b"ab")).await.unwrap();
            server.write_all(&server_frame(0x9, true, b"p")).await.unwrap();
            server.write_all(&server_frame(0x0, true, b"cd")).await.unwrap();
            server.write_all(&server_frame(0x8, true, &[])).await.unwrap();
        });

        let (mut reader, mut writer) = handshake(client, "kws2.web.telegram.org", "/apiws").await.unwrap();
        writer.send_binary(b"ping-data").await.unwrap();
        assert_eq!(reader.next().await.unwrap(), Event::Ping(b"p".to_vec()));
        assert_eq!(reader.next().await.unwrap(), Event::Data(b"abcd".to_vec()));
        assert_eq!(reader.next().await.unwrap(), Event::Close);
        task.await.unwrap();
    }

    #[tokio::test]
    async fn a_redirect_is_reported_as_such() {
        let (client, mut server) = duplex(4096);
        tokio::spawn(async move {
            let _ = read_head(&mut server).await;
            let _ = server.write_all(b"HTTP/1.1 302 Found\r\nLocation: https://x\r\n\r\n").await;
        });
        match handshake(client, "h", "/apiws").await {
            Err(Failure::Redirect(302)) => {}
            other => panic!("expected a redirect, got {:?}", other.err()),
        }
    }

    #[tokio::test]
    async fn a_wrong_accept_key_is_rejected() {
        let (client, mut server) = duplex(4096);
        tokio::spawn(async move {
            let _ = read_head(&mut server).await;
            let _ = server
                .write_all(b"HTTP/1.1 101 Switching Protocols\r\nSec-WebSocket-Accept: AAAA\r\n\r\n")
                .await;
        });
        assert!(matches!(handshake(client, "h", "/apiws").await, Err(Failure::Other(_))));
    }
}
