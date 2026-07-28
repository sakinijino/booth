//! SessionEvent 的终端渲染，translate 与 live 共用。

use std::io::Write;

use booth_core::SessionEvent;

pub fn print_event(event: &SessionEvent) {
    match event {
        SessionEvent::Connecting => {}
        SessionEvent::Connected { logid } => {
            println!("已连接 (logid={})", logid.as_deref().unwrap_or("-"));
        }
        SessionEvent::SessionStarted { session_id } => {
            println!("会话开始 ({session_id})");
        }
        SessionEvent::SourcePartial { text } => print_inline("…", text),
        SessionEvent::SourceFinal { text, .. } => println!("\r\x1b[K[原文] {text}"),
        SessionEvent::TranslationPartial { text } => print_inline("→", text),
        SessionEvent::TranslationFinal { text, .. } => println!("\r\x1b[K[译文] {text}"),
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
