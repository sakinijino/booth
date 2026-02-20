"""Configuration management for Booth"""

import json
from dataclasses import dataclass
from pathlib import Path

CONFIG_PATH = Path.home() / ".booth" / "config.json"

# 火山引擎 AST API 支持的语言
# API 升级后只需在此处增减
SUPPORTED_LANGUAGES: dict[str, str] = {
    "zh": "中文",
    "en": "English",
    "ja": "日本語",
    "de": "Deutsch",
    "fr": "Français",
    "es": "Español",
    "pt": "Português",
    "id": "Bahasa Indonesia",
}


class ConfigError(Exception):
    """Raised when there's an error loading or validating configuration"""

    pass


@dataclass
class Config:
    """Application configuration — shared by CLI and GUI engine"""

    app_key: str = ""
    access_key: str = ""
    resource_id: str = "volc.service_type.10053"
    ws_url: str = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
    source_language: str = "en"
    target_language: str = "zh"
    mode: str = "s2s"
    output_device_name: str = ""

    def is_valid(self) -> bool:
        """Return True if all required API credentials are filled."""
        return bool(
            self.app_key.strip()
            and self.access_key.strip()
            and self.resource_id.strip()
        )

    @classmethod
    def load(cls, config_path: Path = CONFIG_PATH) -> "Config":
        """Load and validate configuration from a JSON file.

        Raises:
            ConfigError: if the file is missing, invalid JSON, or required
                         fields (app_key, access_key, resource_id) are empty.
        """
        if not config_path.exists():
            raise ConfigError(
                f"Config file not found: {config_path}\n"
                "Run the GUI app to configure credentials, or create the file manually."
            )

        try:
            with open(config_path) as f:
                data = json.load(f)
        except json.JSONDecodeError as e:
            raise ConfigError(f"Invalid JSON in config file: {e}")

        config = cls(**{k: v for k, v in data.items() if k in cls.__dataclass_fields__})

        for field in ("app_key", "access_key", "resource_id"):
            if not getattr(config, field).strip():
                raise ConfigError(f"Field '{field}' cannot be empty")

        return config
