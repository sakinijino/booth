mod export;
mod settings;

use booth_core::{live, Config, SessionEvent};
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::sync::Mutex;

#[derive(Default)]
struct LiveState(Mutex<Option<live::Controls>>);

struct TrayAction(MenuItem<tauri::Wry>);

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
    let _ = app.state::<TrayAction>().0.set_text("停止翻译");
    tokio::spawn(async move {
        loop {
            let event = session.next_event().await;
            if matches!(event, SessionEvent::Finished | SessionEvent::Fatal { .. }) {
                // A retry from the UI is safe as soon as it sees this event.
                let mut guard = app.state::<LiveState>().inner().0.lock().await;
                guard.take();
                let _ = app.state::<TrayAction>().0.set_text("开始翻译");
                let _ = app.emit_to("main", "booth://session-event", &event);
                break;
            }
            let _ = app.emit_to("main", "booth://session-event", &event);
        }
    });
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

fn show_main(app: &AppHandle) {
    if let Some(w) = app.get_webview_window("main") {
        let _ = w.unminimize();
        let _ = w.show();
        let _ = w.set_focus();
    }
}

#[tauri::command]
fn show_panel(app: AppHandle, visible: bool) -> Result<(), String> {
    let panel = app.get_webview_window("captions").ok_or("字幕窗口不可用")?;
    if visible {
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
            stop_translation,
            set_volume,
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
            let item = |id, title| MenuItem::with_id(app, id, title, true, None::<&str>);
            let show = item("show", "打开 Booth")?;
            let toggle = item("toggle", "开始翻译")?;
            let panel = item("panel", "显示或隐藏浮动字幕")?;
            let quit = item("quit", "退出 Booth")?;
            let menu = Menu::with_items(app, &[&show, &toggle, &panel, &quit])?;
            app.manage(TrayAction(toggle));
            let tray = TrayIconBuilder::with_id("main-tray");
            #[cfg(target_os = "macos")]
            let tray = tray
                .icon(tauri::include_image!("icons/TrayTemplate@2x.png"))
                .icon_as_template(true);
            #[cfg(not(target_os = "macos"))]
            let tray = tray.icon(app.default_window_icon().unwrap().clone());
            tray.menu(&menu)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => show_main(app),
                    "toggle" | "panel" => {
                        if event.id.as_ref() == "toggle"
                            && app
                                .state::<LiveState>()
                                .0
                                .try_lock()
                                .is_ok_and(|g| g.is_none())
                        {
                            show_main(app);
                        }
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
                show_main(_app);
            }
        });
}
