//! WebSocket client for the Volcano AST service.
//!
//! Mirrors the Python `VolcanoClient` behavior: credentials travel as HTTP
//! headers on the handshake, frames are bare protobuf, and the server's
//! `X-Tt-Logid` response header is kept for troubleshooting.

use futures_util::{SinkExt, StreamExt};
use tokio::net::TcpStream;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::{connect_async_with_config, MaybeTlsStream, WebSocketStream};
use uuid::Uuid;

use crate::config::{Config, Mode, WS_URL};
use crate::frames;
use crate::session::ServerEvent;

#[derive(Debug, thiserror::Error)]
pub enum ClientError {
    #[error("websocket error: {0}")]
    WebSocket(#[from] Box<tokio_tungstenite::tungstenite::Error>),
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

pub struct VolcanoClient {
    ws: WebSocketStream<MaybeTlsStream<TcpStream>>,
    /// Session ID: client-generated UUID, replaced by the server's if it
    /// returns a non-empty one.
    pub session_id: String,
    /// Server-assigned request log ID (`X-Tt-Logid`), for support tickets.
    pub log_id: Option<String>,
    pub connect_id: String,
}

impl VolcanoClient {
    /// Open the WebSocket with credential headers. Does not start a session.
    pub async fn connect(config: &Config) -> Result<Self, ClientError> {
        // rustls requires a process-level crypto provider; pick ring once.
        static CRYPTO: std::sync::Once = std::sync::Once::new();
        CRYPTO.call_once(|| {
            let _ = rustls::crypto::ring::default_provider().install_default();
        });

        let connect_id = Uuid::new_v4().to_string();
        let mut request = WS_URL
            .into_client_request()
            .map_err(|e| ClientError::Protocol(format!("bad URL: {e}")))?;
        let headers = request.headers_mut();
        let header = |v: &str| {
            v.parse()
                .map_err(|_| ClientError::Protocol(format!("invalid header value: {v:?}")))
        };
        headers.insert("X-Api-App-Key", header(&config.app_key)?);
        headers.insert("X-Api-Access-Key", header(&config.access_key)?);
        headers.insert("X-Api-Resource-Id", header(&config.resource_id)?);
        headers.insert("X-Api-Connect-Id", header(&connect_id)?);

        // Python uses max_size=1GB; the server can send large frames.
        let ws_config = WebSocketConfig::default()
            .max_message_size(Some(256 * 1024 * 1024))
            .max_frame_size(Some(64 * 1024 * 1024));

        let (ws, response) = connect_async_with_config(request, Some(ws_config), false).await?;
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

    /// Send StartSession and wait for SessionStarted.
    pub async fn start_session(
        &mut self,
        mode: Mode,
        source_language: &str,
        target_language: &str,
    ) -> Result<String, ClientError> {
        self.session_id = Uuid::new_v4().to_string();
        let frame = frames::start_session(&self.session_id, mode, source_language, target_language);
        self.ws.send(WsMessage::Binary(frame.into())).await?;

        match self.next_event().await? {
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

    /// Send one 100 ms PCM chunk (16 kHz mono s16le, no WAV header).
    pub async fn send_pcm_chunk(&mut self, pcm: Vec<u8>) -> Result<(), ClientError> {
        let frame = frames::task_request(&self.session_id, pcm);
        Ok(self.ws.send(WsMessage::Binary(frame.into())).await?)
    }

    /// Send FinishSession. The server keeps sending events until
    /// SessionFinished; keep calling `next_event`.
    pub async fn finish_session(&mut self) -> Result<(), ClientError> {
        let frame = frames::finish_session(&self.session_id);
        Ok(self.ws.send(WsMessage::Binary(frame.into())).await?)
    }

    pub async fn send_ping(&mut self) -> Result<(), ClientError> {
        Ok(self.ws.send(WsMessage::Ping(Vec::new().into())).await?)
    }

    /// Receive the next server event, skipping non-binary frames.
    pub async fn next_event(&mut self) -> Result<ServerEvent, ClientError> {
        loop {
            let msg = self
                .ws
                .next()
                .await
                .ok_or(ClientError::ConnectionClosed)??;
            match msg {
                WsMessage::Binary(data) => {
                    return ServerEvent::from_frame(&data)
                        .map_err(|e| ClientError::Protocol(e.to_string()));
                }
                WsMessage::Close(frame) => {
                    tracing::debug!(?frame, "server closed connection");
                    return Err(ClientError::ConnectionClosed);
                }
                // Pongs / pings / text frames are not part of the protocol.
                _ => continue,
            }
        }
    }

    pub async fn close(mut self) {
        let _ = self.ws.close(None).await;
    }

    /// Split into independently-owned send/receive halves for concurrent
    /// uplink/downlink tasks. Call after `start_session`.
    pub fn split(self) -> (ClientSender, ClientReceiver) {
        let (sink, stream) = self.ws.split();
        (
            ClientSender {
                sink,
                session_id: self.session_id,
            },
            ClientReceiver { stream },
        )
    }
}

pub struct ClientSender {
    sink: futures_util::stream::SplitSink<WebSocketStream<MaybeTlsStream<TcpStream>>, WsMessage>,
    session_id: String,
}

impl ClientSender {
    pub async fn send_pcm_chunk(&mut self, pcm: Vec<u8>) -> Result<(), ClientError> {
        let frame = frames::task_request(&self.session_id, pcm);
        Ok(self.sink.send(WsMessage::Binary(frame.into())).await?)
    }

    pub async fn finish_session(&mut self) -> Result<(), ClientError> {
        let frame = frames::finish_session(&self.session_id);
        Ok(self.sink.send(WsMessage::Binary(frame.into())).await?)
    }

    pub async fn send_ping(&mut self) -> Result<(), ClientError> {
        Ok(self.sink.send(WsMessage::Ping(Vec::new().into())).await?)
    }
}

pub struct ClientReceiver {
    stream: futures_util::stream::SplitStream<WebSocketStream<MaybeTlsStream<TcpStream>>>,
}

impl ClientReceiver {
    pub async fn next_event(&mut self) -> Result<ServerEvent, ClientError> {
        loop {
            let msg = self
                .stream
                .next()
                .await
                .ok_or(ClientError::ConnectionClosed)??;
            match msg {
                WsMessage::Binary(data) => {
                    return ServerEvent::from_frame(&data)
                        .map_err(|e| ClientError::Protocol(e.to_string()));
                }
                WsMessage::Close(frame) => {
                    tracing::debug!(?frame, "server closed connection");
                    return Err(ClientError::ConnectionClosed);
                }
                _ => continue,
            }
        }
    }
}
