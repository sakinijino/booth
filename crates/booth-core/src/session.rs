//! Parsing of server `TranslateResponse` frames into typed events.

use booth_proto::ast::TranslateResponse;
use booth_proto::event::Type as EventType;
use prost::Message;

/// A decoded downlink event from the AST service.
#[derive(Debug, Clone, PartialEq)]
pub enum ServerEvent {
    SessionStarted {
        /// May be empty — server sometimes omits it; caller keeps its own UUID.
        session_id: String,
    },
    SessionFinished,
    SessionFailed {
        status_code: i32,
        message: String,
    },
    /// 350 — new TTS sentence; reset the sentence decoder.
    TtsSentenceStart,
    /// 352 — Ogg Opus fragment of the current sentence.
    TtsChunk {
        data: Vec<u8>,
    },
    /// 351 — sentence complete.
    TtsSentenceEnd,
    /// 359 — no more TTS for this session.
    TtsEnded,
    /// 651 — partial source-language recognition.
    SourcePartial {
        text: String,
    },
    /// 652 — final source-language sentence.
    SourceFinal {
        text: String,
        start_ms: i32,
        end_ms: i32,
    },
    /// 654 — partial translation.
    TranslationPartial {
        text: String,
    },
    /// 655 — final translation sentence.
    TranslationFinal {
        text: String,
        start_ms: i32,
        end_ms: i32,
    },
    /// Anything we don't consume (653 TranslationSubtitleStart, usage events…).
    Other {
        event: i32,
        text: String,
    },
}

#[derive(Debug, thiserror::Error)]
#[error("failed to decode TranslateResponse: {0}")]
pub struct DecodeError(#[from] prost::DecodeError);

impl ServerEvent {
    pub fn from_frame(frame: &[u8]) -> Result<Self, DecodeError> {
        let response = TranslateResponse::decode(frame)?;
        Ok(Self::from_response(response))
    }

    pub fn from_response(response: TranslateResponse) -> Self {
        let meta = response.response_meta.unwrap_or_default();
        match EventType::try_from(response.event) {
            Ok(EventType::SessionStarted) => ServerEvent::SessionStarted {
                session_id: meta.session_id,
            },
            Ok(EventType::SessionFinished | EventType::SessionCanceled) => {
                ServerEvent::SessionFinished
            }
            Ok(EventType::SessionFailed | EventType::ConnectionFailed) => {
                ServerEvent::SessionFailed {
                    status_code: meta.status_code,
                    message: meta.message,
                }
            }
            Ok(EventType::TtsSentenceStart) => ServerEvent::TtsSentenceStart,
            Ok(EventType::TtsResponse) => ServerEvent::TtsChunk {
                data: response.data,
            },
            Ok(EventType::TtsSentenceEnd) => ServerEvent::TtsSentenceEnd,
            Ok(EventType::TtsEnded) => ServerEvent::TtsEnded,
            Ok(EventType::SourceSubtitleResponse) => ServerEvent::SourcePartial {
                text: response.text,
            },
            Ok(EventType::SourceSubtitleEnd) => ServerEvent::SourceFinal {
                text: response.text,
                start_ms: response.start_time,
                end_ms: response.end_time,
            },
            Ok(EventType::TranslationSubtitleResponse) => ServerEvent::TranslationPartial {
                text: response.text,
            },
            Ok(EventType::TranslationSubtitleEnd) => ServerEvent::TranslationFinal {
                text: response.text,
                start_ms: response.start_time,
                end_ms: response.end_time,
            },
            _ => ServerEvent::Other {
                event: response.event,
                text: response.text,
            },
        }
    }

    /// Short name for logs/dumps.
    pub fn name(&self) -> &'static str {
        match self {
            ServerEvent::SessionStarted { .. } => "SessionStarted",
            ServerEvent::SessionFinished => "SessionFinished",
            ServerEvent::SessionFailed { .. } => "SessionFailed",
            ServerEvent::TtsSentenceStart => "TTSSentenceStart",
            ServerEvent::TtsChunk { .. } => "TTSResponse",
            ServerEvent::TtsSentenceEnd => "TTSSentenceEnd",
            ServerEvent::TtsEnded => "TTSEnded",
            ServerEvent::SourcePartial { .. } => "SourceSubtitleResponse",
            ServerEvent::SourceFinal { .. } => "SourceSubtitleEnd",
            ServerEvent::TranslationPartial { .. } => "TranslationSubtitleResponse",
            ServerEvent::TranslationFinal { .. } => "TranslationSubtitleEnd",
            ServerEvent::Other { .. } => "Other",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use booth_proto::common::ResponseMeta;

    fn response(event: EventType) -> TranslateResponse {
        TranslateResponse {
            event: event as i32,
            ..Default::default()
        }
    }

    #[test]
    fn maps_subtitle_events() {
        let mut r = response(EventType::SourceSubtitleEnd);
        r.text = "hello".into();
        r.start_time = 10;
        r.end_time = 990;
        assert_eq!(
            ServerEvent::from_response(r),
            ServerEvent::SourceFinal {
                text: "hello".into(),
                start_ms: 10,
                end_ms: 990
            }
        );

        let mut r = response(EventType::TranslationSubtitleResponse);
        r.text = "你".into();
        assert_eq!(
            ServerEvent::from_response(r),
            ServerEvent::TranslationPartial { text: "你".into() }
        );
    }

    #[test]
    fn maps_tts_chunk_with_data() {
        let mut r = response(EventType::TtsResponse);
        r.data = vec![0x4f, 0x67, 0x67, 0x53];
        assert!(matches!(
            ServerEvent::from_response(r),
            ServerEvent::TtsChunk { data } if data.len() == 4
        ));
    }

    #[test]
    fn connection_failure_reaches_the_same_retry_policy_as_a_session_failure() {
        let mut r = response(EventType::ConnectionFailed);
        r.response_meta = Some(ResponseMeta {
            status_code: 45000081,
            ..Default::default()
        });
        assert!(matches!(
            ServerEvent::from_response(r),
            ServerEvent::SessionFailed {
                status_code: 45000081,
                ..
            }
        ));
        assert_eq!(
            ServerEvent::from_response(response(EventType::SessionCanceled)),
            ServerEvent::SessionFinished
        );
    }

    #[test]
    fn session_failed_carries_meta() {
        let mut r = response(EventType::SessionFailed);
        r.response_meta = Some(ResponseMeta {
            status_code: 11200,
            message: "permission denied".into(),
            ..Default::default()
        });
        assert_eq!(
            ServerEvent::from_response(r),
            ServerEvent::SessionFailed {
                status_code: 11200,
                message: "permission denied".into()
            }
        );
    }

    #[test]
    fn frame_roundtrip() {
        let mut r = response(EventType::SessionStarted);
        r.response_meta = Some(ResponseMeta {
            session_id: "sid".into(),
            ..Default::default()
        });
        let bytes = r.encode_to_vec();
        assert_eq!(
            ServerEvent::from_frame(&bytes).unwrap(),
            ServerEvent::SessionStarted {
                session_id: "sid".into()
            }
        );
    }
}
