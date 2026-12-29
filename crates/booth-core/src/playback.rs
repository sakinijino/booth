//! TTS playback (macOS): cpal output stream fed by a lock-free ring buffer.
//!
//! The pipeline pushes 24 kHz mono i16 PCM; we resample to the output
//! device's default sample rate (linear interpolation is fine for speech)
//! and convert to f32. Volume is applied at playback time via an atomic, so the
//! audio callback stays allocation- and lock-free.
//!
//! Linux dev boxes without audio stacks skip this module entirely — the CLI
//! there verifies decoding via `--decode-out` instead.

#![cfg(target_os = "macos")]

use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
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
    written: u64,
    discard_before: Arc<AtomicU64>,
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

        let volume_bits = Arc::new(AtomicU32::new(volume.clamp(0.0, 1.5).to_bits()));
        let gain = volume_bits.clone();
        let discard_before = Arc::new(AtomicU64::new(0));
        let cutoff = discard_before.clone();
        let stream_thread = std::thread::Builder::new()
            .name("booth-playback".into())
            .spawn(move || {
                let stream = match build_stream(gain, cutoff) {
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

        Ok(Self {
            producer,
            ring_capacity: device_rate as usize * RING_SECS,
            written: 0,
            discard_before,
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
            let sample = a + (b - a) * frac;
            // Ring buffer full = output stalled; drop rather than block.
            if self.producer.push(sample).is_ok() {
                self.written += 1;
            }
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
fn build_stream(
    gain: Arc<AtomicU32>,
    cutoff: Arc<AtomicU64>,
) -> Result<(cpal::Stream, rtrb::Producer<f32>, u32), PlaybackError> {
    let host = cpal::default_host();
    let device = host
        .default_output_device()
        .ok_or(PlaybackError::NoDevice)?;
    let config = device
        .default_output_config()
        .map_err(|e| PlaybackError::Stream(e.to_string()))?;
    let device_rate = config.sample_rate().0;
    let channels = config.channels() as usize;
    if channels == 0 || device_rate == 0 {
        return Err(PlaybackError::Stream("输出设备格式无效".into()));
    }

    let (producer, consumer) = rtrb::RingBuffer::<f32>::new(device_rate as usize * RING_SECS);
    let mut playback = Playback {
        consumer,
        consumed: 0,
    };

    let stream = device
        .build_output_stream(
            &config.into(),
            move |out: &mut [f32], _| {
                let volume = f32::from_bits(gain.load(Ordering::Relaxed));
                playback.render(out, channels, volume, cutoff.load(Ordering::Acquire));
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

struct Playback {
    consumer: rtrb::Consumer<f32>,
    consumed: u64,
}

impl Playback {
    fn render(&mut self, out: &mut [f32], channels: usize, volume: f32, cutoff: u64) {
        // Only the consumer can drop samples. A precise cutoff preserves fresh
        // audio even if the device was suspended across the entire reconnect.
        if cutoff > self.consumed {
            let Ok(stale) = self.consumer.read_chunk((cutoff - self.consumed) as usize) else {
                out.fill(0.);
                return;
            };
            stale.commit_all();
            self.consumed = cutoff;
        }
        for frame in out.chunks_mut(channels) {
            let sample = match self.consumer.pop() {
                Ok(sample) => {
                    self.consumed += 1;
                    (sample * volume).clamp(-1., 1.)
                }
                Err(_) => 0.,
            };
            frame.fill(sample);
        }
    }
}

impl PcmSink for Player {
    fn push(&mut self, pcm: &[i16]) -> Result<(), String> {
        self.push_24k(pcm);
        Ok(())
    }

    fn is_drained(&mut self) -> bool {
        self.producer.slots() == self.ring_capacity
    }

    fn discard_speech(&mut self) {
        self.discard_before.store(self.written, Ordering::Release);
        self.resample_pos = 0.;
        self.last_sample = 0.;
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reconnect_skips_only_queued_old_speech() {
        let (mut producer, consumer) = rtrb::RingBuffer::new(4);
        let mut playback = Playback {
            consumer,
            consumed: 0,
        };
        let mut out = [0.; 4];
        producer.push(0.5).unwrap();
        playback.render(&mut out, 2, 1., 0);
        assert_eq!(out, [0.5, 0.5, 0., 0.]);
        producer.push(0.3).unwrap();
        producer.push(0.4).unwrap();
        let cutoff = 3;
        producer.push(-0.25).unwrap();
        playback.render(&mut out, 2, 1., cutoff);
        assert_eq!(out, [-0.25, -0.25, 0., 0.]);
        producer.push(0.75).unwrap();
        playback.render(&mut out, 2, 1., cutoff);
        assert_eq!(out, [0.75, 0.75, 0., 0.]);
    }
}
