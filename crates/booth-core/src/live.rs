//! One owner for the tap, playback stream and pipeline, shared by both frontends.
#[cfg(any(target_os = "macos", test))]
use std::time::Duration;

#[cfg(any(target_os = "macos", test))]
use booth_capture::{CaptureConfig, MuteBehavior};
use tokio::sync::{broadcast, oneshot};

#[cfg(target_os = "macos")]
use crate::pipeline;
#[cfg(any(target_os = "macos", test))]
use crate::Mode;
use crate::{Config, SessionEvent};

enum Shutdown {
    Drain,
    Cancel,
}

pub struct Controls {
    stop: Option<oneshot::Sender<Shutdown>>,
    #[cfg(target_os = "macos")]
    volume: Option<crate::playback::VolumeHandle>,
}

impl Controls {
    pub fn stop(&mut self) {
        if let Some(stop) = self.stop.take() {
            let _ = stop.send(Shutdown::Drain);
        }
    }

    /// Pause or replace a stream without playing its tail. The owner may
    /// start a new stream after LiveSession delivers the terminal event.
    pub fn cancel(&mut self) {
        if let Some(stop) = self.stop.take() {
            #[cfg(target_os = "macos")]
            if let Some(volume) = self.volume.take() {
                volume.set(0.);
            }
            let _ = stop.send(Shutdown::Cancel);
        }
    }

    pub fn set_volume(&self, percent: u16) {
        #[cfg(target_os = "macos")]
        if let Some(v) = &self.volume {
            v.set(percent as f32 / 100.);
        }
        #[cfg(not(target_os = "macos"))]
        let _ = percent;
    }
}

#[cfg(any(target_os = "macos", test))]
fn capture_config(config: &Config) -> CaptureConfig {
    CaptureConfig {
        mute: if config.mode == Mode::S2t || config.keep_original {
            MuteBehavior::Unmuted
        } else {
            MuteBehavior::MutedWhenTapped
        },
        exclude_own_process: config.mode == Mode::S2s,
        ..Default::default()
    }
}

pub struct LiveSession {
    events: broadcast::Receiver<SessionEvent>,
    task: tokio::task::JoinHandle<()>,
}

impl LiveSession {
    /// Always deliver exactly one terminal event *after* resource cleanup.
    /// A slow UI can miss partials, but must still receive the terminal event.
    pub async fn next_event(&mut self) -> SessionEvent {
        loop {
            match self.events.recv().await {
                Ok(e @ (SessionEvent::Fatal { .. } | SessionEvent::Finished)) => {
                    let _ = (&mut self.task).await;
                    return e;
                }
                Ok(e) => return e,
                Err(broadcast::error::RecvError::Lagged(n)) => tracing::warn!("skipped {n} events"),
                Err(broadcast::error::RecvError::Closed) => {
                    return SessionEvent::Fatal {
                        message: "翻译任务意外退出，请重试".into(),
                        logid: None,
                    }
                }
            }
        }
    }
}

#[cfg(not(target_os = "macos"))]
pub async fn start(_: Config, _: u16) -> Result<(Controls, LiveSession), String> {
    Err("实时翻译需要 macOS 14.2 或更新版本".into())
}

#[cfg(target_os = "macos")]
pub async fn start(config: Config, volume: u16) -> Result<(Controls, LiveSession), String> {
    use crate::{playback::Player, NullSink, PcmSink, PipelineOptions};

    config.validate().map_err(|e| e.to_string())?;
    if !booth_capture::is_supported() {
        return Err("实时翻译需要 macOS 14.2 或更新版本".into());
    }
    let capture_cfg = capture_config(&config);
    let speech = config.mode == Mode::S2s;
    let (capture, audio, player) = tokio::task::spawn_blocking(move || {
        // Register our output with HAL before excluding this process from the tap.
        let player = speech
            .then(|| Player::new(volume as f32 / 100.))
            .transpose()
            .map_err(|e| format!("无法播放译音，请检查输出设备。{e}"))?;
        let (capture, audio) = booth_capture::start(capture_cfg)
            .map_err(|e| format!("无法采集系统音频，请检查录制权限和输出设备。{e}"))?;
        Ok::<_, String>((capture, audio, player))
    })
    .await
    .map_err(|e| e.to_string())??;

    let (stop, stopped) = oneshot::channel();
    let control = Controls {
        stop: Some(stop),
        volume: player.as_ref().map(Player::volume_handle),
    };
    let sink: Box<dyn PcmSink> = match player {
        Some(p) => Box::new(p),
        None => Box::new(NullSink),
    };
    let (tx, events) = broadcast::channel(1024);
    let task = tokio::spawn(async move {
        let options = PipelineOptions {
            warn_on_silence: true,
            ..Default::default()
        };
        let run = pipeline::run(
            config,
            audio,
            sink,
            options,
            tx.clone(),
            pipeline::Source::Live,
        );
        supervise(capture, stopped, run, tx).await;
    });
    Ok((control, LiveSession { task, events }))
}

#[cfg(any(target_os = "macos", test))]
async fn supervise(
    capture: impl Send,
    stopped: oneshot::Receiver<Shutdown>,
    run: impl std::future::Future,
    tx: broadcast::Sender<SessionEvent>,
) {
    tokio::pin!(run);
    tokio::select! {
        biased;
        command = stopped => {
            // Releasing the tap closes the PCM channel. Only a graceful stop
            // waits for the service to finish the last sentence.
            drop(capture);
            if matches!(command, Ok(Shutdown::Cancel))
                || tokio::time::timeout(Duration::from_secs(5), run).await.is_err()
            {
                let _ = tx.send(SessionEvent::Finished);
            }
        }
        _ = &mut run => (),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn controls() -> (Controls, oneshot::Receiver<Shutdown>) {
        let (stop, stopped) = oneshot::channel();
        (
            Controls {
                stop: Some(stop),
                #[cfg(target_os = "macos")]
                volume: None,
            },
            stopped,
        )
    }

    #[tokio::test]
    async fn cancel_skips_drain_and_finishes_after_releasing_both_devices() {
        let (mut control, stopped) = controls();
        let (tap, mut tap_closed) = oneshot::channel::<()>();
        let (output, mut output_closed) = oneshot::channel::<()>();
        let (tx, events) = broadcast::channel(4);
        let run = async move {
            let _held = output;
            std::future::pending::<()>().await;
        };
        let task = tokio::spawn(supervise(tap, stopped, run, tx));
        let mut session = LiveSession { task, events };
        control.cancel();
        control.stop();
        let event = tokio::time::timeout(Duration::from_secs(1), session.next_event())
            .await
            .unwrap();
        assert_eq!(event, SessionEvent::Finished);
        assert_eq!(
            tap_closed.try_recv(),
            Err(oneshot::error::TryRecvError::Closed)
        );
        assert_eq!(
            output_closed.try_recv(),
            Err(oneshot::error::TryRecvError::Closed)
        );
        assert_eq!(
            session.events.try_recv(),
            Err(broadcast::error::TryRecvError::Closed)
        );
    }

    #[tokio::test]
    async fn stop_still_allows_the_final_caption() {
        let (mut control, stopped) = controls();
        let (tap, tap_closed) = oneshot::channel::<()>();
        let (tx, events) = broadcast::channel(4);
        let tail = tx.clone();
        let run = async move {
            assert!(tap_closed.await.is_err());
            tail.send(SessionEvent::TranslationFinal {
                text: "最后一句".into(),
                start_ms: 0,
                end_ms: 100,
            })
            .unwrap();
            tail.send(SessionEvent::Finished).unwrap();
        };
        let task = tokio::spawn(supervise(tap, stopped, run, tx));
        let mut session = LiveSession { task, events };
        control.stop();
        assert!(matches!(
            session.next_event().await,
            SessionEvent::TranslationFinal { .. }
        ));
        assert_eq!(session.next_event().await, SessionEvent::Finished);
        assert_eq!(
            session.events.try_recv(),
            Err(broadcast::error::TryRecvError::Closed)
        );
    }

    #[test]
    fn subtitles_never_mute_system_audio() {
        let mut c = Config::default();
        assert_eq!(capture_config(&c).mute, MuteBehavior::MutedWhenTapped);
        assert!(capture_config(&c).exclude_own_process);
        c.mode = Mode::S2t;
        assert_eq!(capture_config(&c).mute, MuteBehavior::Unmuted);
        c.mode = Mode::S2s;
        c.keep_original = true;
        assert_eq!(capture_config(&c).mute, MuteBehavior::Unmuted);
    }

    #[tokio::test]
    async fn lag_does_not_hide_terminal_event() {
        let (tx, events) = broadcast::channel(1);
        let task = tokio::spawn(async move {
            tx.send(SessionEvent::Connecting).unwrap();
            tx.send(SessionEvent::Finished).unwrap();
        });
        let mut session = LiveSession { task, events };
        assert_eq!(session.next_event().await, SessionEvent::Finished);
        assert!(session.task.is_finished());
    }
}
