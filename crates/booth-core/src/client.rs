//! WebSocket client for the Volcano AST service.
//!
//! Credentials travel as HTTP
//! headers on the handshake, frames are bare protobuf, and the server's
//! `X-Tt-Logid` response header is kept for troubleshooting.

use futures_util::{SinkExt, StreamExt};
use std::time::Duration;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpStream;
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::http::{HeaderValue, Request};
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::{connect_async_with_config, MaybeTlsStream, WebSocketStream};
use uuid::Uuid;

use crate::config::{AuthMode, Config, WS_URL};
use crate::frames;
use crate::session::ServerEvent;

#[derive(Debug, thiserror::Error)]
pub enum ClientError {
    #[error("websocket error: {0}")]
    WebSocket(#[from] Box<tokio_tungstenite::tungstenite::Error>),
    #[error("连接超时，请检查网络后重试")]
    Timeout,
    #[error("connection closed by server")]
    ConnectionClosed,
    #[error("protocol error: {0}")]
    Protocol(String),
    #[error("session failed (status {status_code}): {message}")]
    SessionFailed { status_code: i32, message: String },
}

impl From<tokio_tungstenite::tungstenite::Error> for ClientError {
    fn from(e: tokio_tungstenite::tungstenite::Error) -> Self {
        ClientError::WebSocket(Box::new(e))
    }
}

pub struct VolcanoClient<S = MaybeTlsStream<TcpStream>> {
    ws: WebSocketStream<S>,
    /// Session ID: client-generated UUID, replaced by the server's if it
    /// returns a non-empty one.
    pub session_id: String,
    /// Server-assigned request log ID (`X-Tt-Logid`), for support tickets.
    pub log_id: Option<String>,
    pub connect_id: String,
}

fn handshake(config: &Config, connect_id: &str) -> Result<Request<()>, ClientError> {
    config
        .validate()
        .map_err(|e| ClientError::Protocol(e.to_string()))?;
    let mut request = WS_URL
        .into_client_request()
        .map_err(|e| ClientError::Protocol(format!("bad URL: {e}")))?;
    let headers = request.headers_mut();
    let header = |v: &str| {
        v.parse::<HeaderValue>()
            .map_err(|_| ClientError::Protocol("invalid credential header".into()))
    };
    let secret = |v: &str| {
        let mut value = header(v)?;
        value.set_sensitive(true);
        Ok::<_, ClientError>(value)
    };
    match config.auth_mode() {
        AuthMode::ApiKey => {
            headers.insert("X-Api-Key", secret(&config.api_key)?);
        }
        AuthMode::Legacy => {
            headers.insert("X-Api-App-Key", secret(&config.app_key)?);
            headers.insert("X-Api-Access-Key", secret(&config.access_key)?);
        }
    }
    headers.insert("X-Api-Resource-Id", header(&config.resource_id)?);
    headers.insert("X-Api-Connect-Id", header(connect_id)?);
    Ok(request)
}

impl VolcanoClient {
    /// Validate credentials and language pair without opening audio devices.
    pub async fn check(config: &Config) -> Result<(), ClientError> {
        let mut client = Self::connect(config).await?;
        client.start_session(config).await?;
        client.close().await;
        Ok(())
    }

    /// Open the WebSocket with credential headers. Does not start a session.
    pub async fn connect(config: &Config) -> Result<Self, ClientError> {
        // rustls requires a process-level crypto provider; pick ring once.
        static CRYPTO: std::sync::Once = std::sync::Once::new();
        CRYPTO.call_once(|| {
            let _ = rustls::crypto::ring::default_provider().install_default();
        });

        let connect_id = Uuid::new_v4().to_string();
        let request = handshake(config, &connect_id)?;

        let ws_config = WebSocketConfig::default()
            .max_message_size(Some(256 * 1024 * 1024))
            .max_frame_size(Some(64 * 1024 * 1024));

        let (ws, response) = timeout(
            Duration::from_secs(10),
            connect_async_with_config(request, Some(ws_config), true),
        )
        .await
        .map_err(|_| ClientError::Timeout)??;
        let log_id = response
            .headers()
            .get("X-Tt-Logid")
            .and_then(|v| v.to_str().ok())
            .map(String::from);
        tracing::info!(logid = log_id.as_deref().unwrap_or("-"), "connected");

        Ok(Self {
            ws,
            session_id: String::new(),
            log_id,
            connect_id,
        })
    }
}

impl<S: AsyncRead + AsyncWrite + Unpin> VolcanoClient<S> {
    #[cfg(test)]
    pub(crate) fn for_test(ws: WebSocketStream<S>) -> Self {
        Self {
            ws,
            session_id: String::new(),
            log_id: None,
            connect_id: String::new(),
        }
    }

    /// Send StartSession and wait for SessionStarted.
    pub async fn start_session(&mut self, config: &Config) -> Result<String, ClientError> {
        self.session_id = Uuid::new_v4().to_string();
        let frame = frames::start_session(&self.session_id, config)
            .map_err(|e| ClientError::Protocol(e.to_string()))?;
        let event = timeout(Duration::from_secs(10), async {
            self.ws.send(WsMessage::Binary(frame.into())).await?;
            self.next_event().await
        })
        .await
        .map_err(|_| ClientError::Timeout)??;

        match event {
            ServerEvent::SessionStarted { session_id } => {
                // Server may return an empty session id; keep our UUID then.
                if !session_id.is_empty() {
                    self.session_id = session_id;
                }
                tracing::info!(session_id = %self.session_id, "session started");
                Ok(self.session_id.clone())
            }
            ServerEvent::SessionFailed {
                status_code,
                message,
            } => Err(ClientError::SessionFailed {
                status_code,
                message,
            }),
            other => Err(ClientError::Protocol(format!(
                "expected SessionStarted, got {}",
                other.name()
            ))),
        }
    }

    pub async fn close(mut self) {
        let _ = timeout(Duration::from_secs(1), self.ws.close(None)).await;
    }

    async fn send(&mut self, message: WsMessage) -> Result<(), ClientError> {
        timeout(Duration::from_secs(5), self.ws.send(message))
            .await
            .map_err(|_| ClientError::Timeout)??;
        Ok(())
    }

    pub async fn send_pcm_chunk(&mut self, pcm: Vec<u8>) -> Result<(), ClientError> {
        let frame = frames::task_request(&self.session_id, pcm);
        self.send(WsMessage::Binary(frame.into())).await
    }

    pub async fn finish_session(&mut self) -> Result<(), ClientError> {
        let frame = frames::finish_session(&self.session_id);
        self.send(WsMessage::Binary(frame.into())).await
    }

    pub async fn send_ping(&mut self) -> Result<(), ClientError> {
        self.send(WsMessage::Ping(Default::default())).await
    }

    pub async fn next_event(&mut self) -> Result<ServerEvent, ClientError> {
        loop {
            if let Some(event) = self.receive().await? {
                return Ok(event);
            }
        }
    }

    /// None represents a pong, which is useful even during long silences.
    pub(crate) async fn receive(&mut self) -> Result<Option<ServerEvent>, ClientError> {
        loop {
            let msg = self
                .ws
                .next()
                .await
                .ok_or(ClientError::ConnectionClosed)??;
            match msg {
                WsMessage::Binary(data) => {
                    return ServerEvent::from_frame(&data)
                        .map(Some)
                        .map_err(|e| ClientError::Protocol(e.to_string()));
                }
                WsMessage::Close(frame) => {
                    tracing::debug!(?frame, "server closed connection");
                    return Err(ClientError::ConnectionClosed);
                }
                WsMessage::Pong(_) => return Ok(None),
                _ => continue,
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn handshake_rejects_invalid_pair_and_terms_before_connecting() {
        let mut c = Config {
            api_key: "test".into(),
            source_language: "fr".into(),
            target_language: "ja".into(),
            ..Config::default()
        };
        assert!(handshake(&c, "test").is_err());
        c.target_language = "en".into();
        assert!(handshake(&c, "test").is_ok());
        c.source_language = "en".into();
        c.target_language = "zh".into();
        c.en_zh_terms = "private = ".into();
        assert!(handshake(&c, "test").is_err());
    }

    #[test]
    fn handshake_sends_only_selected_credentials_and_masks_debug_output() {
        let mut c = Config {
            api_key: "private-single".into(),
            app_key: "private-app".into(),
            access_key: "private-access".into(),
            en_zh_terms: "private-term".into(),
            ..Config::default()
        };
        let api = handshake(&c, "test").unwrap();
        assert_eq!(api.headers()["X-Api-Key"], "private-single");
        assert!(!api.headers().contains_key("X-Api-App-Key"));
        assert!(!api.headers().contains_key("X-Api-Access-Key"));
        c.auth_mode = Some(AuthMode::Legacy);
        let legacy = handshake(&c, "test").unwrap();
        assert_eq!(legacy.headers()["X-Api-App-Key"], "private-app");
        assert_eq!(legacy.headers()["X-Api-Access-Key"], "private-access");
        assert!(!legacy.headers().contains_key("X-Api-Key"));
        for request in [api, legacy] {
            assert_eq!(
                request.headers()["X-Api-Resource-Id"],
                "volc.service_type.10053"
            );
            assert_eq!(request.headers()["X-Api-Connect-Id"], "test");
            assert!(!format!("{request:?}").contains("private-"));
        }
    }
}
