//! Booth core: Volcano AST protocol client, translation pipeline, config.
//!
//! This crate has no GUI or macOS dependencies — it builds and its tests run
//! on Linux, where the protocol can be exercised end-to-end with real
//! credentials via `booth-cli`.

pub mod client;
pub mod config;
pub mod decode;
pub mod frames;
pub mod pipeline;
#[cfg(target_os = "macos")]
pub mod playback;
pub mod session;

pub use client::{ClientError, VolcanoClient};
pub use config::{Config, ConfigError, Mode};
pub use pipeline::{NullSink, PcmSink, Pipeline, PipelineOptions, SessionEvent};
pub use session::ServerEvent;
