mod export;
mod settings;

use booth_core::{live, Config, SessionEvent};
use std::sync::Once;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::sync::Mutex;

#[derive(Default)]
struct LiveState(Mutex<Option<live::Controls>>);

struct TrayActions {
    toggle: MenuItem<tauri::Wry>,
    stop: MenuItem<tauri::Wry>,
    panel: MenuItem<tauri::Wry>,
}

// The main window also owns paused sessions and offline playback. Neither
// has a running capture, so LiveState alone cannot drive the tray menu.
#[tauri::command]
fn sync_tray(
    state: State<'_, TrayActions>,
    active: bool,
    paused: bool,
    busy: bool,
    panel: bool,
    preview: bool,
) -> tauri::Result<()> {
    state.toggle.set_text(match (active, paused, preview) {
        (false, _, _) => "开始翻译",
        (_, true, true) => "继续预览",
        (_, false, true) => "暂停预览",
        (_, true, false) => "继续翻译",
        _ => "暂停翻译",
    })?;
    state.toggle.set_enabled(!busy)?;
    state.stop.set_enabled(active && !busy)?;
    state.stop.set_text(if preview {
        "结束预览"
    } else {
        "结束翻译"
    })?;
    state.panel.set_text(if panel {
        "隐藏浮动字幕"
    } else {
        "显示浮动字幕"
    })
}

#[tauri::command]
async fn start_translation(
    app: AppHandle,
    state: State<'_, LiveState>,
    volume: u16,
) -> Result<(), String> {
    let mut guard = state.0.lock().await;
    if guard.is_some() {
        return Err("翻译已在运行".into());
    }
    let config = Config::load_validated(&Config::default_path()).map_err(|e| e.to_string())?;
    let (controls, mut session) = live::start(config, volume).await?;
    *guard = Some(controls);
    tokio::spawn(async move {
        loop {
            let event = session.next_event().await;
            if matches!(event, SessionEvent::Finished | SessionEvent::Fatal { .. }) {
                // A retry from the UI is safe as soon as it sees this event.
                let mut guard = app.state::<LiveState>().inner().0.lock().await;
                guard.take();
                let _ = app.emit_to("main", "booth://session-event", &event);
                break;
            }
            let _ = app.emit_to("main", "booth://session-event", &event);
        }
    });
    Ok(())
}

#[tauri::command]
async fn pause_translation(state: State<'_, LiveState>) -> Result<(), String> {
    if let Some(session) = state.0.lock().await.as_mut() {
        session.cancel();
    }
    Ok(())
}

#[tauri::command]
async fn stop_translation(state: State<'_, LiveState>) -> Result<(), String> {
    if let Some(session) = state.0.lock().await.as_mut() {
        session.stop();
    }
    Ok(())
}

#[tauri::command]
async fn set_volume(state: State<'_, LiveState>, volume: u16) -> Result<(), String> {
    if let Some(session) = state.0.lock().await.as_ref() {
        session.set_volume(volume);
    }
    Ok(())
}

#[tauri::command]
fn show_main(app: AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

// Place captions near the player controls on the active display. Only do
// this on first open so toggling the panel preserves manual adjustments.
fn place_panel(panel: &tauri::WebviewWindow) -> tauri::Result<()> {
    let p = panel.cursor_position()?;
    if let Some(screen) = panel.monitor_from_point(p.x, p.y)? {
        let area = screen.work_area();
        let size = panel.outer_size()?;
        let x = area.size.width.saturating_sub(size.width) / 2;
        let y = area
            .size
            .height
            .saturating_sub(size.height + area.size.height / 12);
        panel.set_position(tauri::PhysicalPosition::new(
            area.position.x + x as i32,
            area.position.y + y as i32,
        ))?;
    }
    Ok(())
}

#[cfg(target_os = "macos")]
fn allow_fullscreen_captions(panel: &tauri::WebviewWindow) -> tauri::Result<()> {
    use objc2_app_kit::{NSWindow, NSWindowCollectionBehavior as Behavior};

    // SAFETY: setup runs on the main thread. Tauri owns the live NSWindow
    // for the duration of this call. Never retain its pointer.
    let window = unsafe { &*panel.ns_window()?.cast::<NSWindow>() };
    let mut behavior = window.collectionBehavior();
    behavior.remove(Behavior::FullScreenPrimary | Behavior::FullScreenNone);
    behavior.insert(Behavior::FullScreenAuxiliary);
    window.setCollectionBehavior(behavior);
    Ok(())
}

#[tauri::command]
fn show_panel(app: AppHandle, visible: bool) -> Result<(), String> {
    let panel = app.get_webview_window("captions").ok_or("字幕窗口不可用")?;
    if visible {
        static INITIAL_POSITION: Once = Once::new();
        INITIAL_POSITION.call_once(|| {
            let _ = place_panel(&panel);
        });
        panel.unminimize().map_err(|e| e.to_string())?;
        panel.show().map_err(|e| e.to_string())
    } else {
        panel.hide().map_err(|e| e.to_string())
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt().with_env_filter("info").init();

    tauri::Builder::default()
        .manage(LiveState::default())
        .invoke_handler(tauri::generate_handler![
            settings::get_config,
            settings::save_config,
            settings::test_connection,
            start_translation,
            pause_translation,
            stop_translation,
            set_volume,
            sync_tray,
            show_main,
            show_panel,
            export::export_history
        ])
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::CloseRequested { api, .. } = event {
                api.prevent_close();
                let _ = window.hide();
                if window.label() == "captions" {
                    let _ = window.emit_to("main", "booth://panel-closed", ());
                }
            }
        })
        .setup(|app| {
            #[cfg(target_os = "macos")]
            if let Some(panel) = app.get_webview_window("captions") {
                allow_fullscreen_captions(&panel)?;
            }
            let item = |id, title| MenuItem::with_id(app, id, title, true, None::<&str>);
            let show = item("show", "打开 Booth")?;
            let toggle = item("toggle", "开始翻译")?;
            let stop = item("stop", "结束翻译")?;
            stop.set_enabled(false)?;
            let panel = item("panel", "显示浮动字幕")?;
            let quit = item("quit", "退出 Booth")?;
            let line = tauri::menu::PredefinedMenuItem::separator(app)?;
            let end = tauri::menu::PredefinedMenuItem::separator(app)?;
            let menu = Menu::with_items(app, &[&show, &panel, &line, &toggle, &stop, &end, &quit])?;
            app.manage(TrayActions {
                toggle,
                stop,
                panel,
            });
            let tray = TrayIconBuilder::with_id("main-tray");
            #[cfg(target_os = "macos")]
            let tray = tray
                .icon(tauri::include_image!("icons/TrayTemplate@2x.png"))
                .icon_as_template(true);
            #[cfg(not(target_os = "macos"))]
            let tray = tray.icon(app.default_window_icon().unwrap().clone());
            tray.menu(&menu)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => show_main(app.clone()),
                    "toggle" | "panel" | "stop" => {
                        let _ = app.emit_to("main", "booth://tray", event.id.as_ref());
                    }
                    "quit" => app.exit(0),
                    _ => {}
                })
                .build(app)?;
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("error while building Booth")
        .run(|_app, _event| {
            #[cfg(target_os = "macos")]
            if let tauri::RunEvent::Reopen { .. } = _event {
                show_main(_app.clone());
            }
        });
}
