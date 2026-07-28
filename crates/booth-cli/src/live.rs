//! `booth live`：实时同传 —— 系统音频 tap → 翻译流水线 → 译文语音播放。
//!
//! 阶段 4 首要验收项：全链路无回音循环（tap 排除本进程，见 booth-capture）。
//! Ctrl-C 停止采集后走 FinishSession 冲刷尾句，译文播完再退出。

use anyhow::{bail, Result};
use booth_core::Config;

pub struct LiveArgs {
    /// 采集期间保持系统原声可听（默认静音，替代旧 BlackHole 路由）。
    pub unmuted: bool,
    /// 播放音量百分比（0–150）。
    pub volume: u16,
}

#[cfg(not(target_os = "macos"))]
pub async fn run(_config: &Config, _args: LiveArgs) -> Result<()> {
    bail!("booth live 需要 macOS（Core Audio tap + 播放）；Linux 上请用 booth translate");
}

#[cfg(target_os = "macos")]
pub async fn run(config: &Config, args: LiveArgs) -> Result<()> {
    use std::time::Duration;

    use booth_capture::{CaptureConfig, MuteBehavior};
    use booth_core::playback::Player;
    use booth_core::{Pipeline, PipelineOptions, SessionEvent};

    if !booth_capture::is_supported() {
        bail!("系统音频采集需要 macOS 14.2+");
    }

    // 先建播放流：本进程随之注册到 HAL，采集才能按进程对象排除我们
    // 自己（防回声）。顺序颠倒会导致 exclude 解析不到进程。
    let player = Player::new((args.volume as f32 / 100.0).clamp(0.0, 1.5))?;

    let (capture, mut cap_rx) = booth_capture::start(CaptureConfig {
        mute: if args.unmuted {
            MuteBehavior::Unmuted
        } else {
            MuteBehavior::MutedWhenTapped
        },
        ..Default::default()
    })?;

    let (audio_tx, audio_rx) = tokio::sync::mpsc::channel::<Vec<u8>>(16);
    tokio::spawn(async move {
        while let Some(chunk) = cap_rx.recv().await {
            if audio_tx.send(chunk.to_vec()).await.is_err() {
                break;
            }
        }
        // audio_tx 随任务结束而 drop → pipeline 收到 EOF → FinishSession
    });

    let (handle, mut events) = Pipeline::start(
        config.clone(),
        audio_rx,
        Box::new(player),
        PipelineOptions::default(),
    );
    println!(
        "实时同传中 {} -> {} [{}]（{}），Ctrl-C 停止…",
        config.source_language,
        config.target_language,
        config.mode.as_str(),
        if args.unmuted {
            "原声保持可听"
        } else {
            "原声静音"
        }
    );

    let mut capture = Some(capture);
    let mut flush_deadline: Option<tokio::time::Instant> = None;
    loop {
        tokio::select! {
            _ = tokio::signal::ctrl_c(), if capture.is_some() => {
                println!("\r\x1b[K⏹ 停止采集，冲刷尾句…");
                capture = None; // Drop 拆 tap → 音频通道随之 EOF
                flush_deadline =
                    Some(tokio::time::Instant::now() + Duration::from_secs(20));
            }
            _ = async { tokio::time::sleep_until(flush_deadline.unwrap()).await },
                if flush_deadline.is_some() =>
            {
                println!("\r\x1b[K⚠ 收尾超时，强制退出");
                return Ok(());
            }
            ev = events.recv() => {
                let event = match ev {
                    Ok(ev) => ev,
                    Err(tokio::sync::broadcast::error::RecvError::Closed) => break,
                    Err(e) => bail!("event channel error: {e}"),
                };
                crate::ui::print_event(&event);
                if matches!(event, SessionEvent::Finished | SessionEvent::Fatal { .. }) {
                    break;
                }
            }
        }
    }
    drop(capture);

    match handle.await {
        Ok(Ok(())) => Ok(()),
        Ok(Err(e)) => Err(e.into()),
        Err(e) => bail!("pipeline task panicked: {e}"),
    }
}
