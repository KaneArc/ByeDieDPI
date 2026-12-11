//! TLS for upstream HTTPS proxies and the Telegram WebSocket endpoints.
//!
//! Certificates are always verified against the bundled Mozilla roots, there is no switch to turn that off.
//! One client config is shared by every connection so repeat connections can resume TLS sessions.

use std::io;
use std::sync::{Arc, OnceLock};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio_rustls::rustls::client::Resumption;
use tokio_rustls::rustls::pki_types::ServerName;
use tokio_rustls::rustls::{ClientConfig, RootCertStore};
use tokio_rustls::TlsConnector;

static CONFIG: OnceLock<Arc<ClientConfig>> = OnceLock::new();

/// Sessions kept for resumption, one per host name.
const SESSION_CACHE: usize = 256;

pub fn client_config() -> Arc<ClientConfig> {
    CONFIG
        .get_or_init(|| {
            let mut roots = RootCertStore::empty();
            roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
            let provider = Arc::new(rustls::crypto::ring::default_provider());
            let mut config = ClientConfig::builder_with_provider(provider)
                .with_safe_default_protocol_versions()
                .expect("ring supports the default protocol versions")
                .with_root_certificates(roots)
                .with_no_client_auth();
            config.resumption = Resumption::in_memory_sessions(SESSION_CACHE);
            Arc::new(config)
        })
        .clone()
}

/// TLS handshake with [`host`] as SNI and as the name the certificate must match (an IP address works too).
pub async fn wrap<S>(stream: S, host: &str) -> io::Result<tokio_rustls::client::TlsStream<S>>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let name = ServerName::try_from(host.to_owned())
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "invalid TLS server name"))?;
    TlsConnector::from(client_config()).connect(name, stream).await
}
