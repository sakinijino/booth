//! Tauri 壳：booth-core 管线的薄适配层。
//!
//! 职责刻意压薄：命令做参数搬运，SessionEvent 原样 serde 后
//! emit("booth://session-event")——GUI 与 CLI 消费同一事件流。

use booth_core::Config;
use tauri::menu::{Menu, MenuItem};
use tauri::tray::TrayIconBuilder;
use tauri::{AppHandle, Emitter, Manager, State};
use tokio::sync::Mutex;

/// 正在运行的翻译会话；take + drop 即触发拆除
/// （capture Drop 拆 tap → 音频 EOF → pipeline 冲刷收尾）。
struct LiveSession {
    #[cfg(target_os = "macos")]
    _capture: booth_capture::CaptureHandle,
    _pipeline: tokio::task::JoinHandle<Result<(), booth_core::pipeline::PipelineError>>,
}

#[derive(Default)]
struct LiveState(Mutex<Option<LiveSession>>);

#[tauri::command]
fn get_config() -> Result<Config, String> {
    Config::load(&Config::default_path()).map_err(|e| e.to_string())
}

#[tauri::command]
fn save_config(config: Config) -> Result<(), String> {
    config
        .save(&Config::default_path())
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn capture_supported() -> bool {
    booth_capture::is_supported()
}

/// 连上并建会话即算通；返回 logid 供排障。
#[tauri::command]
async fn test_connection(config: Config) -> Result<String, String> {
    config.validate().map_err(|e| e.to_string())?;
    let mut client = booth_core::VolcanoClient::connect(&config)
        .await
        .map_err(|e| e.to_string())?;
    let logid = client.log_id.clone().unwrap_or_default();
    client
        .start_session(
            config.mode,
            &config.source_language,
            &config.target_language,
        )
        .await
        .map_err(|e| e.to_string())?;
    client.close().await;
    Ok(logid)
}

#[tauri::command]
async fn start_translation(app: AppHandle, state: State<'_, LiveState>) -> Result<(), String> {
    let mut guard = state.0.lock().await;
    if guard.is_some() {
        return Err("翻译已在运行".into());
    }
    let config = Config::load_validated(&Config::default_path()).map_err(|e| e.to_string())?;

    #[cfg(target_os = "macos")]
    {
        use booth_core::playback::Player;
        use booth_core::{Pipeline, PipelineOptions};

        // 顺序敏感：先建播放流，本进程注册到 HAL 后 tap 才能排除自己（防回声）。
        let player = Player::new(1.0).map_err(|e| e.to_string())?;
        let (capture, mut cap_rx) = booth_capture::start(booth_capture::CaptureConfig::default())
            .map_err(|e| e.to_string())?;

        let (audio_tx, audio_rx) = tokio::sync::mpsc::channel::<Vec<u8>>(16);
        tokio::spawn(async move {
            while let Some(chunk) = cap_rx.recv().await {
                if audio_tx.send(chunk.to_vec()).await.is_err() {
                    break;
                }
            }
        });

        let (pipeline, mut events) = Pipeline::start(
            config,
            audio_rx,
            Box::new(player),
            PipelineOptions::default(),
        );
        tokio::spawn(async move {
            while let Ok(ev) = events.recv().await {
                let _ = app.emit("booth://session-event", &ev);
            }
        });

        *guard = Some(LiveSession {
            _capture: capture,
            _pipeline: pipeline,
        });
        Ok(())
    }
    #[cfg(not(target_os = "macos"))]
    {
        let _ = (app, config);
        Err("实时翻译需要 macOS（Linux 上用 booth translate 或 replay 开发 UI）".into())
    }
}

#[tauri::command]
async fn stop_translation(state: State<'_, LiveState>) -> Result<(), String> {
    let Some(_session) = state.0.lock().await.take() else {
        return Ok(());
    };
    // capture Drop 拆 tap → 音频通道 EOF → pipeline 自行 FinishSession
    // 冲刷尾句并发出 Finished 事件；不在此等待，避免卡 UI。
    Ok(())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tracing_subscriber::fmt().with_env_filter("info").init();

    tauri::Builder::default()
        .manage(LiveState::default())
        .invoke_handler(tauri::generate_handler![
            get_config,
            save_config,
            capture_supported,
            test_connection,
            start_translation,
            stop_translation,
        ])
        .setup(|app| {
            let show = MenuItem::with_id(app, "show", "打开主窗口", true, None::<&str>)?;
            let quit = MenuItem::with_id(app, "quit", "退出 Booth", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show, &quit])?;
            TrayIconBuilder::with_id("main-tray")
                .icon(app.default_window_icon().unwrap().clone())
                .menu(&menu)
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(w) = app.get_webview_window("main") {
                            let _ = w.show();
                            let _ = w.set_focus();
                        }
                    }
                    "quit" => app.exit(0),
                    _ => {}
                })
                .build(app)?;
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}
