"""Configuration management for RT Translate"""

import json
from dataclasses import dataclass
from pathlib import Path


class ConfigError(Exception):
    """Raised when there's an error loading or validating configuration"""

    pass


@dataclass
class Config:
    """Application configuration"""

    app_key: str
    access_key: str
    resource_id: str
    ws_url: str = "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
    source_language: str = "en"
    target_language: str = "zh"
    mode: str = "s2s"  # speech-to-speech

    @classmethod
    def load(cls, config_path: Path) -> "Config":
        """
        Load configuration from a JSON file

        Args:
            config_path: Path to the configuration file

        Returns:
            Config instance

        Raises:
            ConfigError: If file doesn't exist, JSON is invalid, or required fields are missing
        """
        if not config_path.exists():
            raise ConfigError(f"Config file not found: {config_path}")

        try:
            with open(config_path, "r") as f:
                data = json.load(f)
        except json.JSONDecodeError as e:
            raise ConfigError(f"Invalid JSON in config file: {e}")

        # Validate required fields
        required_fields = ["app_key", "access_key", "resource_id"]
        for field in required_fields:
            if field not in data:
                raise ConfigError(f"Missing required field: {field}")
            if (
                not data[field]
                or not isinstance(data[field], str)
                or not data[field].strip()
            ):
                raise ConfigError(f"Field '{field}' cannot be empty")

        # Create config with defaults for optional fields
        return cls(
            app_key=data["app_key"],
            access_key=data["access_key"],
            resource_id=data["resource_id"],
            ws_url=data.get("ws_url", cls.ws_url),
            source_language=data.get("source_language", cls.source_language),
            target_language=data.get("target_language", cls.target_language),
            mode=data.get("mode", cls.mode),
        )
