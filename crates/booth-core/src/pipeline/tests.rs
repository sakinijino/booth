use super::*;

#[test]
fn silence_reports_only_transitions() {
    let mut detector = SilenceDetector::default();
    for _ in 0..37 {
        assert_eq!(detector.observe(&[0]), None);
    }
    assert_eq!(detector.observe(&[0]), Some(true));
    assert_eq!(detector.observe(&[0]), None);
    assert_eq!(detector.observe(&[0, 1]), Some(false));
    assert_eq!(detector.observe(&[1]), None);
}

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

use booth_proto::ast::{TranslateRequest, TranslateResponse};
use booth_proto::event::Type;
use futures_util::{SinkExt, StreamExt};
use prost::Message;
use tokio_tungstenite::tungstenite::{protocol::Role, Message as Frame};
use tokio_tungstenite::WebSocketStream;

#[derive(Default)]
struct CountingSink(usize);

impl PcmSink for CountingSink {
    fn push(&mut self, pcm: &[i16]) -> Result<(), String> {
        self.0 += pcm.len();
        Ok(())
    }
}

async fn exchange(mode: crate::Mode) -> usize {
    // Exercise real WebSocket framing and the complete request/response path
    // without a TCP listener, credentials, audio devices or cloud requests.
    let (a, b) = tokio::io::duplex(4096);
    let mut client =
        VolcanoClient::for_test(WebSocketStream::from_raw_socket(a, Role::Client, None).await);
    let mut peer = WebSocketStream::from_raw_socket(b, Role::Server, None).await;
    let server = async move {
        for expected in [Type::StartSession, Type::TaskRequest, Type::FinishSession] {
            let frame = peer.next().await.unwrap().unwrap().into_data();
            let req = TranslateRequest::decode(frame).unwrap();
            assert_eq!(req.event, expected as i32);
            if expected == Type::StartSession {
                let params = req.request.unwrap();
                assert_eq!(params.mode, mode.as_str());
                assert_eq!(params.corpus.unwrap().hot_words_list, ["Booth"]);
                let started = TranslateResponse {
                    event: Type::SessionStarted as i32,
                    ..Default::default()
                };
                peer.send(Frame::Binary(started.encode_to_vec().into()))
                    .await
                    .unwrap();
            } else if expected == Type::TaskRequest {
                assert_eq!(
                    req.source_audio.unwrap().binary_data,
                    vec![1; crate::frames::CHUNK_BYTES]
                );
            }
        }
        // Tail events arrive *after* the producer closes. Even an unexpected
        // TTS response in subtitle-only mode must never produce playback.
        let ogg = include_bytes!("../../../../testdata/replay/sentence_001.ogg");
        for kind in [
            Type::SourceSubtitleResponse,
            Type::SourceSubtitleEnd,
            Type::TranslationSubtitleResponse,
            Type::TranslationSubtitleEnd,
            Type::TtsSentenceStart,
            Type::TtsResponse,
            Type::TtsSentenceEnd,
            Type::SessionFinished,
        ] {
            let response = TranslateResponse {
                event: kind as i32,
                text: "字幕".into(),
                start_time: 120,
                end_time: 980,
                data: if kind == Type::TtsResponse {
                    ogg.to_vec()
                } else {
                    vec![]
                },
                ..Default::default()
            };
            peer.send(Frame::Binary(response.encode_to_vec().into()))
                .await
                .unwrap();
        }
    };
    let pipeline = async move {
        let config = Config {
            mode,
            en_zh_terms: "Booth".into(),
            ..Config::default()
        };
        client.start_session(&config).await.unwrap();
        assert!(!client.session_id.is_empty());
        let (audio, rx) = mpsc::channel(1);
        audio
            .send(vec![1; crate::frames::CHUNK_BYTES])
            .await
            .unwrap();
        drop(audio);
        let mut sink = CountingSink::default();
        let (tx, mut events) = broadcast::channel(16);
        let result = run_session(
            &PipelineOptions::default(),
            client,
            &mut Input::new(rx),
            &mut sink,
            &tx,
            None,
            mode == crate::Mode::S2s,
        )
        .await;
        assert!(matches!(result, SessionOutcome::Finished));
        assert!(matches!(
            events.try_recv(),
            Ok(SessionEvent::SourcePartial { .. })
        ));
        assert!(matches!(
            events.try_recv(),
            Ok(SessionEvent::SourceFinal { .. })
        ));
        assert!(matches!(
            events.try_recv(),
            Ok(SessionEvent::TranslationPartial { .. })
        ));
        assert_eq!(
            events.try_recv().unwrap(),
            SessionEvent::TranslationFinal {
                text: "字幕".into(),
                start_ms: 120,
                end_ms: 980
            }
        );
        sink.0
    };
    tokio::time::timeout(Duration::from_secs(3), async {
        tokio::join!(server, pipeline).1
    })
    .await
    .unwrap()
}

#[tokio::test]
async fn speech_session_drains_subtitles_and_decodes_tail() {
    assert!(exchange(crate::Mode::S2s).await > 24_000);
}

#[tokio::test]
async fn subtitle_session_drains_subtitles_without_playback() {
    assert_eq!(exchange(crate::Mode::S2t).await, 0);
}

#[tokio::test]
async fn unresponsive_socket_triggers_reconnect() {
    let (a, _silent_peer) = tokio::io::duplex(4096);
    let client =
        VolcanoClient::for_test(WebSocketStream::from_raw_socket(a, Role::Client, None).await);
    let (_audio, rx) = mpsc::channel(1);
    let (tx, _) = broadcast::channel(16);
    let options = PipelineOptions {
        keepalive: Duration::from_millis(10),
        ..Default::default()
    };
    let mut input = Input::new(rx);
    let mut sink = CountingSink::default();
    let outcome = tokio::time::timeout(
        Duration::from_secs(2),
        run_session(&options, client, &mut input, &mut sink, &tx, None, false),
    )
    .await
    .unwrap();
    assert!(matches!(outcome, SessionOutcome::Reconnect(_)));
}
