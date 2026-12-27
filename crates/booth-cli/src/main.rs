mod capture;
mod live;
mod translate;
mod ui;
mod wav;

use std::path::{Path, PathBuf};

use anyhow::{Context, Result};
use booth_core::{AuthMode, Config};
use clap::{Parser, Subcommand};

#[derive(Parser)]
#[command(name = "booth", version, about = "Booth realtime translation CLI")]
struct Cli {
    /// Path to config file (default: ~/.booth/config.json)
    #[arg(long, global = true)]
    config: Option<PathBuf>,

    /// Verbose (debug) logging
    #[arg(long, global = true)]
    debug: bool,

    #[command(subcommand)]
    command: Command,
}

#[derive(clap::Args)]
struct Languages {
    /// Source language override (e.g. en)
    #[arg(long = "from")]
    from_lang: Option<String>,
    /// Target language override (e.g. zh)
    #[arg(long = "to")]
    to_lang: Option<String>,
    /// Mode override: s2s or s2t
    #[arg(long, value_parser = parse_mode)]
    mode: Option<booth_core::Mode>,
}

impl Languages {
    fn apply(self, path: &Path) -> Result<Config> {
        let mut config = Config::load(path)?;
        if let Some(l) = self.from_lang {
            config.source_language = l;
        }
        if let Some(l) = self.to_lang {
            config.target_language = l;
        }
        if let Some(m) = self.mode {
            config.mode = m;
        }
        config.validate()?;
        Ok(config)
    }
}

#[derive(Subcommand)]
enum Command {
    /// Show the effective configuration (credentials masked)
    Config,
    /// Test credentials and language pair without recording audio
    Check,
    /// Stream a WAV file through the translator at real-time pace
    Translate {
        /// Input WAV file (any rate/channels; converted to 16 kHz mono)
        #[arg(long, short)]
        input: PathBuf,
        #[command(flatten)]
        languages: Languages,
        /// Write every pipeline event as JSON lines to this file
        #[arg(long)]
        dump_events: Option<PathBuf>,
        /// Decode TTS audio into this 24 kHz WAV file
        #[arg(long)]
        decode_out: Option<PathBuf>,
        /// Trailing silence (seconds) to flush the last sentence
        #[arg(long, default_value_t = 3)]
        tail_silence: u32,
        /// Test hook: drop the connection N seconds in, to exercise reconnect
        #[arg(long)]
        simulate_disconnect: Option<u64>,
    },
    /// Live translation: system audio → translator → spoken output (macOS)
    Live {
        /// Keep original system audio audible (default mutes it while live)
        #[arg(long)]
        unmuted: bool,
        /// Playback volume percent (0-150)
        #[arg(long, default_value_t = 100, value_parser = clap::value_parser!(u16).range(0..=150))]
        volume: u16,
        #[command(flatten)]
        languages: Languages,
    },
    /// Capture system audio via Core Audio tap to a 16 kHz mono WAV (macOS)
    Capture {
        /// How long to capture
        #[arg(long, default_value_t = 5)]
        seconds: u64,
        /// Output WAV path
        #[arg(long, short, default_value = "capture.wav")]
        out: PathBuf,
        /// Keep system audio audible while capturing (default mutes it)
        #[arg(long)]
        unmuted: bool,
    },
}

#[tokio::main]
async fn main() -> Result<()> {
    let cli = Cli::parse();
    tracing_subscriber::fmt()
        .with_env_filter(if cli.debug { "debug" } else { "info" })
        .init();

    let config_path = cli.config.unwrap_or_else(Config::default_path);

    match cli.command {
        Command::Check => {
            let config = Config::load_validated(&config_path)?;
            booth_core::VolcanoClient::check(&config).await?;
            println!("连接成功，未采集音频");
        }
        Command::Config => {
            let config = Config::load(&config_path)?;
            let mask = |s: &str| {
                if s.is_empty() {
                    "(empty)".to_string()
                } else {
                    "…".to_string()
                }
            };
            println!("config file:     {}", config_path.display());
            let auth = match config.auth_mode() {
                AuthMode::ApiKey => "api_key",
                AuthMode::Legacy => "legacy",
            };
            println!("auth_mode:       {auth}");
            println!("api_key:         {}", mask(&config.api_key));
            println!("app_key:         {}", mask(&config.app_key));
            println!("access_key:      {}", mask(&config.access_key));
            println!("resource_id:     {}", config.resource_id);
            println!("mode:            {}", config.mode.as_str());
            println!(
                "languages:       {} -> {}",
                config.source_language, config.target_language
            );
            match config.validate() {
                Ok(()) => println!("credentials:     OK"),
                Err(e) => println!("credentials:     INCOMPLETE ({e})"),
            }
        }
        Command::Translate {
            input,
            languages,
            dump_events,
            decode_out,
            tail_silence,
            simulate_disconnect,
        } => {
            let config = languages.apply(&config_path)?;
            translate::run(
                &config,
                translate::TranslateArgs {
                    input,
                    dump_events,
                    decode_out,
                    tail_silence_secs: tail_silence,
                    simulate_disconnect_secs: simulate_disconnect,
                },
            )
            .await?;
        }
        Command::Live {
            unmuted,
            volume,
            languages,
        } => {
            let mut config = languages.apply(&config_path)?;
            config.keep_original |= unmuted;
            live::run(config, volume).await?;
        }
        Command::Capture {
            seconds,
            out,
            unmuted,
        } => {
            capture::run(seconds, out, unmuted).await?;
        }
    }
    Ok(())
}

fn parse_mode(m: &str) -> Result<booth_core::Mode> {
    match m {
        "s2s" => Ok(booth_core::Mode::S2s),
        "s2t" => Ok(booth_core::Mode::S2t),
        other => anyhow::bail!("invalid mode {other:?}, expected s2s or s2t"),
    }
}

fn open_for_write(path: &Path) -> Result<std::fs::File> {
    if let Some(parent) = path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let mut options = std::fs::OpenOptions::new();
    options.create_new(true).write(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt;
        options.mode(0o600);
    }
    options
        .open(path)
        .with_context(|| format!("无法新建 {}，请确认路径可写且文件不存在", path.display()))
}
