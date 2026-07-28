//! TTS playback (macOS): cpal output stream fed by a lock-free ring buffer.
//!
//! The pipeline pushes 24 kHz mono i16 PCM; we resample to the output
//! device's default sample rate (linear interpolation is fine for speech)
//! and convert to f32. Volume is applied at push time via an atomic, so the
//! audio callback stays allocation- and lock-free.
//!
//! Linux dev boxes without audio stacks skip this module entirely — the CLI
//! there verifies decoding via `--decode-out` instead.

#![cfg(target_os = "macos")]

use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{mpsc, Arc};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};

use crate::decode::TTS_SAMPLE_RATE;
use crate::pipeline::PcmSink;

/// Seconds of audio the playback ring can hold. TTS sentences arrive in a
/// burst well ahead of real-time playback and push() drops on overflow, so
/// this must cover the worst-case backlog, not just a smoothing margin.
const RING_SECS: usize = 30;

#[derive(Debug, thiserror::Error)]
pub enum PlaybackError {
    #[error("no output device available")]
    NoDevice,
    #[error("audio stream error: {0}")]
    Stream(String),
}

pub struct Player {
    producer: rtrb::Producer<f32>,
    ring_capacity: usize,
    volume_bits: Arc<AtomicU32>,
    device_rate: u32,
    /// Interpolation carry between pushes.
    resample_pos: f64,
    last_sample: f32,
    /// Dropping this wakes the stream thread so it releases the cpal stream.
    shutdown_tx: Option<mpsc::Sender<()>>,
    stream_thread: Option<std::thread::JoinHandle<()>>,
}

impl Player {
    /// Open the default output device. `volume` in [0.0, 1.5].
    ///
    /// `cpal::Stream` is !Send on macOS, but `PcmSink` requires Send, so the
    /// stream lives on a dedicated thread for its whole lifetime; the audio
    /// callback runs on CoreAudio's own thread regardless.
    pub fn new(volume: f32) -> Result<Self, PlaybackError> {
        let (init_tx, init_rx) = mpsc::channel();
        let (shutdown_tx, shutdown_rx) = mpsc::channel::<()>();

        let stream_thread = std::thread::Builder::new()
            .name("booth-playback".into())
            .spawn(move || {
                let stream = match build_stream() {
                    Ok((stream, producer, device_rate)) => {
                        let _ = init_tx.send(Ok((producer, device_rate)));
                        stream
                    }
                    Err(e) => {
                        let _ = init_tx.send(Err(e));
                        return;
                    }
                };
                // Blocks until Player drops its sender.
                let _ = shutdown_rx.recv();
                drop(stream);
            })
            .map_err(|e| PlaybackError::Stream(e.to_string()))?;

        let (producer, device_rate) = init_rx
            .recv()
            .map_err(|_| PlaybackError::Stream("playback thread died during init".into()))??;

        let volume_bits = Arc::new(AtomicU32::new(volume.clamp(0.0, 1.5).to_bits()));
        Ok(Self {
            producer,
            ring_capacity: device_rate as usize * RING_SECS,
            volume_bits,
            device_rate,
            resample_pos: 0.0,
            last_sample: 0.0,
            shutdown_tx: Some(shutdown_tx),
            stream_thread: Some(stream_thread),
        })
    }

    pub fn volume_handle(&self) -> VolumeHandle {
        VolumeHandle(self.volume_bits.clone())
    }

    fn push_24k(&mut self, pcm: &[i16]) {
        let volume = f32::from_bits(self.volume_bits.load(Ordering::Relaxed));
        let step = TTS_SAMPLE_RATE as f64 / self.device_rate as f64;
        let mut pos = self.resample_pos;
        // Linear interpolation across [last_sample, pcm...].
        while pos < pcm.len() as f64 {
            let idx = pos as isize - 1;
            let a = if idx < 0 {
                self.last_sample
            } else {
                pcm[idx as usize] as f32 / 32768.0
            };
            let b = pcm[(pos as usize).min(pcm.len() - 1)] as f32 / 32768.0;
            let frac = (pos - pos.floor()) as f32;
            let sample = (a + (b - a) * frac) * volume;
            // Ring buffer full = output stalled; drop rather than block.
            let _ = self.producer.push(sample.clamp(-1.0, 1.0));
            pos += step;
        }
        self.resample_pos = pos - pcm.len() as f64;
        if let Some(&last) = pcm.last() {
            self.last_sample = last as f32 / 32768.0;
        }
    }
}

impl Drop for Player {
    fn drop(&mut self) {
        // Wake the stream thread first, then join; joining before the sender
        // is gone would deadlock on its recv().
        self.shutdown_tx.take();
        if let Some(t) = self.stream_thread.take() {
            let _ = t.join();
        }
    }
}

/// Runs on the dedicated playback thread: the returned stream must stay there.
fn build_stream() -> Result<(cpal::Stream, rtrb::Producer<f32>, u32), PlaybackError> {
    let host = cpal::default_host();
    let device = host
        .default_output_device()
        .ok_or(PlaybackError::NoDevice)?;
    let config = device
        .default_output_config()
        .map_err(|e| PlaybackError::Stream(e.to_string()))?;
    let device_rate = config.sample_rate().0;
    let channels = config.channels() as usize;

    let (producer, mut consumer) = rtrb::RingBuffer::<f32>::new(device_rate as usize * RING_SECS);

    let stream = device
        .build_output_stream(
            &config.into(),
            move |out: &mut [f32], _| {
                for frame in out.chunks_mut(channels) {
                    let s = consumer.pop().unwrap_or(0.0);
                    for c in frame {
                        *c = s;
                    }
                }
            },
            |e| tracing::warn!("playback stream error: {e}"),
            None,
        )
        .map_err(|e| PlaybackError::Stream(e.to_string()))?;
    stream
        .play()
        .map_err(|e| PlaybackError::Stream(e.to_string()))?;
    Ok((stream, producer, device_rate))
}

impl PcmSink for Player {
    fn push(&mut self, pcm: &[i16]) {
        self.push_24k(pcm);
    }

    fn finish(&mut self) {
        // Block until the audio callback has drained the queued tail (the
        // last translated sentence), capped in case the stream is stalled.
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(15);
        while self.producer.slots() < self.ring_capacity
            && std::time::Instant::now() < deadline
        {
            std::thread::sleep(std::time::Duration::from_millis(50));
        }
    }
}

/// Cheap clonable handle to adjust volume from another thread (GUI slider).
#[derive(Clone)]
pub struct VolumeHandle(Arc<AtomicU32>);

impl VolumeHandle {
    pub fn set(&self, volume: f32) {
        self.0
            .store(volume.clamp(0.0, 1.5).to_bits(), Ordering::Relaxed);
    }

    pub fn get(&self) -> f32 {
        f32::from_bits(self.0.load(Ordering::Relaxed))
    }
}
