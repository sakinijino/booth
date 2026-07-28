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
use std::sync::Arc;

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};

use crate::decode::TTS_SAMPLE_RATE;
use crate::pipeline::PcmSink;

#[derive(Debug, thiserror::Error)]
pub enum PlaybackError {
    #[error("no output device available")]
    NoDevice,
    #[error("audio stream error: {0}")]
    Stream(String),
}

pub struct Player {
    _stream: cpal::Stream,
    producer: rtrb::Producer<f32>,
    volume_bits: Arc<AtomicU32>,
    device_rate: u32,
    /// Interpolation carry between pushes.
    resample_pos: f64,
    last_sample: f32,
}

impl Player {
    /// Open the default output device. `volume` in [0.0, 1.5].
    pub fn new(volume: f32) -> Result<Self, PlaybackError> {
        let host = cpal::default_host();
        let device = host
            .default_output_device()
            .ok_or(PlaybackError::NoDevice)?;
        let config = device
            .default_output_config()
            .map_err(|e| PlaybackError::Stream(e.to_string()))?;
        let device_rate = config.sample_rate().0;
        let channels = config.channels() as usize;

        // 4 s of buffered audio max; the pipeline produces faster than
        // real-time, the ring buffer absorbs it.
        let (producer, mut consumer) = rtrb::RingBuffer::<f32>::new(device_rate as usize * 4);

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

        let volume_bits = Arc::new(AtomicU32::new(volume.clamp(0.0, 1.5).to_bits()));
        Ok(Self {
            _stream: stream,
            producer,
            volume_bits,
            device_rate,
            resample_pos: 0.0,
            last_sample: 0.0,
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

impl PcmSink for Player {
    fn push(&mut self, pcm: &[i16]) {
        self.push_24k(pcm);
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
