//! Return only presence flags for credentials. Blank inputs keep the stored key.
use booth_core::{AuthMode, Config, Mode, VolcanoClient};
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize)]
pub struct Preferences {
    auth_mode: Option<AuthMode>,
    resource_id: String,
    source_language: String,
    target_language: String,
    // An older UI can omit the field. An explicit empty string clears the list.
    en_zh_terms: Option<String>,
    mode: Mode,
    show_source_text: bool,
    auto_scroll: bool,
    keep_original: bool,
}

#[derive(Serialize)]
pub struct Settings {
    #[serde(flatten)]
    prefs: Preferences,
    has_api_key: bool,
    env_api_key: bool,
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
                auth_mode: Some(c.auth_mode()),
                resource_id: c.resource_id,
                source_language: c.source_language,
                target_language: c.target_language,
                en_zh_terms: Some(c.en_zh_terms),
                mode: c.mode,
                show_source_text: c.show_source_text,
                auto_scroll: c.auto_scroll,
                keep_original: c.keep_original,
            },
            has_api_key: !c.api_key.trim().is_empty(),
            env_api_key: from_env("BOOTH_API_KEY"),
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
    api_key: String,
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
        self.apply(load()?, from_env)
    }

    fn apply(self, mut c: Config, from_env: impl Fn(&str) -> bool) -> Result<Config, String> {
        if !from_env("BOOTH_API_KEY") && !from_env("BOOTH_APP_KEY") && !from_env("BOOTH_ACCESS_KEY")
        {
            // Older settings payloads have no auth_mode, including first setup.
            c.auth_mode = self.prefs.auth_mode.or_else(|| {
                if !self.api_key.trim().is_empty() {
                    Some(AuthMode::ApiKey)
                } else if !self.app_key.trim().is_empty() || !self.access_key.trim().is_empty() {
                    Some(AuthMode::Legacy)
                } else {
                    c.auth_mode
                }
            });
        }
        match c.auth_mode() {
            AuthMode::ApiKey => {
                if !from_env("BOOTH_API_KEY") && !self.api_key.trim().is_empty() {
                    c.api_key = self.api_key.trim().into();
                }
            }
            AuthMode::Legacy => {
                if !from_env("BOOTH_APP_KEY") && !self.app_key.trim().is_empty() {
                    c.app_key = self.app_key.trim().into();
                }
                if !from_env("BOOTH_ACCESS_KEY") && !self.access_key.trim().is_empty() {
                    c.access_key = self.access_key.trim().into();
                }
            }
        }
        if !from_env("BOOTH_RESOURCE_ID") {
            c.resource_id = self.prefs.resource_id.trim().into();
        }
        c.source_language = self.prefs.source_language;
        c.target_language = self.prefs.target_language;
        if let Some(terms) = self.prefs.en_zh_terms {
            c.en_zh_terms = terms;
        }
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
            api_key: "private-single".into(),
            app_key: "private-app".into(),
            access_key: "private-access".into(),
            ..Config::default()
        };
        c.extra.insert("other".into(), "private-extra".into());
        let json = serde_json::to_string(&Settings::from(c)).unwrap();
        assert!(!json.contains("private-"));
        let update: Update = serde_json::from_str(&json).unwrap();
        assert!(update.api_key.is_empty());
        assert!(update.access_key.is_empty());
    }

    #[test]
    fn terms_survive_settings_edits_until_explicitly_cleared() {
        let c = Config {
            api_key: "test".into(),
            en_zh_terms: "Booth\n live feed = 直播流 ".into(),
            ..Config::default()
        };
        let mut json = serde_json::to_value(Settings::from(c.clone())).unwrap();
        assert_eq!(json["en_zh_terms"], c.en_zh_terms);
        json["source_language"] = "ja".into();
        let update: Update = serde_json::from_value(json.clone()).unwrap();
        let c = update.apply(c, |_| false).unwrap();
        assert_eq!(c.en_zh_terms, "Booth\n live feed = 直播流 ");
        json.as_object_mut().unwrap().remove("en_zh_terms");
        let update: Update = serde_json::from_value(json.clone()).unwrap();
        let c = update.apply(c, |_| false).unwrap();
        assert!(!c.en_zh_terms.is_empty());
        json["en_zh_terms"] = "".into();
        let update: Update = serde_json::from_value(json).unwrap();
        assert!(update.apply(c, |_| false).unwrap().en_zh_terms.is_empty());
    }

    #[test]
    fn old_settings_can_still_configure_a_legacy_pair() {
        let mut json = serde_json::to_value(Settings::from(Config::default())).unwrap();
        json.as_object_mut().unwrap().remove("auth_mode");
        json["app_key"] = "app".into();
        json["access_key"] = "access".into();
        let update: Update = serde_json::from_value(json).unwrap();
        let c = update.apply(Config::default(), |_| false).unwrap();
        assert_eq!(c.auth_mode(), AuthMode::Legacy);
    }

    #[test]
    fn switching_auth_keeps_inactive_and_blank_credentials() {
        let c = Config {
            app_key: "app".into(),
            access_key: "access".into(),
            ..Config::default()
        };
        let json = serde_json::to_string(&Settings::from(c.clone())).unwrap();
        let mut update: Update = serde_json::from_str(&json).unwrap();
        update.prefs.auth_mode = Some(AuthMode::ApiKey);
        update.api_key = " single ".into();
        update.access_key = "ignored".into();
        let c = update.apply(c, |_| false).unwrap();
        assert_eq!(c.api_key, "single");
        assert_eq!(c.auth_mode(), AuthMode::ApiKey);
        let update: Update = serde_json::from_str(&json).unwrap();
        let c = update.apply(c, |_| false).unwrap();
        assert_eq!(c.auth_mode(), AuthMode::Legacy);
        assert_eq!(c.access_key, "access");
        assert_eq!(c.api_key, "single");
    }
}
