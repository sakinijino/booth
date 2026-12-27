//! `booth capture`：系统音频采集调试命令。
//!
//! 从 Core Audio tap 采 N 秒，落 16 kHz mono WAV 并报告 RMS——
//! 阶段 3 的验收工具，也是排查 TCC 权限问题的最快手段。

use std::path::PathBuf;
use std::time::Duration;

use anyhow::{bail, Result};
use booth_capture::{CaptureConfig, MuteBehavior};

pub async fn run(seconds: u64, out: PathBuf, unmuted: bool) -> Result<()> {
    if !booth_capture::is_supported() {
        bail!("system audio capture requires macOS 14.2+");
    }
    let config = CaptureConfig {
        mute: if unmuted {
            MuteBehavior::Unmuted
        } else {
            MuteBehavior::MutedWhenTapped
        },
        exclude_own_process: false,
        ..Default::default()
    };
    let rate = config.target_sample_rate;
    let (handle, mut rx) = booth_capture::start(config)?;
    println!(
        "采集中（{seconds}s，{}）…",
        if unmuted {
            "系统声音保持可听"
        } else {
            "采集期间系统静音"
        }
    );

    let spec = hound::WavSpec {
        channels: 1,
        sample_rate: rate,
        bits_per_sample: 16,
        sample_format: hound::SampleFormat::Int,
    };
    let mut writer =
        hound::WavWriter::new(std::io::BufWriter::new(crate::open_for_write(&out)?), spec)?;
    let deadline = tokio::time::Instant::now() + Duration::from_secs(seconds);
    let mut total = 0usize;
    let mut sum_sq = 0f64;
    loop {
        let chunk = tokio::select! {
            _ = tokio::time::sleep_until(deadline) => break,
            c = rx.recv() => match c {
                Some(c) => c,
                None => break,
            },
        };
        for pair in chunk.as_chunks::<2>().0 {
            let v = i16::from_le_bytes([pair[0], pair[1]]);
            writer.write_sample(v)?;
            sum_sq += (v as f64 / 32768.0).powi(2);
            total += 1;
        }
    }
    drop(handle);
    writer.finalize()?;

    let rms = (sum_sq / total.max(1) as f64).sqrt();
    println!(
        "captured {:.2}s @{rate} Hz mono → {} (rms={rms:.4})",
        total as f64 / rate as f64,
        out.display()
    );
    if rms < 1e-4 {
        println!("⚠ 采到的是静音——检查系统音频录制权限（tmux 下运行会被静默拒绝，见 REWRITE.md）");
    }
    Ok(())
}
