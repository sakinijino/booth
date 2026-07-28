//! Wire-frame builders for the Volcano AST protocol.
//!
//! Field-for-field port of the Python `volcano_client.py` request
//! construction. The Python implementation is the behavioral reference: the
//! server accepts these exact shapes, so oddities are intentional —
//! `source_audio.format` says `"wav"` but `binary_data` carries raw s16le PCM
//! without a WAV header, and credentials never appear in `RequestMeta` (they
//! travel as HTTP headers during the WebSocket handshake).

use booth_proto::ast::{ReqParams, TranslateRequest};
use booth_proto::common::RequestMeta;
use booth_proto::event::Type as EventType;
use booth_proto::understanding::{Audio, User};
use prost::Message;

use crate::config::Mode;

pub const SOURCE_SAMPLE_RATE: u32 = 16_000;
pub const TARGET_SAMPLE_RATE: u32 = 24_000;
/// Uplink chunk duration (1600 samples @16 kHz mono s16le = 3200 bytes).
pub const CHUNK_MS: u32 = 100;
pub const CHUNK_BYTES: usize = (SOURCE_SAMPLE_RATE as usize / 1000 * CHUNK_MS as usize) * 2;

const CLIENT_ID: &str = "booth_client";

fn meta(session_id: &str) -> Option<RequestMeta> {
    Some(RequestMeta {
        session_id: session_id.to_string(),
        ..Default::default()
    })
}

fn user() -> Option<User> {
    Some(User {
        uid: CLIENT_ID.to_string(),
        did: CLIENT_ID.to_string(),
        ..Default::default()
    })
}

fn source_audio(binary_data: Vec<u8>) -> Option<Audio> {
    Some(Audio {
        format: "wav".to_string(),
        rate: SOURCE_SAMPLE_RATE as i32,
        bits: 16,
        channel: 1,
        binary_data,
        ..Default::default()
    })
}

fn target_audio() -> Option<Audio> {
    Some(Audio {
        format: "ogg_opus".to_string(),
        rate: TARGET_SAMPLE_RATE as i32,
        ..Default::default()
    })
}

pub fn start_session(
    session_id: &str,
    mode: Mode,
    source_language: &str,
    target_language: &str,
) -> Vec<u8> {
    TranslateRequest {
        request_meta: meta(session_id),
        event: EventType::StartSession as i32,
        user: user(),
        source_audio: source_audio(Vec::new()),
        target_audio: target_audio(),
        request: Some(ReqParams {
            mode: mode.as_str().to_string(),
            source_language: source_language.to_string(),
            target_language: target_language.to_string(),
            ..Default::default()
        }),
        ..Default::default()
    }
    .encode_to_vec()
}

pub fn task_request(session_id: &str, pcm: Vec<u8>) -> Vec<u8> {
    TranslateRequest {
        request_meta: meta(session_id),
        event: EventType::TaskRequest as i32,
        user: user(),
        source_audio: source_audio(pcm),
        target_audio: target_audio(),
        ..Default::default()
    }
    .encode_to_vec()
}

pub fn finish_session(session_id: &str) -> Vec<u8> {
    TranslateRequest {
        request_meta: meta(session_id),
        event: EventType::FinishSession as i32,
        user: user(),
        ..Default::default()
    }
    .encode_to_vec()
}

#[cfg(test)]
mod tests {
    use super::*;

    // Golden bytes produced by the Python reference implementation with
    // identical inputs — regenerate with:
    //   uv run --no-project --with "protobuf>=6.31" python scripts/dump_reference_frames.py
    const SESSION_ID: &str = "golden-session-id";
    const PY_START_SESSION: &str = "0a133211676f6c64656e2d73657373696f6e2d696410641a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74220c220377617638807d401048012a0e22086f67675f6f70757338c0bb01320d0a037332731202656e1a027a68";
    const PY_TASK_REQUEST: &str = "0a133211676f6c64656e2d73657373696f6e2d696410c8011a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e742212220377617638807d401048017204010203042a0e22086f67675f6f70757338c0bb01";
    const PY_FINISH: &str = "0a133211676f6c64656e2d73657373696f6e2d696410661a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74";

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn chunk_bytes_matches_python_blocksize() {
        // Python: BLOCKSIZE=1600 samples of int16 -> 3200 bytes per 100 ms.
        assert_eq!(CHUNK_BYTES, 3200);
    }

    #[test]
    fn start_session_matches_python_bytes() {
        let frame = start_session(SESSION_ID, Mode::S2s, "en", "zh");
        assert_eq!(hex(&frame), PY_START_SESSION);
    }

    #[test]
    fn task_request_matches_python_bytes() {
        let frame = task_request(SESSION_ID, vec![1, 2, 3, 4]);
        assert_eq!(hex(&frame), PY_TASK_REQUEST);
    }

    #[test]
    fn finish_session_matches_python_bytes() {
        let frame = finish_session(SESSION_ID);
        assert_eq!(hex(&frame), PY_FINISH);
    }
}
