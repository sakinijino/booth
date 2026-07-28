//! Configuration: `~/.booth/config.json`, shared with (and compatible with)
//! the legacy Python implementation.
//!
//! Compatibility contract:
//! - Unknown keys written by other components (e.g. GUI preferences) are
//!   preserved across load/save via `extra`.
//! - Keys the Python version never wrote (`mode`, languages) fall back to
//!   the same defaults it hardcoded.
//! - `BOOTH_APP_KEY` / `BOOTH_ACCESS_KEY` / `BOOTH_RESOURCE_ID` env vars
//!   override file values (never persisted back).

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

pub const WS_URL: &str = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate";
pub const DEFAULT_RESOURCE_ID: &str = "volc.service_type.10053";

#[derive(Debug, thiserror::Error)]
pub enum ConfigError {
    #[error("config file not found: {0}")]
    NotFound(PathBuf),
    #[error("failed to read {path}: {source}")]
    Io {
        path: PathBuf,
        source: std::io::Error,
    },
    #[error("invalid JSON in {path}: {source}")]
    Parse {
        path: PathBuf,
        source: serde_json::Error,
    },
    #[error("missing required config field: {0}")]
    MissingField(&'static str),
}

/// Translation mode sent in `ReqParams.mode`.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
pub enum Mode {
    /// Speech-to-speech: subtitles + translated TTS audio.
    #[default]
    #[serde(rename = "s2s")]
    S2s,
    /// Speech-to-text: subtitles only, no TTS (lower latency).
    #[serde(rename = "s2t")]
    S2t,
}

impl Mode {
    pub fn as_str(self) -> &'static str {
        match self {
            Mode::S2s => "s2s",
            Mode::S2t => "s2t",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Config {
    pub app_key: String,
    pub access_key: String,
    pub resource_id: String,
    pub source_language: String,
    pub target_language: String,
    pub mode: Mode,
    /// Unrecognized keys (GUI preferences etc.) — preserved on save.
    #[serde(flatten)]
    pub extra: serde_json::Map<String, serde_json::Value>,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            app_key: String::new(),
            access_key: String::new(),
            resource_id: DEFAULT_RESOURCE_ID.to_string(),
            source_language: "en".to_string(),
            target_language: "zh".to_string(),
            mode: Mode::default(),
            extra: serde_json::Map::new(),
        }
    }
}

impl Config {
    /// Default config path: `~/.booth/config.json`.
    pub fn default_path() -> PathBuf {
        dirs::home_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join(".booth")
            .join("config.json")
    }

    /// Load from `path`, apply env overrides, and validate credentials.
    pub fn load(path: &Path) -> Result<Self, ConfigError> {
        let mut config = if path.exists() {
            let text = std::fs::read_to_string(path).map_err(|source| ConfigError::Io {
                path: path.to_path_buf(),
                source,
            })?;
            serde_json::from_str(&text).map_err(|source| ConfigError::Parse {
                path: path.to_path_buf(),
                source,
            })?
        } else {
            Config::default()
        };
        config.apply_env_overrides();
        Ok(config)
    }

    /// `load()` + fail if credentials are missing (CLI entry point behavior,
    /// mirrors Python `Config.load`).
    pub fn load_validated(path: &Path) -> Result<Self, ConfigError> {
        let config = Self::load(path)?;
        config.validate()?;
        Ok(config)
    }

    pub fn validate(&self) -> Result<(), ConfigError> {
        if self.app_key.is_empty() {
            return Err(ConfigError::MissingField("app_key"));
        }
        if self.access_key.is_empty() {
            return Err(ConfigError::MissingField("access_key"));
        }
        if self.resource_id.is_empty() {
            return Err(ConfigError::MissingField("resource_id"));
        }
        Ok(())
    }

    pub fn save(&self, path: &Path) -> Result<(), ConfigError> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|source| ConfigError::Io {
                path: path.to_path_buf(),
                source,
            })?;
        }
        let text = serde_json::to_string_pretty(self).expect("config serialization cannot fail");
        std::fs::write(path, text).map_err(|source| ConfigError::Io {
            path: path.to_path_buf(),
            source,
        })
    }

    fn apply_env_overrides(&mut self) {
        self.apply_overrides_from(|k| std::env::var(k).ok());
    }

    fn apply_overrides_from(&mut self, get: impl Fn(&str) -> Option<String>) {
        if let Some(v) = get("BOOTH_APP_KEY") {
            self.app_key = v;
        }
        if let Some(v) = get("BOOTH_ACCESS_KEY") {
            self.access_key = v;
        }
        if let Some(v) = get("BOOTH_RESOURCE_ID") {
            self.resource_id = v;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn write_json(dir: &tempfile::TempDir, json: &str) -> PathBuf {
        let path = dir.path().join("config.json");
        std::fs::write(&path, json).unwrap();
        path
    }

    #[test]
    fn defaults_match_python_constants() {
        let c = Config::default();
        assert_eq!(c.resource_id, "volc.service_type.10053");
        assert_eq!(c.source_language, "en");
        assert_eq!(c.target_language, "zh");
        assert_eq!(c.mode, Mode::S2s);
    }

    #[test]
    fn loads_python_written_config() {
        // Exactly what the Python AppConfig.save() writes today.
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(
            &dir,
            r#"{
                "app_key": "ak",
                "access_key": "sk",
                "resource_id": "volc.service_type.10053",
                "show_source_text": true,
                "auto_scroll": false,
                "onboarding_completed": true
            }"#,
        );
        let c = Config::load_validated(&path).unwrap();
        assert_eq!(c.app_key, "ak");
        assert_eq!(c.mode, Mode::S2s); // absent -> default
        assert_eq!(c.source_language, "en");
        // GUI keys preserved in extra
        assert_eq!(c.extra["auto_scroll"], serde_json::json!(false));
    }

    #[test]
    fn save_roundtrip_preserves_unknown_keys() {
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(
            &dir,
            r#"{"app_key":"a","access_key":"b","onboarding_completed":true}"#,
        );
        let c = Config::load(&path).unwrap();
        let out = dir.path().join("out.json");
        c.save(&out).unwrap();
        let reloaded: serde_json::Value =
            serde_json::from_str(&std::fs::read_to_string(&out).unwrap()).unwrap();
        assert_eq!(reloaded["onboarding_completed"], serde_json::json!(true));
        assert_eq!(reloaded["mode"], serde_json::json!("s2s"));
    }

    #[test]
    fn ignores_legacy_mode_string_key_conflict() {
        // Old README suggested "mode": "s2s" in config.json; make sure a
        // legacy file with that key parses into the enum.
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(&dir, r#"{"app_key":"a","access_key":"b","mode":"s2t"}"#);
        let c = Config::load(&path).unwrap();
        assert_eq!(c.mode, Mode::S2t);
    }

    #[test]
    fn missing_credentials_fail_validation() {
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(&dir, r#"{"app_key":"a"}"#);
        let err = Config::load_validated(&path).unwrap_err();
        assert!(matches!(err, ConfigError::MissingField("access_key")));
    }

    #[test]
    fn missing_file_yields_defaults_without_validation() {
        let dir = tempfile::tempdir().unwrap();
        let c = Config::load(&dir.path().join("nope.json")).unwrap();
        assert!(c.app_key.is_empty());
    }

    #[test]
    fn env_vars_override_file() {
        // Injected lookup instead of mutating process env (parallel-safe).
        let mut c = Config {
            app_key: "file_key".into(),
            ..Config::default()
        };
        c.apply_overrides_from(|k| (k == "BOOTH_APP_KEY").then(|| "env_key".to_string()));
        assert_eq!(c.app_key, "env_key");
    }
}
