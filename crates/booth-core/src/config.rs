//! Desktop and CLI settings in ~/.booth/config.json. Preserve unknown fields
//! and keep environment overrides out of the on-disk credentials.

use std::collections::HashSet;
use std::path::{Path, PathBuf};

use booth_proto::understanding::Corpus;
use serde::{Deserialize, Serialize};

pub const WS_URL: &str = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate";
pub const DEFAULT_RESOURCE_ID: &str = "volc.service_type.10053";

#[derive(Debug, thiserror::Error)]
pub enum ConfigError {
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
    #[error("请填写 {0}")]
    MissingField(&'static str),
    #[error("请检查 {0}，其中含有无效字符")]
    InvalidField(&'static str),
    #[error("原文和译文请选择不同的语言")]
    SameLanguage,
    #[error("原文或译文至少有一项须为中文或英语")]
    UnsupportedLanguagePair,
    #[error("英译中术语第 {line} 行{reason}")]
    InvalidTerm { line: usize, reason: &'static str },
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AuthMode {
    ApiKey,
    Legacy,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(default)]
pub struct Config {
    #[serde(skip_serializing_if = "Option::is_none")]
    pub auth_mode: Option<AuthMode>,
    #[serde(skip_serializing_if = "String::is_empty")]
    pub api_key: String,
    pub app_key: String,
    pub access_key: String,
    pub resource_id: String,
    pub source_language: String,
    pub target_language: String,
    /// One hot word or source = translation per line. Kept across language changes.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub en_zh_terms: String,
    pub mode: Mode,
    pub show_source_text: bool,
    pub auto_scroll: bool,
    pub keep_original: bool,
    /// Unrecognized keys (GUI preferences etc.) — preserved on save.
    #[serde(flatten)]
    pub extra: serde_json::Map<String, serde_json::Value>,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            auth_mode: None,
            api_key: String::new(),
            app_key: String::new(),
            access_key: String::new(),
            resource_id: DEFAULT_RESOURCE_ID.to_string(),
            source_language: "en".to_string(),
            target_language: "zh".to_string(),
            en_zh_terms: String::new(),
            mode: Mode::default(),
            show_source_text: true,
            auto_scroll: true,
            keep_original: false,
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

    /// Read the on-disk settings without importing process credentials.
    fn read_file(path: &Path) -> Result<Self, ConfigError> {
        match std::fs::read_to_string(path) {
            Ok(text) => serde_json::from_str(&text).map_err(|source| ConfigError::Parse {
                path: path.into(),
                source,
            }),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(Self::default()),
            Err(source) => Err(ConfigError::Io {
                path: path.into(),
                source,
            }),
        }
    }

    pub fn load(path: &Path) -> Result<Self, ConfigError> {
        let mut config = Self::read_file(path)?;
        config.apply_overrides_from(|k| std::env::var(k).ok());
        Ok(config)
    }

    /// Load and validate credentials before opening any device.
    pub fn load_validated(path: &Path) -> Result<Self, ConfigError> {
        let config = Self::load(path)?;
        config.validate()?;
        Ok(config)
    }

    /// Files predating auth_mode keep their legacy credentials. A fresh
    /// setup or a file with an API key defaults to single-key authentication.
    pub fn auth_mode(&self) -> AuthMode {
        self.auth_mode.unwrap_or({
            if !self.api_key.is_empty() || (self.app_key.is_empty() && self.access_key.is_empty()) {
                AuthMode::ApiKey
            } else {
                AuthMode::Legacy
            }
        })
    }

    pub fn validate(&self) -> Result<(), ConfigError> {
        let credentials: &[(&str, &String)] = match self.auth_mode() {
            AuthMode::ApiKey => &[("api_key", &self.api_key)],
            AuthMode::Legacy => &[("app_key", &self.app_key), ("access_key", &self.access_key)],
        };
        for &(name, value) in credentials.iter().chain(&[
            ("resource_id", &self.resource_id),
            ("source_language", &self.source_language),
            ("target_language", &self.target_language),
        ]) {
            if value.trim().is_empty() {
                return Err(ConfigError::MissingField(name));
            }
            if !value.bytes().all(|b| b.is_ascii_graphic()) {
                return Err(ConfigError::InvalidField(name));
            }
        }
        if self
            .source_language
            .eq_ignore_ascii_case(&self.target_language)
        {
            return Err(ConfigError::SameLanguage);
        }
        let supported = |s: &str| s.eq_ignore_ascii_case("en") || s.eq_ignore_ascii_case("zh");
        if !supported(&self.source_language) && !supported(&self.target_language) {
            return Err(ConfigError::UnsupportedLanguagePair);
        }
        self.session_corpus().map(|_| ())
    }

    /// Validate all edits, but send terms only for the effective English-to-Chinese pair.
    pub(crate) fn session_corpus(&self) -> Result<Option<Corpus>, ConfigError> {
        let enabled = self.source_language.eq_ignore_ascii_case("en")
            && self.target_language.eq_ignore_ascii_case("zh");
        let mut seen = HashSet::new();
        let mut corpus = Corpus::default();
        for (index, line) in self.en_zh_terms.lines().enumerate() {
            let line = line.trim();
            if line.is_empty() {
                continue;
            }
            let invalid = |reason| ConfigError::InvalidTerm {
                line: index + 1,
                reason,
            };
            if seen.len() == 1000 {
                return Err(invalid("超出上限，最多可填写 1000 条"));
            }
            let (source, translation) = match line.split_once('=') {
                Some((source, translation)) => {
                    let (source, translation) = (source.trim(), translation.trim());
                    if source.is_empty() || translation.is_empty() {
                        return Err(invalid("的等号两侧都需要填写内容"));
                    }
                    (source, Some(translation))
                }
                None => (line, None),
            };
            if !seen.insert(source) {
                return Err(invalid("的原文重复"));
            }
            if enabled {
                match translation {
                    Some(text) => {
                        corpus.glossary_list.insert(source.into(), text.into());
                    }
                    None => corpus.hot_words_list.push(source.into()),
                }
            }
        }
        Ok((enabled && !seen.is_empty()).then_some(corpus))
    }

    pub fn save(&self, path: &Path) -> Result<(), ConfigError> {
        self.save_with_env(path, |k| std::env::var(k).is_ok())
    }

    fn save_with_env(
        &self,
        path: &Path,
        overridden: impl Fn(&str) -> bool,
    ) -> Result<(), ConfigError> {
        // Never overwrite a malformed file or copy runtime secrets to disk.
        let stored = Self::read_file(path)?;
        let mut output = self.clone();
        if overridden("BOOTH_API_KEY")
            || overridden("BOOTH_APP_KEY")
            || overridden("BOOTH_ACCESS_KEY")
        {
            output.auth_mode = stored.auth_mode;
        }
        if overridden("BOOTH_API_KEY") {
            output.api_key = stored.api_key;
        }
        if overridden("BOOTH_APP_KEY") {
            output.app_key = stored.app_key;
        }
        if overridden("BOOTH_ACCESS_KEY") {
            output.access_key = stored.access_key;
        }
        if overridden("BOOTH_RESOURCE_ID") {
            output.resource_id = stored.resource_id;
        }
        let parent = path
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .unwrap_or(Path::new("."));
        let io = |source| ConfigError::Io {
            path: path.into(),
            source,
        };
        std::fs::create_dir_all(parent).map_err(io)?;
        // Same-directory atomic rename, owner-only permissions on Unix.
        let mut temp = tempfile::NamedTempFile::new_in(parent).map_err(io)?;
        serde_json::to_writer_pretty(&mut temp, &output).map_err(|e| io(e.into()))?;
        temp.as_file().sync_all().map_err(io)?;
        temp.persist(path).map_err(|e| io(e.error))?;
        Ok(())
    }

    fn apply_overrides_from(&mut self, get: impl Fn(&str) -> Option<String>) {
        if let Some(v) = get("BOOTH_APP_KEY") {
            self.app_key = v;
            self.auth_mode = Some(AuthMode::Legacy);
        }
        if let Some(v) = get("BOOTH_ACCESS_KEY") {
            self.access_key = v;
            self.auth_mode = Some(AuthMode::Legacy);
        }
        // Prefer an explicit API key even when both sets of env vars exist.
        if let Some(v) = get("BOOTH_API_KEY") {
            self.api_key = v;
            self.auth_mode = Some(AuthMode::ApiKey);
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
    fn defaults_to_english_to_chinese_speech() {
        let c = Config::default();
        assert_eq!(c.resource_id, "volc.service_type.10053");
        assert_eq!(c.source_language, "en");
        assert_eq!(c.target_language, "zh");
        assert_eq!(c.mode, Mode::S2s);
    }

    #[test]
    fn loads_booth_1_credentials() {
        // Settings written by the v1 desktop app.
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
        let c = Config::read_file(&path).unwrap();
        c.validate().unwrap();
        assert_eq!(c.app_key, "ak");
        assert_eq!(c.mode, Mode::S2s); // absent -> default
        assert_eq!(c.source_language, "en");
        assert!(!c.auto_scroll);
        assert!(c.show_source_text);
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
        let err = Config::read_file(&path).unwrap().validate().unwrap_err();
        assert!(matches!(err, ConfigError::MissingField("access_key")));
    }

    #[test]
    fn missing_file_yields_defaults_without_validation() {
        let dir = tempfile::tempdir().unwrap();
        let c = Config::read_file(&dir.path().join("nope.json")).unwrap();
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

    #[test]
    fn api_key_needs_no_legacy_keys_and_rejects_invalid_input() {
        let mut c: Config = serde_json::from_str(r#"{"api_key":"single"}"#).unwrap();
        assert_eq!(c.auth_mode(), AuthMode::ApiKey);
        c.validate().unwrap();
        c.api_key = "invalid\r\nvalue".into();
        assert!(matches!(
            c.validate(),
            Err(ConfigError::InvalidField("api_key"))
        ));
        c.auth_mode = Some(AuthMode::Legacy);
        assert!(matches!(
            c.validate(),
            Err(ConfigError::MissingField("app_key"))
        ));
    }

    #[test]
    fn runtime_auth_does_not_change_saved_selection_or_keys() {
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(
            &dir,
            r#"{"api_key":"disk","app_key":"app","access_key":"access","auth_mode":"legacy"}"#,
        );
        let mut c = Config::read_file(&path).unwrap();
        assert_eq!(c.auth_mode(), AuthMode::Legacy);
        c.apply_overrides_from(|k| (k == "BOOTH_API_KEY").then(|| "runtime".into()));
        assert_eq!(c.auth_mode(), AuthMode::ApiKey);
        assert_eq!(c.api_key, "runtime");
        c.save_with_env(&path, |k| k == "BOOTH_API_KEY").unwrap();
        let saved = Config::read_file(&path).unwrap();
        assert_eq!(saved.auth_mode(), AuthMode::Legacy);
        assert_eq!(saved.api_key, "disk");
        c.apply_overrides_from(|k| (k == "BOOTH_APP_KEY").then(|| "override".into()));
        assert_eq!(c.auth_mode(), AuthMode::Legacy);
        c.validate().unwrap();
    }

    #[test]
    fn settings_save_keeps_disk_credentials_private() {
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(&dir, r#"{"access_key":"disk","other":7}"#);
        let mut c = Config::read_file(&path).unwrap();
        c.apply_overrides_from(|_| Some("runtime".into()));
        assert_eq!(c.auth_mode(), AuthMode::ApiKey);
        c.keep_original = true;
        c.save_with_env(&path, |_| true).unwrap();
        let saved = Config::read_file(&path).unwrap();
        assert_eq!(saved.access_key, "disk");
        assert!(saved.app_key.is_empty());
        assert!(saved.api_key.is_empty());
        assert_eq!(saved.auth_mode, None);
        assert_eq!(saved.resource_id, DEFAULT_RESOURCE_ID);
        assert_eq!(saved.extra["other"], 7);
        assert!(saved.keep_original);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(path.metadata().unwrap().permissions().mode() & 0o777, 0o600);
        }
    }

    #[test]
    fn bad_json_is_not_overwritten() {
        let dir = tempfile::tempdir().unwrap();
        let path = write_json(&dir, "{");
        assert!(Config::default().save(&path).is_err());
        assert_eq!(std::fs::read_to_string(path).unwrap(), "{");
    }

    #[test]
    fn terms_reject_empty_sides_and_duplicate_sources_without_echoing_input() {
        let mut c = Config {
            api_key: "test".into(),
            ..Config::default()
        };
        for invalid in [" = private", "private =  ", "  private  ", "private = 私有"] {
            c.en_zh_terms = format!("private\n\n{invalid}");
            let error = c.validate().unwrap_err();
            assert!(matches!(error, ConfigError::InvalidTerm { line: 3, .. }));
            assert!(!error.to_string().contains("private"));
        }
        c.en_zh_terms = "word = 词\nword = 单词".into();
        assert!(matches!(
            c.validate(),
            Err(ConfigError::InvalidTerm { line: 2, .. })
        ));
    }

    #[test]
    fn terms_limit_counts_only_nonempty_lines() {
        let mut c = Config {
            api_key: "test".into(),
            en_zh_terms: (0..1000).map(|i| format!("\nword{i}\n")).collect(),
            ..Config::default()
        };
        c.validate().unwrap();
        c.en_zh_terms.push_str("one too many");
        assert!(matches!(
            c.validate(),
            Err(ConfigError::InvalidTerm { line: 2001, .. })
        ));
    }

    #[test]
    fn rejects_whitespace_and_identical_languages() {
        let mut c = Config {
            app_key: " ".into(),
            access_key: "secret".into(),
            ..Default::default()
        };
        assert!(c.validate().is_err());
        c.app_key = "a".into();
        c.target_language = "EN".into();
        assert!(matches!(c.validate(), Err(ConfigError::SameLanguage)));
    }
}
