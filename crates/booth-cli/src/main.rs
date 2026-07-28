mod capture;
mod live;
mod translate;
mod ui;
mod wav;

use std::path::PathBuf;

use anyhow::Result;
use booth_core::Config;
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

#[derive(Subcommand)]
enum Command {
    /// Show the effective configuration (credentials masked)
    Config,
    /// Stream a WAV file through the translator at real-time pace
    Translate {
        /// Input WAV file (any rate/channels; converted to 16 kHz mono)
        #[arg(long, short)]
        input: PathBuf,
        /// Source language override (e.g. en)
        #[arg(long = "from")]
        from_lang: Option<String>,
        /// Target language override (e.g. zh)
        #[arg(long = "to")]
        to_lang: Option<String>,
        /// Mode override: s2s or s2t
        #[arg(long)]
        mode: Option<String>,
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
        #[arg(long, default_value_t = 100)]
        volume: u16,
        /// Source language override (e.g. en)
        #[arg(long = "from")]
        from_lang: Option<String>,
        /// Target language override (e.g. zh)
        #[arg(long = "to")]
        to_lang: Option<String>,
        /// Mode override: s2s or s2t
        #[arg(long)]
        mode: Option<String>,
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
        Command::Config => {
            let config = Config::load(&config_path)?;
            let mask = |s: &str| {
                if s.len() > 4 {
                    format!("{}…", &s[..4])
                } else if s.is_empty() {
                    "(empty)".to_string()
                } else {
                    "…".to_string()
                }
            };
            println!("config file:     {}", config_path.display());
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
            from_lang,
            to_lang,
            mode,
            dump_events,
            decode_out,
            tail_silence,
            simulate_disconnect,
        } => {
            let mut config = Config::load_validated(&config_path)?;
            if let Some(l) = from_lang {
                config.source_language = l;
            }
            if let Some(l) = to_lang {
                config.target_language = l;
            }
            if let Some(m) = mode {
                config.mode = parse_mode(&m)?;
            }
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
            from_lang,
            to_lang,
            mode,
        } => {
            let mut config = Config::load_validated(&config_path)?;
            if let Some(l) = from_lang {
                config.source_language = l;
            }
            if let Some(l) = to_lang {
                config.target_language = l;
            }
            if let Some(m) = mode {
                config.mode = parse_mode(&m)?;
            }
            live::run(&config, live::LiveArgs { unmuted, volume }).await?;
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
