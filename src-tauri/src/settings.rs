//! Return only presence flags for credentials. Blank inputs keep the stored key.
use booth_core::{Config, Mode, VolcanoClient};
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize)]
pub struct Preferences {
    resource_id: String,
    source_language: String,
    target_language: String,
    mode: Mode,
    show_source_text: bool,
    auto_scroll: bool,
    keep_original: bool,
}

#[derive(Serialize)]
pub struct Settings {
    #[serde(flatten)]
    prefs: Preferences,
    has_app_key: bool,
    has_access_key: bool,
    env_app_key: bool,
    env_access_key: bool,
    env_resource_id: bool,
    supported: bool,
}

fn from_env(name: &str) -> bool {
    std::env::var(name).is_ok()
}

impl From<Config> for Settings {
    fn from(c: Config) -> Self {
        Self {
            prefs: Preferences {
                resource_id: c.resource_id,
                source_language: c.source_language,
                target_language: c.target_language,
                mode: c.mode,
                show_source_text: c.show_source_text,
                auto_scroll: c.auto_scroll,
                keep_original: c.keep_original,
            },
            has_app_key: !c.app_key.trim().is_empty(),
            has_access_key: !c.access_key.trim().is_empty(),
            env_app_key: from_env("BOOTH_APP_KEY"),
            env_access_key: from_env("BOOTH_ACCESS_KEY"),
            env_resource_id: from_env("BOOTH_RESOURCE_ID"),
            supported: booth_capture::is_supported(),
        }
    }
}

#[derive(Deserialize)]
pub struct Update {
    #[serde(flatten)]
    prefs: Preferences,
    #[serde(default)]
    app_key: String,
    #[serde(default)]
    access_key: String,
}

fn load() -> Result<Config, String> {
    Config::load(&Config::default_path())
        .map_err(|e| format!("无法读取配置，请检查 ~/.booth/config.json。{e}"))
}

impl Update {
    fn resolve(self) -> Result<Config, String> {
        let mut c = load()?;
        if !from_env("BOOTH_APP_KEY") && !self.app_key.trim().is_empty() {
            c.app_key = self.app_key.trim().into();
        }
        if !from_env("BOOTH_ACCESS_KEY") && !self.access_key.trim().is_empty() {
            c.access_key = self.access_key.trim().into();
        }
        if !from_env("BOOTH_RESOURCE_ID") {
            c.resource_id = self.prefs.resource_id.trim().into();
        }
        c.source_language = self.prefs.source_language;
        c.target_language = self.prefs.target_language;
        c.mode = self.prefs.mode;
        c.show_source_text = self.prefs.show_source_text;
        c.auto_scroll = self.prefs.auto_scroll;
        c.keep_original = self.prefs.keep_original;
        c.validate().map_err(|e| e.to_string())?;
        Ok(c)
    }
}

#[tauri::command]
pub fn get_config() -> Result<Settings, String> {
    load().map(Settings::from)
}

#[tauri::command]
pub fn save_config(config: Update) -> Result<Settings, String> {
    let config = config.resolve()?;
    config
        .save(&Config::default_path())
        .map_err(|e| e.to_string())?;
    Ok(config.into())
}

#[tauri::command]
pub async fn test_connection(config: Update) -> Result<(), String> {
    let c = config.resolve()?;
    VolcanoClient::check(&c)
        .await
        .map_err(|e| format!("请检查网络、凭据和语言对。{e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn settings_do_not_expose_credentials_or_unknown_fields() {
        let mut c = Config {
            app_key: "private-app".into(),
            access_key: "private-access".into(),
            ..Config::default()
        };
        c.extra.insert("other".into(), "private-extra".into());
        let json = serde_json::to_string(&Settings::from(c)).unwrap();
        assert!(!json.contains("private-"));
        let update: Update = serde_json::from_str(&json).unwrap();
        assert!(update.access_key.is_empty());
    }
}
