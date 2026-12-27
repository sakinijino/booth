use anyhow::{bail, Result};
use booth_core::{live, Config, SessionEvent};

pub async fn run(config: Config, volume: u16) -> Result<()> {
    let (mut controls, mut session) = live::start(config, volume)
        .await
        .map_err(anyhow::Error::msg)?;
    println!("正在连接，按 Ctrl-C 停止…");
    let mut stopping = false;
    let mut subtitles = crate::ui::Subtitles::default();
    loop {
        tokio::select! {
            _ = tokio::signal::ctrl_c(), if !stopping => {
                println!("\r\x1b[K正在停止采集…");
                controls.stop();
                stopping = true;
            }
            event = session.next_event() => {
                subtitles.print(&event);
                match event {
                    SessionEvent::Fatal { message, .. } => bail!("{message}"),
                    SessionEvent::Finished => return Ok(()),
                    _ => {}
                }
            }
        }
    }
}
