//! `booth translate`: stream a WAV file through the full pipeline at
//! real-time pace, print subtitles, optionally decode TTS to a WAV file and
//! dump events for replay. `--simulate-disconnect` exercises the reconnect
//! supervisor against the real service.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};
use booth_core::decode::TTS_SAMPLE_RATE;
use booth_core::frames::CHUNK_BYTES;
use booth_core::{Config, NullSink, PcmSink, Pipeline, PipelineOptions, SessionEvent};
use serde_json::json;

use crate::wav;

pub struct TranslateArgs {
    pub input: PathBuf,
    pub dump_events: Option<PathBuf>,
    pub decode_out: Option<PathBuf>,
    pub tail_silence_secs: u32,
    pub simulate_disconnect_secs: Option<u64>,
}

pub async fn run(config: &Config, args: TranslateArgs) -> Result<()> {
    let pcm = wav::load_as_16k_mono_s16le(&args.input)?;
    let audio_secs = pcm.len() as f64 / 32_000.0;
    println!(
        "输入: {} ({audio_secs:.1}s @16kHz mono) → {} -> {} [{}]",
        args.input.display(),
        config.source_language,
        config.target_language,
        config.mode.as_str()
    );

    // Producer: real-time pacing, then trailing silence, then close (EOF).
    let (audio_tx, audio_rx) = tokio::sync::mpsc::channel::<Vec<u8>>(16);
    let silence_chunks = args.tail_silence_secs as usize * 10;
    tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_millis(100));
        let mut chunks = pcm.chunks(CHUNK_BYTES);
        let mut silence_left = silence_chunks;
        loop {
            interval.tick().await;
            let chunk = match chunks.next() {
                Some(c) => c.to_vec(),
                None if silence_left > 0 => {
                    silence_left -= 1;
                    vec![0u8; CHUNK_BYTES]
                }
                None => break,
            };
            if audio_tx.send(chunk).await.is_err() {
                break;
            }
        }
    });

    let sink: Box<dyn PcmSink> = match &args.decode_out {
        Some(path) => Box::new(WavSink::create(path)?),
        None => Box::new(NullSink),
    };
    let options = PipelineOptions {
        simulate_disconnect_after: args
            .simulate_disconnect_secs
            .map(Duration::from_secs),
        ..Default::default()
    };
    let (handle, mut events) = Pipeline::start(config.clone(), audio_rx, sink, options);

    let started = Instant::now();
    let mut events_file = args
        .dump_events
        .as_deref()
        .map(open_for_write)
        .transpose()?;
    let deadline = Duration::from_secs(audio_secs as u64 + args.tail_silence_secs as u64 + 90);

    loop {
        let event = tokio::select! {
            ev = events.recv() => match ev {
                Ok(ev) => ev,
                Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                Err(e) => anyhow::bail!("event channel error: {e}"),
            },
            _ = tokio::time::sleep(deadline) => {
                println!("⚠ 总超时，强制结束");
                break;
            }
        };
        if let Some(f) = events_file.as_mut() {
            write_event_jsonl(f, started.elapsed().as_millis() as u64, &event)?;
        }
        match &event {
            SessionEvent::Connecting => {}
            SessionEvent::Connected { logid } => {
                println!("已连接 (logid={})", logid.as_deref().unwrap_or("-"));
            }
            SessionEvent::SessionStarted { session_id } => {
                println!("会话开始 ({session_id})");
            }
            SessionEvent::SourcePartial { text } => print_inline("…", text),
            SessionEvent::SourceFinal { text, .. } => println!("\r\x1b[K[原文] {text}"),
            SessionEvent::TranslationPartial { text } => print_inline("→", text),
            SessionEvent::TranslationFinal { text, .. } => println!("\r\x1b[K[译文] {text}"),
            SessionEvent::TtsSentenceStart | SessionEvent::TtsSentenceEnd => {}
            SessionEvent::Reconnecting {
                attempt,
                reason,
                delay_ms,
            } => {
                println!("\r\x1b[K⟳ 连接中断，{delay_ms}ms 后第 {attempt} 次重连 ({reason})");
            }
            SessionEvent::Fatal { message, logid } => {
                println!(
                    "\r\x1b[K✗ 致命错误: {message} (logid={})",
                    logid.as_deref().unwrap_or("-")
                );
            }
            SessionEvent::Finished => {
                println!("\r\x1b[K会话结束");
                break;
            }
        }
        if matches!(event, SessionEvent::Fatal { .. }) {
            break;
        }
    }

    match handle.await {
        Ok(Ok(())) => Ok(()),
        Ok(Err(e)) => Err(e.into()),
        Err(e) => anyhow::bail!("pipeline task panicked: {e}"),
    }
}

fn open_for_write(path: &Path) -> Result<std::fs::File> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::File::create(path).with_context(|| format!("cannot create {}", path.display()))
}

fn print_inline(prefix: &str, text: &str) {
    let tail: String = text.chars().rev().take(40).collect::<Vec<_>>().into_iter().rev().collect();
    print!("\r\x1b[K{prefix} {tail}");
    let _ = std::io::stdout().flush();
}

fn write_event_jsonl(f: &mut std::fs::File, elapsed_ms: u64, event: &SessionEvent) -> Result<()> {
    let mut record = json!({ "t_ms": elapsed_ms });
    let name = match event {
        SessionEvent::Connecting => "Connecting",
        SessionEvent::Connected { logid } => {
            record["logid"] = json!(logid);
            "Connected"
        }
        SessionEvent::SessionStarted { session_id } => {
            record["session_id"] = json!(session_id);
            "SessionStarted"
        }
        SessionEvent::SourcePartial { text } => {
            record["text"] = json!(text);
            "SourcePartial"
        }
        SessionEvent::SourceFinal {
            text,
            start_ms,
            end_ms,
        } => {
            record["text"] = json!(text);
            record["start_ms"] = json!(start_ms);
            record["end_ms"] = json!(end_ms);
            "SourceFinal"
        }
        SessionEvent::TranslationPartial { text } => {
            record["text"] = json!(text);
            "TranslationPartial"
        }
        SessionEvent::TranslationFinal {
            text,
            start_ms,
            end_ms,
        } => {
            record["text"] = json!(text);
            record["start_ms"] = json!(start_ms);
            record["end_ms"] = json!(end_ms);
            "TranslationFinal"
        }
        SessionEvent::TtsSentenceStart => "TtsSentenceStart",
        SessionEvent::TtsSentenceEnd => "TtsSentenceEnd",
        SessionEvent::Reconnecting { attempt, reason, .. } => {
            record["attempt"] = json!(attempt);
            record["reason"] = json!(reason);
            "Reconnecting"
        }
        SessionEvent::Fatal { message, .. } => {
            record["message"] = json!(message);
            "Fatal"
        }
        SessionEvent::Finished => "Finished",
    };
    record["name"] = json!(name);
    writeln!(f, "{record}")?;
    Ok(())
}

/// Streams decoded TTS PCM into a 24 kHz mono WAV file.
struct WavSink {
    writer: Option<hound::WavWriter<std::io::BufWriter<std::fs::File>>>,
    samples: u64,
    sentences: u32,
    path: PathBuf,
}

impl WavSink {
    fn create(path: &Path) -> Result<Self> {
        let spec = hound::WavSpec {
            channels: 1,
            sample_rate: TTS_SAMPLE_RATE,
            bits_per_sample: 16,
            sample_format: hound::SampleFormat::Int,
        };
        Ok(Self {
            writer: Some(hound::WavWriter::create(path, spec)?),
            samples: 0,
            sentences: 0,
            path: path.to_path_buf(),
        })
    }
}

impl PcmSink for WavSink {
    fn push(&mut self, pcm: &[i16]) {
        if let Some(w) = self.writer.as_mut() {
            for &s in pcm {
                let _ = w.write_sample(s);
            }
            self.samples += pcm.len() as u64;
        }
    }

    fn sentence_end(&mut self) {
        self.sentences += 1;
    }
}

impl Drop for WavSink {
    fn drop(&mut self) {
        if let Some(w) = self.writer.take() {
            let _ = w.finalize();
        }
        println!(
            "♪ 译文语音已写入 {} ({} 句, {:.1}s)",
            self.path.display(),
            self.sentences,
            self.samples as f64 / TTS_SAMPLE_RATE as f64
        );
    }
}
