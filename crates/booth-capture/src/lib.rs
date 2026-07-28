//! System audio capture via Core Audio Process Taps (macOS 14.2+).
//!
//! On non-macOS targets this crate compiles to a stub whose `start()` returns
//! [`CaptureError::Unsupported`], so the full workspace builds and tests on
//! Linux. The real implementation (CATapDescription →
//! AudioHardwareCreateProcessTap → aggregate device → IOProc) arrives in
//! stage 3.

use bytes::Bytes;
use tokio::sync::mpsc;

/// What happens to the original system audio while the tap is active.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum MuteBehavior {
    /// Original audio keeps playing (used for ducking/mix-back setups).
    Unmuted,
    /// System output is muted while tapped — the replacement for the old
    /// "route system output to BlackHole" trick.
    #[default]
    MutedWhenTapped,
}

#[derive(Debug, Clone)]
pub struct CaptureConfig {
    pub mute: MuteBehavior,
    /// Output sample rate of the delivered PCM (pipeline wants 16 kHz).
    pub target_sample_rate: u32,
    /// Chunk duration per delivered buffer (pipeline wants 100 ms).
    pub chunk_ms: u32,
}

impl Default for CaptureConfig {
    fn default() -> Self {
        Self {
            mute: MuteBehavior::default(),
            target_sample_rate: 16_000,
            chunk_ms: 100,
        }
    }
}

#[derive(Debug, thiserror::Error)]
pub enum CaptureError {
    #[error("system audio capture is not supported on this platform/OS version")]
    Unsupported,
    #[error("system audio recording permission denied")]
    PermissionDenied,
    #[error("audio device error: {0}")]
    Device(String),
}

/// Live capture session. Dropping it must tear down the tap, the aggregate
/// device, and the IOProc.
pub struct CaptureHandle {
    _private: (),
}

impl CaptureHandle {
    /// Switch mute behavior while running.
    pub fn set_mute(&self, _mute: MuteBehavior) -> Result<(), CaptureError> {
        Err(CaptureError::Unsupported)
    }
}

/// Whether this platform can capture system audio (macOS >= 14.2).
pub fn is_supported() -> bool {
    false
}

/// Start capturing. Delivers `chunk_ms`-sized buffers of mono s16le PCM at
/// `target_sample_rate` (downmix + resample happen inside).
pub fn start(
    _config: CaptureConfig,
) -> Result<(CaptureHandle, mpsc::Receiver<Bytes>), CaptureError> {
    Err(CaptureError::Unsupported)
}
