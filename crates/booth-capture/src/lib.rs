//! System audio capture via Core Audio Process Taps (macOS 14.2+).
//!
//! On non-macOS targets this crate compiles to a stub whose `start()` returns
//! [`CaptureError::Unsupported`], so the full workspace builds and tests on
//! Linux. The real implementation lives in `macos.rs`:
//! CATapDescription → AudioHardwareCreateProcessTap → aggregate device →
//! IOProc → resample/chunk (`convert.rs`).

#[cfg(any(target_os = "macos", test))]
mod convert;
#[cfg(target_os = "macos")]
mod macos;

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
    /// Exclude this process from the tap. Required for live translation:
    /// otherwise our own TTS playback is captured again (feedback loop).
    pub exclude_own_process: bool,
}

impl Default for CaptureConfig {
    fn default() -> Self {
        Self {
            mute: MuteBehavior::default(),
            target_sample_rate: 16_000,
            chunk_ms: 100,
            exclude_own_process: true,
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

/// Live capture session. Dropping it tears down the tap, the aggregate
/// device, and the IOProc.
pub struct CaptureHandle {
    #[cfg(target_os = "macos")]
    inner: macos::Inner,
    #[cfg(not(target_os = "macos"))]
    _private: (),
}

impl CaptureHandle {
    /// Switch mute behavior while running.
    pub fn set_mute(&self, mute: MuteBehavior) -> Result<(), CaptureError> {
        #[cfg(target_os = "macos")]
        {
            self.inner.set_mute(mute)
        }
        #[cfg(not(target_os = "macos"))]
        {
            let _ = mute;
            Err(CaptureError::Unsupported)
        }
    }
}

/// Whether this platform can capture system audio (macOS >= 14.2).
pub fn is_supported() -> bool {
    #[cfg(target_os = "macos")]
    {
        macos::is_supported()
    }
    #[cfg(not(target_os = "macos"))]
    {
        false
    }
}

/// Start capturing. Delivers `chunk_ms`-sized buffers of mono s16le PCM at
/// `target_sample_rate` (downmix + resample happen inside).
///
/// Note: if the system-audio-recording permission is missing, macOS does not
/// fail — it silently delivers silence. Callers that can should check for an
/// sustained all-zero stream and warn (TCC attribution caveats in REWRITE.md).
pub fn start(
    config: CaptureConfig,
) -> Result<(CaptureHandle, mpsc::Receiver<Vec<u8>>), CaptureError> {
    #[cfg(target_os = "macos")]
    {
        if !is_supported() {
            return Err(CaptureError::Unsupported);
        }
        if !(1000..=384_000).contains(&config.target_sample_rate)
            || !(1..=1000).contains(&config.chunk_ms)
        {
            return Err(CaptureError::Device(
                "invalid sample rate or chunk duration".into(),
            ));
        }
        let (inner, rx) = macos::start(&config)?;
        Ok((CaptureHandle { inner }, rx))
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = config;
        Err(CaptureError::Unsupported)
    }
}
