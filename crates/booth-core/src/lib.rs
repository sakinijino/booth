//! Booth core: Volcano AST protocol client, translation pipeline, config.
//!
//! Shared by the headless CLI and the desktop app. Only live capture and
//! playback depend on macOS. The protocol and WAV path are portable.

pub mod client;
pub mod config;
pub mod decode;
pub mod frames;
pub mod live;
pub mod pipeline;
#[cfg(target_os = "macos")]
pub mod playback;
pub mod session;

pub use client::{ClientError, VolcanoClient};
pub use config::{AuthMode, Config, ConfigError, Mode};
pub use pipeline::{NullSink, PcmSink, Pipeline, PipelineOptions, SessionEvent};
pub use session::ServerEvent;
