//! Translation pipeline: supervises the connection, streams audio in, fans
//! events out, and feeds decoded TTS PCM to a sink.
//!
//! One pipeline instance = one logical translation run. Audio arrives on an
//! mpsc channel (the producer owns pacing: WAV file streamer, Core Audio tap,
//! …). Subtitle/status events go out on a broadcast channel consumed by CLI
//! and GUI alike — this is the single receive path that replaces the
//! duplicated Translator/TranslatorBridge logic in the Python version.
//!
//! Reconnection: recoverable failures (socket drop, server busy) trigger an
//! exponential-backoff reconnect with a fresh session, buffering up to
//! `max_buffer_chunks` of audio (oldest dropped) during the outage. Fatal
//! failures (bad credentials, bad params) stop the pipeline.

use std::collections::VecDeque;
use std::time::Duration;

use tokio::sync::{broadcast, mpsc};
use tokio::task::JoinHandle;

use crate::client::{ClientError, ClientReceiver, ClientSender, VolcanoClient};
use crate::config::Config;
use crate::decode::SentenceDecoder;
use crate::session::ServerEvent;

/// Volcano status codes that indicate a transient server condition.
const RECOVERABLE_STATUS: &[i32] = &[
    11301,    // LIMIT_QPS
    11303,    // SERVER_BUSY
    11305,    // SERVICE_UNAVAILABLE (gateway)
    55000001, // SERVER_PROCESSING_ERROR ("simul err"; observed transient mid-session)
];

#[derive(Debug, Clone, PartialEq, serde::Serialize)]
#[serde(tag = "name")]
pub enum SessionEvent {
    Connecting,
    Connected { logid: Option<String> },
    SessionStarted { session_id: String },
    SourcePartial { text: String },
    SourceFinal { text: String, start_ms: i32, end_ms: i32 },
    TranslationPartial { text: String },
    TranslationFinal { text: String, start_ms: i32, end_ms: i32 },
    TtsSentenceStart,
    TtsSentenceEnd,
    Reconnecting { attempt: u32, reason: String, delay_ms: u64 },
    Fatal { message: String, logid: Option<String> },
    Finished,
}

/// Receives decoded TTS PCM (24 kHz mono i16) as it streams in.
pub trait PcmSink: Send {
    fn push(&mut self, pcm: &[i16]);
    /// Current sentence is complete.
    fn sentence_end(&mut self) {}
    /// Pipeline finished cleanly; block until buffered audio is delivered.
    /// (Fatal paths skip this so shutdown stays immediate.)
    fn finish(&mut self) {}
}

/// A sink for s2t mode / tests: discards audio.
pub struct NullSink;
impl PcmSink for NullSink {
    fn push(&mut self, _pcm: &[i16]) {}
}

#[derive(Debug, Clone)]
pub struct PipelineOptions {
    /// Audio chunks buffered during an outage (100 ms each; 50 = 5 s).
    pub max_buffer_chunks: usize,
    pub max_reconnect_attempts: u32,
    pub keepalive: Duration,
    /// Test hook: simulate a dropped connection this long after the first
    /// session starts.
    pub simulate_disconnect_after: Option<Duration>,
}

impl Default for PipelineOptions {
    fn default() -> Self {
        Self {
            max_buffer_chunks: 50,
            max_reconnect_attempts: 10,
            keepalive: Duration::from_secs(20),
            simulate_disconnect_after: None,
        }
    }
}

#[derive(Debug, thiserror::Error)]
pub enum PipelineError {
    #[error("fatal: {0}")]
    Fatal(String),
}

pub struct Pipeline;

impl Pipeline {
    /// Spawn the pipeline. `audio_rx` delivers 100 ms PCM chunks (16 kHz mono
    /// s16le); closing it ends the session gracefully.
    pub fn start(
        config: Config,
        audio_rx: mpsc::Receiver<Vec<u8>>,
        sink: Box<dyn PcmSink>,
        options: PipelineOptions,
    ) -> (
        JoinHandle<Result<(), PipelineError>>,
        broadcast::Receiver<SessionEvent>,
    ) {
        let (tx, rx) = broadcast::channel(1024);
        let handle = tokio::spawn(run(config, audio_rx, sink, options, tx));
        (handle, rx)
    }
}

enum SessionOutcome {
    Finished,
    Reconnect(String),
    Fatal(String),
}

async fn run(
    config: Config,
    mut audio_rx: mpsc::Receiver<Vec<u8>>,
    mut sink: Box<dyn PcmSink>,
    options: PipelineOptions,
    tx: broadcast::Sender<SessionEvent>,
) -> Result<(), PipelineError> {
    let emit = |ev: SessionEvent| {
        let _ = tx.send(ev);
    };
    let mut pending: VecDeque<Vec<u8>> = VecDeque::new();
    let mut source_done = false;
    let mut attempt: u32 = 0;
    let mut simulate_disconnect = options.simulate_disconnect_after;

    loop {
        emit(SessionEvent::Connecting);
        let session = match connect_and_start(&config).await {
            Ok((client, logid)) => {
                attempt = 0;
                emit(SessionEvent::Connected {
                    logid: logid.clone(),
                });
                emit(SessionEvent::SessionStarted {
                    session_id: client.session_id.clone(),
                });
                let (sender, receiver) = client.split();
                run_session(
                    &options,
                    sender,
                    receiver,
                    &mut audio_rx,
                    &mut pending,
                    &mut source_done,
                    &mut sink,
                    &tx,
                    simulate_disconnect.take(),
                )
                .await
            }
            Err(e) => classify_connect_error(e),
        };

        match session {
            SessionOutcome::Finished => {
                sink.finish();
                emit(SessionEvent::Finished);
                return Ok(());
            }
            SessionOutcome::Fatal(message) => {
                emit(SessionEvent::Fatal {
                    message: message.clone(),
                    logid: None,
                });
                return Err(PipelineError::Fatal(message));
            }
            SessionOutcome::Reconnect(reason) => {
                attempt += 1;
                if attempt > options.max_reconnect_attempts {
                    let message = format!("重连 {attempt} 次失败，放弃: {reason}");
                    emit(SessionEvent::Fatal {
                        message: message.clone(),
                        logid: None,
                    });
                    return Err(PipelineError::Fatal(message));
                }
                let delay = backoff(attempt);
                emit(SessionEvent::Reconnecting {
                    attempt,
                    reason,
                    delay_ms: delay.as_millis() as u64,
                });
                // Keep draining the source during the outage so capture
                // never blocks; keep only the freshest chunks.
                buffer_during(
                    delay,
                    &mut audio_rx,
                    &mut pending,
                    &mut source_done,
                    options.max_buffer_chunks,
                )
                .await;
                if source_done && pending.is_empty() {
                    // Nothing left to translate; best-effort end.
                    emit(SessionEvent::Finished);
                    return Ok(());
                }
            }
        }
    }
}

async fn connect_and_start(
    config: &Config,
) -> Result<(VolcanoClient, Option<String>), ClientError> {
    let mut client = VolcanoClient::connect(config).await?;
    let logid = client.log_id.clone();
    client
        .start_session(
            config.mode,
            &config.source_language,
            &config.target_language,
        )
        .await?;
    Ok((client, logid))
}

#[allow(clippy::too_many_arguments)]
async fn run_session(
    options: &PipelineOptions,
    mut sender: ClientSender,
    mut receiver: ClientReceiver,
    audio_rx: &mut mpsc::Receiver<Vec<u8>>,
    pending: &mut VecDeque<Vec<u8>>,
    source_done: &mut bool,
    sink: &mut Box<dyn PcmSink>,
    tx: &broadcast::Sender<SessionEvent>,
    simulate_disconnect: Option<Duration>,
) -> SessionOutcome {
    let emit = |ev: SessionEvent| {
        let _ = tx.send(ev);
    };
    let mut decoder = match SentenceDecoder::new() {
        Ok(d) => d,
        Err(e) => return SessionOutcome::Fatal(format!("opus decoder init failed: {e}")),
    };
    let mut decode_broken = false;

    // Flush chunks buffered during an outage.
    while let Some(chunk) = pending.pop_front() {
        if let Err(e) = sender.send_pcm_chunk(chunk).await {
            return SessionOutcome::Reconnect(format!("resend buffered audio failed: {e}"));
        }
    }
    if *source_done {
        if let Err(e) = sender.finish_session().await {
            return SessionOutcome::Reconnect(format!("finish after flush failed: {e}"));
        }
    }

    let mut keepalive = tokio::time::interval(options.keepalive);
    keepalive.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    keepalive.tick().await; // first tick fires immediately; consume it

    // Far-future sleep when simulation is off keeps the select arm uniform.
    let drop_at = tokio::time::sleep(
        simulate_disconnect.unwrap_or(Duration::from_secs(60 * 60 * 24 * 365)),
    );
    tokio::pin!(drop_at);
    let simulate_armed = simulate_disconnect.is_some();

    loop {
        tokio::select! {
            chunk = audio_rx.recv(), if !*source_done => {
                match chunk {
                    Some(c) => {
                        if let Err(e) = sender.send_pcm_chunk(c).await {
                            return SessionOutcome::Reconnect(format!("send audio failed: {e}"));
                        }
                    }
                    None => {
                        *source_done = true;
                        if let Err(e) = sender.finish_session().await {
                            return SessionOutcome::Reconnect(format!("finish failed: {e}"));
                        }
                    }
                }
            }
            _ = keepalive.tick() => {
                if let Err(e) = sender.send_ping().await {
                    return SessionOutcome::Reconnect(format!("keepalive failed: {e}"));
                }
            }
            _ = &mut drop_at, if simulate_armed => {
                return SessionOutcome::Reconnect("simulated disconnect (test hook)".into());
            }
            event = receiver.next_event() => {
                let event = match event {
                    Ok(ev) => ev,
                    Err(e) => {
                        if *source_done {
                            // All audio delivered; missing only the tail of
                            // server events. Treat as best-effort success.
                            tracing::warn!("connection lost after source end: {e}");
                            return SessionOutcome::Finished;
                        }
                        return SessionOutcome::Reconnect(classify_stream_error(e));
                    }
                };
                match event {
                    ServerEvent::SourcePartial { text } =>
                        emit(SessionEvent::SourcePartial { text }),
                    ServerEvent::SourceFinal { text, start_ms, end_ms } =>
                        emit(SessionEvent::SourceFinal { text, start_ms, end_ms }),
                    ServerEvent::TranslationPartial { text } =>
                        emit(SessionEvent::TranslationPartial { text }),
                    ServerEvent::TranslationFinal { text, start_ms, end_ms } =>
                        emit(SessionEvent::TranslationFinal { text, start_ms, end_ms }),
                    ServerEvent::TtsSentenceStart => {
                        decode_broken = decoder.reset().is_err();
                        emit(SessionEvent::TtsSentenceStart);
                    }
                    ServerEvent::TtsChunk { data } => {
                        if !decode_broken {
                            match decoder.push(&data) {
                                Ok(pcm) if !pcm.is_empty() => sink.push(&pcm),
                                Ok(_) => {}
                                Err(e) => {
                                    // Skip the rest of this sentence, recover on next 350.
                                    tracing::warn!("TTS decode error, skipping sentence: {e}");
                                    decode_broken = true;
                                }
                            }
                        }
                    }
                    ServerEvent::TtsSentenceEnd => {
                        sink.sentence_end();
                        emit(SessionEvent::TtsSentenceEnd);
                    }
                    ServerEvent::SessionFinished => return SessionOutcome::Finished,
                    ServerEvent::SessionFailed { status_code, message } => {
                        let desc = format!("session failed: status={status_code} {message}");
                        if RECOVERABLE_STATUS.contains(&status_code) {
                            return SessionOutcome::Reconnect(desc);
                        }
                        return SessionOutcome::Fatal(desc);
                    }
                    ServerEvent::SessionStarted { .. }
                    | ServerEvent::TtsEnded
                    | ServerEvent::Other { .. } => {}
                }
            }
        }
    }
}

/// During a reconnect backoff, keep consuming the audio source into a
/// bounded buffer (drop oldest on overflow).
async fn buffer_during(
    delay: Duration,
    audio_rx: &mut mpsc::Receiver<Vec<u8>>,
    pending: &mut VecDeque<Vec<u8>>,
    source_done: &mut bool,
    max_chunks: usize,
) {
    let deadline = tokio::time::sleep(delay);
    tokio::pin!(deadline);
    loop {
        tokio::select! {
            _ = &mut deadline => return,
            chunk = audio_rx.recv(), if !*source_done => {
                match chunk {
                    Some(c) => {
                        pending.push_back(c);
                        while pending.len() > max_chunks {
                            pending.pop_front();
                        }
                    }
                    None => *source_done = true,
                }
            }
            else => return,
        }
    }
}

fn classify_connect_error(e: ClientError) -> SessionOutcome {
    match &e {
        ClientError::SessionFailed {
            status_code,
            message,
        } => {
            let desc = format!("start session failed: status={status_code} {message}");
            if RECOVERABLE_STATUS.contains(status_code) {
                SessionOutcome::Reconnect(desc)
            } else {
                SessionOutcome::Fatal(desc)
            }
        }
        ClientError::WebSocket(ws) => {
            use tokio_tungstenite::tungstenite::Error as WsError;
            match ws.as_ref() {
                // Handshake rejected (401/403 bad credentials etc.).
                WsError::Http(resp) if resp.status().is_client_error() => {
                    SessionOutcome::Fatal(format!("握手被拒绝 (HTTP {}): 请检查 API 凭据", resp.status()))
                }
                _ => SessionOutcome::Reconnect(format!("connect failed: {ws}")),
            }
        }
        _ => SessionOutcome::Reconnect(format!("connect failed: {e}")),
    }
}

fn classify_stream_error(e: ClientError) -> String {
    format!("connection lost: {e}")
}

fn backoff(attempt: u32) -> Duration {
    let ms = 500u64.saturating_mul(1 << (attempt - 1).min(6)); // 0.5s .. 32s
    Duration::from_millis(ms.min(30_000))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn backoff_grows_and_caps() {
        assert_eq!(backoff(1), Duration::from_millis(500));
        assert_eq!(backoff(2), Duration::from_millis(1000));
        assert_eq!(backoff(10), Duration::from_millis(30_000));
    }

    #[tokio::test]
    async fn buffer_during_keeps_freshest_chunks() {
        let (tx, mut rx) = mpsc::channel(64);
        for i in 0..10u8 {
            tx.send(vec![i]).await.unwrap();
        }
        drop(tx);
        let mut pending = VecDeque::new();
        let mut done = false;
        buffer_during(
            Duration::from_millis(50),
            &mut rx,
            &mut pending,
            &mut done,
            4,
        )
        .await;
        assert!(done);
        assert_eq!(pending.len(), 4);
        assert_eq!(pending.front().unwrap()[0], 6); // oldest dropped
    }
}
