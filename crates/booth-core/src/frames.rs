//! Wire frames for Volcengine AST. Although the format field says "wav",
//! each payload carries raw s16le PCM. Credentials are handshake headers only.

use booth_proto::ast::{ReqParams, TranslateRequest};
use booth_proto::common::RequestMeta;
use booth_proto::event::Type as EventType;
use booth_proto::understanding::{Audio, User};
use prost::Message;

use crate::config::{Config, ConfigError};

pub const SOURCE_SAMPLE_RATE: u32 = 16_000;
pub const TARGET_SAMPLE_RATE: u32 = crate::decode::TTS_SAMPLE_RATE;
pub const CHUNK_MS: u32 = booth_capture::DEFAULT_CHUNK_MS;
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

pub fn start_session(session_id: &str, config: &Config) -> Result<Vec<u8>, ConfigError> {
    Ok(TranslateRequest {
        request_meta: meta(session_id),
        event: EventType::StartSession as i32,
        user: user(),
        source_audio: source_audio(Vec::new()),
        target_audio: target_audio(),
        request: Some(ReqParams {
            mode: config.mode.as_str().to_string(),
            source_language: config.source_language.clone(),
            target_language: config.target_language.clone(),
            corpus: config.session_corpus()?,
            ..Default::default()
        }),
        ..Default::default()
    }
    .encode_to_vec())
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

    // Golden bytes captured from the v1 client with the exact inputs below.
    // Keep these independent of the Rust serializer to catch protocol drift.
    const SESSION_ID: &str = "golden-session-id";
    const GOLDEN_START_SESSION: &str = "0a133211676f6c64656e2d73657373696f6e2d696410641a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74220c220377617638807d401048012a0e22086f67675f6f70757338c0bb01320d0a037332731202656e1a027a68";
    const GOLDEN_TASK_REQUEST: &str = "0a133211676f6c64656e2d73657373696f6e2d696410c8011a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e742212220377617638807d401048017204010203042a0e22086f67675f6f70757338c0bb01";
    const GOLDEN_FINISH: &str = "0a133211676f6c64656e2d73657373696f6e2d696410661a1c0a0c626f6f74685f636c69656e74120c626f6f74685f636c69656e74";

    fn hex(bytes: &[u8]) -> String {
        bytes.iter().map(|b| format!("{b:02x}")).collect()
    }

    #[test]
    fn packets_cover_80ms_at_16khz() {
        assert_eq!(CHUNK_MS, 80);
        assert_eq!(CHUNK_BYTES, 2560);
    }

    #[test]
    fn start_session_matches_golden_bytes() {
        let frame = start_session(SESSION_ID, &Config::default()).unwrap();
        assert_eq!(hex(&frame), GOLDEN_START_SESSION);
    }

    #[test]
    fn only_english_to_chinese_sends_nonempty_terms() {
        let mut config = Config {
            en_zh_terms: "  Booth  \r\n \n live feed = 直播流 \n x = a=b \nbooth".into(),
            ..Config::default()
        };
        let params = |config: &Config| {
            let frame = start_session(SESSION_ID, config).unwrap();
            TranslateRequest::decode(frame.as_slice())
                .unwrap()
                .request
                .unwrap()
        };
        let corpus = params(&config).corpus.unwrap();
        assert_eq!(corpus.hot_words_list, ["Booth", "booth"]);
        assert_eq!(corpus.glossary_list.len(), 2);
        assert_eq!(corpus.glossary_list["live feed"], "直播流");
        assert_eq!(corpus.glossary_list["x"], "a=b");

        for (source, target) in [("zh", "en"), ("ja", "zh"), ("en", "fr")] {
            config.source_language = source.into();
            config.target_language = target.into();
            assert!(params(&config).corpus.is_none());
        }
        config.source_language = "en".into();
        config.target_language = "zh".into();
        config.en_zh_terms = " \n\t".into();
        assert_eq!(
            hex(&start_session(SESSION_ID, &config).unwrap()),
            GOLDEN_START_SESSION
        );
    }

    #[test]
    fn task_request_matches_golden_bytes() {
        let frame = task_request(SESSION_ID, vec![1, 2, 3, 4]);
        assert_eq!(hex(&frame), GOLDEN_TASK_REQUEST);
    }

    #[test]
    fn finish_session_matches_golden_bytes() {
        let frame = finish_session(SESSION_ID);
        assert_eq!(hex(&frame), GOLDEN_FINISH);
    }
}
