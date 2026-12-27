//! `booth translate`: stream a WAV file through the full pipeline at
//! real-time pace, print subtitles, optionally decode TTS to a WAV file and
//! dump events for replay. `--simulate-disconnect` exercises the reconnect
//! supervisor against the real service.

use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::Result;
use booth_core::decode::TTS_SAMPLE_RATE;
use booth_core::frames::{CHUNK_BYTES, CHUNK_MS};
use booth_core::{Config, NullSink, PcmSink, Pipeline, PipelineOptions, SessionEvent};
use serde_json::json;

use crate::{open_for_write, wav};

pub struct TranslateArgs {
    pub input: PathBuf,
    pub dump_events: Option<PathBuf>,
    pub decode_out: Option<PathBuf>,
    pub tail_silence_secs: u32,
    pub simulate_disconnect_secs: Option<u64>,
}

pub async fn run(config: &Config, args: TranslateArgs) -> Result<()> {
    anyhow::ensure!(
        args.decode_out.is_none() || config.mode == booth_core::Mode::S2s,
        "--decode-out 需要语音模式，请加上 --mode s2s"
    );
    let mut pcm = wav::open(&args.input)?;
    let audio_secs = pcm.seconds();
    println!(
        "输入: {} ({audio_secs:.1}s @16kHz mono) → {} -> {} [{}]",
        args.input.display(),
        config.source_language,
        config.target_language,
        config.mode.as_str()
    );

    // Producer: real-time pacing, then trailing silence, then close (EOF).
    let (audio_tx, audio_rx) = tokio::sync::mpsc::channel::<Vec<u8>>(16);
    let silence_chunks = (u64::from(args.tail_silence_secs) * 1000).div_ceil(u64::from(CHUNK_MS));
    let producer = tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_millis(u64::from(CHUNK_MS)));
        interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
        let mut silence_left = silence_chunks;
        loop {
            interval.tick().await;
            let chunk = match pcm.next_chunk()? {
                Some(c) => c,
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
        Ok::<_, anyhow::Error>(())
    });

    let sink: Box<dyn PcmSink> = match &args.decode_out {
        Some(path) => Box::new(WavSink::create(path)?),
        None => Box::new(NullSink),
    };
    let options = PipelineOptions {
        simulate_disconnect_after: args.simulate_disconnect_secs.map(Duration::from_secs),
        ..Default::default()
    };

    let started = Instant::now();
    let mut events_file = args
        .dump_events
        .as_deref()
        .map(open_for_write)
        .transpose()?;
    let (handle, mut events) = Pipeline::start(config.clone(), audio_rx, sink, options);
    let mut subtitles = crate::ui::Subtitles::default();
    let deadline = tokio::time::Instant::now()
        + Duration::from_secs(audio_secs as u64 + args.tail_silence_secs as u64 + 90);

    loop {
        let event = tokio::select! {
            ev = events.recv() => match ev {
                Ok(ev) => ev,
                Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                Err(e) => anyhow::bail!("event channel error: {e}"),
            },
            _ = tokio::time::sleep_until(deadline) => {
                handle.abort();
                anyhow::bail!("翻译超时");
            }
        };
        if let Some(f) = events_file.as_mut() {
            write_event_jsonl(f, started.elapsed().as_millis() as u64, &event)?;
        }
        subtitles.print(&event);
        if matches!(event, SessionEvent::Finished | SessionEvent::Fatal { .. }) {
            break;
        }
    }

    producer.await??;
    match handle.await {
        Ok(Ok(())) => Ok(()),
        Ok(Err(e)) => Err(e.into()),
        Err(e) => anyhow::bail!("pipeline task panicked: {e}"),
    }
}

fn write_event_jsonl(f: &mut std::fs::File, elapsed_ms: u64, event: &SessionEvent) -> Result<()> {
    let mut record = serde_json::to_value(event)?;
    record["t_ms"] = json!(elapsed_ms);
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
            writer: Some(hound::WavWriter::new(
                std::io::BufWriter::new(open_for_write(path)?),
                spec,
            )?),
            samples: 0,
            sentences: 0,
            path: path.to_path_buf(),
        })
    }
}

impl PcmSink for WavSink {
    fn push(&mut self, pcm: &[i16]) -> Result<(), String> {
        if let Some(w) = self.writer.as_mut() {
            for &s in pcm {
                w.write_sample(s)
                    .map_err(|e| format!("写入译音失败。{e}"))?;
            }
            self.samples += pcm.len() as u64;
        }
        Ok(())
    }

    fn sentence_end(&mut self) {
        self.sentences += 1;
    }

    fn finish(&mut self) -> Result<(), String> {
        if let Some(w) = self.writer.take() {
            w.finalize().map_err(|e| format!("保存译音失败。{e}"))?;
        }
        println!(
            "♪ 译文语音已写入 {} ({} 句, {:.1}s)",
            self.path.display(),
            self.sentences,
            self.samples as f64 / TTS_SAMPLE_RATE as f64
        );
        Ok(())
    }
}
