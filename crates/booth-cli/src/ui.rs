//! SessionEvent 的终端渲染，translate 与 live 共用。

use std::io::Write;

use booth_core::SessionEvent;

#[derive(Default)]
pub struct Subtitles {
    source: String,
    translation: String,
}

impl Subtitles {
    pub fn print(&mut self, event: &SessionEvent) {
        match event {
            SessionEvent::Connecting => {}
            SessionEvent::Connected { logid } => {
                println!("已连接 (logid={})", logid.as_deref().unwrap_or("-"));
            }
            SessionEvent::SessionStarted { session_id } => {
                *self = Self::default();
                println!("会话开始 ({session_id})");
            }
            SessionEvent::SourcePartial { text } => {
                self.source.push_str(text);
                print_inline("…", &self.source);
            }
            SessionEvent::SourceFinal { text, .. } => {
                self.source.clear();
                println!("\r\x1b[K[原文] {text}");
            }
            SessionEvent::TranslationPartial { text } => {
                self.translation.push_str(text);
                print_inline("→", &self.translation);
            }
            SessionEvent::TranslationFinal { text, .. } => {
                self.translation.clear();
                println!("\r\x1b[K[译文] {text}");
            }
            SessionEvent::Silence { silent: true } => {
                println!("暂未检测到声音，请检查播放源和系统音频录制权限")
            }
            SessionEvent::Silence { silent: false } => {}
            SessionEvent::TtsSentenceStart | SessionEvent::TtsSentenceEnd => {}
            SessionEvent::Reconnecting {
                attempt,
                reason,
                delay_ms,
            } => {
                println!("\r\x1b[K⟳ 连接中断，{delay_ms}ms 后第 {attempt} 次重连 ({reason})");
            }
            SessionEvent::Fatal { message, logid } => {
                println!(
                    "\r\x1b[K✗ 致命错误: {message} (logid={})",
                    logid.as_deref().unwrap_or("-")
                );
            }
            SessionEvent::Finished => {
                println!("\r\x1b[K会话结束");
            }
        }
    }
}

fn print_inline(prefix: &str, text: &str) {
    let tail: String = text
        .chars()
        .rev()
        .take(40)
        .collect::<Vec<_>>()
        .into_iter()
        .rev()
        .collect();
    print!("\r\x1b[K{prefix} {tail}");
    let _ = std::io::stdout().flush();
}
