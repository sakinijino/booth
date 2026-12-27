//! Core Audio Process Tap 实现（macOS 14.2+）。
//!
//! 全部 CoreAudio 对象由专属线程持有（与 playback.rs 同模式）：
//! mono 全局 tap → 私有聚合设备（默认输出设备作时钟子设备）→ IOProc
//! 把 f32 推入无锁环 → 本线程 20ms 一拍取出，经 Converter 重采样、
//! 分块后通过有界通道交付。
//!
//! 坑（真机验证过，详见 docs/DEVELOPMENT.md）：
//! - 聚合设备必须有子设备提供时钟，否则 AudioDeviceStart 报 'nope'
//!   （kAudioHardwareIllegalOperationError，不是权限错）
//! - TCC 权限归因到负责进程；无权限时不报错、喂静音

use std::sync::mpsc as std_mpsc;
use std::thread::JoinHandle;
use std::time::Duration;

use cidre::core_audio::aggregate_device_keys as agg_keys;
use cidre::{cat, cf, core_audio as ca, ns, os};
use tokio::sync::mpsc;

use crate::convert::Converter;
use crate::{CaptureConfig, CaptureError, MuteBehavior};

/// IOProc 与转换线程之间的缓冲时长；转换线程 20ms 一拍，2s 足够裕量。
const RING_SECS: usize = 2;

pub(crate) fn is_supported() -> bool {
    let v = ns::ProcessInfo::current().os_version();
    (v.major, v.minor) >= (14, 2)
}

enum Cmd {
    SetMute(MuteBehavior),
    Stop,
}

pub(crate) struct Inner {
    cmd_tx: std_mpsc::Sender<Cmd>,
    thread: Option<JoinHandle<()>>,
}

impl Inner {
    pub(crate) fn set_mute(&self, mute: MuteBehavior) -> Result<(), CaptureError> {
        self.cmd_tx
            .send(Cmd::SetMute(mute))
            .map_err(|_| CaptureError::Device("capture thread exited".into()))
    }
}

impl Drop for Inner {
    fn drop(&mut self) {
        let _ = self.cmd_tx.send(Cmd::Stop);
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

struct IoState {
    producer: rtrb::Producer<f32>,
}

extern "C" fn io_proc(
    _device: ca::Device,
    _now: &cat::AudioTimeStamp,
    input_data: &cat::AudioBufList<1>,
    _input_time: &cat::AudioTimeStamp,
    _output_data: &mut cat::AudioBufList<1>,
    _output_time: &cat::AudioTimeStamp,
    state: Option<&mut IoState>,
) -> os::Status {
    let Some(state) = state else {
        return os::Status::NO_ERR;
    };
    // mono 全局 tap 实测只有 1 个 buffer；满则丢，绝不阻塞音频线程。
    if input_data.number_buffers >= 1 {
        let buf = &input_data.buffers[0];
        if !buf.data.is_null() && buf.number_channels > 0 {
            let samples = unsafe {
                std::slice::from_raw_parts(
                    buf.data as *const f32,
                    (buf.data_bytes_size / 4) as usize,
                )
            };
            match buf.number_channels {
                1 => {
                    for &s in samples {
                        let _ = state.producer.push(s);
                    }
                }
                c => {
                    let c = c as usize;
                    for frame in samples.chunks_exact(c) {
                        let _ = state.producer.push(frame.iter().sum::<f32>() / c as f32);
                    }
                }
            }
        }
    }
    os::Status::NO_ERR
}

fn tap_mute(mute: MuteBehavior) -> ca::TapMuteBehavior {
    match mute {
        MuteBehavior::Unmuted => ca::TapMuteBehavior::Unmuted,
        MuteBehavior::MutedWhenTapped => ca::TapMuteBehavior::MuttedWhenTapped,
    }
}

fn dev_err(context: &str, e: os::Error) -> CaptureError {
    CaptureError::Device(format!("{context}: {e:?}"))
}

/// 在捕获线程上建立整条链路；返回值全部必须留在该线程直到停止。
struct Session {
    started: ca::hardware::StartedDevice<ca::AggregateDevice>,
    tap: ca::TapGuard,
    /// IOProc 的 client data，必须活过设备停止。
    _io_state: Box<IoState>,
    consumer: rtrb::Consumer<f32>,
    src_rate: u32,
}

fn open_session(config: &CaptureConfig) -> Result<Session, CaptureError> {
    // Never fall back to recording our own translated speech.
    let excluded = if config.exclude_own_process {
        let process = ca::Process::with_pid(std::process::id() as i32)
            .map_err(|e| dev_err("无法排除自身播放，请重试或选择仅字幕模式", e))?;
        if process.0 .0 == 0 {
            return Err(CaptureError::Device(
                "无法排除自身播放，请重试或选择仅字幕模式".into(),
            ));
        }
        let num = ns::Number::with_u32(process.0 .0);
        ns::Array::from_slice(&[num.as_ref()])
    } else {
        ns::Array::new()
    };
    let mut desc = ca::TapDesc::with_mono_global_tap_excluding_processes(&excluded);
    desc.set_mute_behavior(tap_mute(config.mute));
    let tap = desc
        .create_process_tap()
        .map_err(|e| dev_err("create tap", e))?;
    let asbd = tap.asbd().map_err(|e| dev_err("tap format", e))?;
    let src_rate = asbd.sample_rate as u32;
    if src_rate == 0 {
        return Err(CaptureError::Device(
            "系统音频采样率无效，请检查输出设备".into(),
        ));
    }
    let tap_uid = tap.uid().map_err(|e| dev_err("tap uid", e))?;

    let output_uid = ca::System::default_output_device()
        .and_then(|d| d.uid())
        .map_err(|e| dev_err("default output", e))?;
    let uuid = cf::Uuid::new().to_cf_string();
    let dict = cf::DictionaryOf::with_keys_values(
        &[
            agg_keys::is_private(),
            agg_keys::tap_auto_start(),
            agg_keys::name(),
            agg_keys::main_sub_device(),
            agg_keys::uid(),
        ],
        &[
            cf::Boolean::value_true().as_type_ref(),
            cf::Boolean::value_true(),
            cf::str!(c"Booth System Audio Capture"),
            &output_uid,
            &uuid,
        ],
    );
    let mut agg = ca::AggregateDevice::with_desc(&dict).map_err(|e| dev_err("aggregate", e))?;
    let subs = cf::ArrayOf::<cf::String>::from_slice(&[output_uid.as_ref()]);
    agg.set_full_sub_device_list(subs)
        .map_err(|e| dev_err("sub device list", e))?;
    let taps = cf::ArrayOf::<cf::String>::from_slice(&[tap_uid.as_ref()]);
    agg.set_tap_list(&taps)
        .map_err(|e| dev_err("tap list", e))?;

    let (producer, consumer) = rtrb::RingBuffer::<f32>::new(src_rate as usize * RING_SECS);
    let mut io_state = Box::new(IoState { producer });
    let proc_id = agg
        .create_io_proc_id(io_proc, Some(&mut io_state))
        .map_err(|e| dev_err("io proc", e))?;
    let started = ca::device_start(agg, Some(proc_id)).map_err(|e| dev_err("start", e))?;

    Ok(Session {
        started,
        tap,
        _io_state: io_state,
        consumer,
        src_rate,
    })
}

fn apply_mute(tap: &mut ca::TapGuard, mute: MuteBehavior) -> Result<(), CaptureError> {
    let mut desc = tap.desc().map_err(|e| dev_err("tap desc", e))?;
    desc.set_mute_behavior(tap_mute(mute));
    tap.set_desc(desc).map_err(|e| dev_err("set tap desc", e))
}

pub(crate) fn start(
    config: &CaptureConfig,
) -> Result<(Inner, mpsc::Receiver<Vec<u8>>), CaptureError> {
    let config = config.clone();
    let (init_tx, init_rx) = std_mpsc::channel();
    let (cmd_tx, cmd_rx) = std_mpsc::channel::<Cmd>();
    // 阻塞发送会使 Drop 在断网或停止期间卡死，最多积压一秒。
    let (data_tx, data_rx) = mpsc::channel::<Vec<u8>>(1000 / config.chunk_ms as usize);

    let thread = std::thread::Builder::new()
        .name("booth-capture".into())
        .spawn(move || {
            let mut session = match open_session(&config) {
                Ok(s) => {
                    let _ = init_tx.send(Ok(()));
                    s
                }
                Err(e) => {
                    let _ = init_tx.send(Err(e));
                    return;
                }
            };
            let mut converter =
                Converter::new(session.src_rate, config.target_sample_rate, config.chunk_ms);
            let mut scratch = Vec::with_capacity(session.src_rate as usize / 10);

            'run: loop {
                match cmd_rx.recv_timeout(Duration::from_millis(20)) {
                    Ok(Cmd::Stop) | Err(std_mpsc::RecvTimeoutError::Disconnected) => break,
                    Ok(Cmd::SetMute(m)) => {
                        if let Err(e) = apply_mute(&mut session.tap, m) {
                            tracing::warn!("set_mute failed: {e}");
                        }
                        continue;
                    }
                    Err(std_mpsc::RecvTimeoutError::Timeout) => {}
                }
                scratch.clear();
                while let Ok(s) = session.consumer.pop() {
                    scratch.push(s);
                }
                for chunk in converter.push(&scratch) {
                    use mpsc::error::TrySendError;
                    match data_tx.try_send(chunk) {
                        Ok(()) => {}
                        Err(TrySendError::Full(_)) => {
                            tracing::debug!("capture queue full, dropped audio")
                        }
                        Err(TrySendError::Closed(_)) => break 'run,
                    }
                }
            }

            // 顺序要求：先停设备（之后 IOProc 不再回调），再放 io_state 和设备/tap。
            match session.started.stop() {
                Ok(agg) => drop(agg),
                Err(e) => tracing::warn!("device stop failed: {e:?}"),
            }
        })
        .map_err(|e| CaptureError::Device(e.to_string()))?;

    init_rx
        .recv()
        .map_err(|_| CaptureError::Device("capture thread died during init".into()))??;

    Ok((
        Inner {
            cmd_tx,
            thread: Some(thread),
        },
        data_rx,
    ))
}
