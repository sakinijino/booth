"""Tests for configuration management"""

import json

import pytest

from src.config import (
    DEFAULT_MODE,
    DEFAULT_SOURCE_LANGUAGE,
    DEFAULT_TARGET_LANGUAGE,
    SUPPORTED_LANGUAGES,
    WS_URL,
    Config,
    ConfigError,
)


class TestSupportedLanguages:
    """Test SUPPORTED_LANGUAGES constant"""

    def test_contains_expected_languages(self):
        """All API-supported languages should be present"""
        expected_codes = {"zh", "en", "ja", "de", "fr", "es", "pt", "id"}
        assert set(SUPPORTED_LANGUAGES.keys()) == expected_codes

    def test_does_not_contain_korean(self):
        """Korean is not supported by the Volcano AST API"""
        assert "ko" not in SUPPORTED_LANGUAGES

    def test_each_entry_has_display_name(self):
        """Every language code should have a non-empty display name"""
        for code, name in SUPPORTED_LANGUAGES.items():
            assert isinstance(name, str) and name.strip(), (
                f"Language '{code}' has empty display name"
            )


class TestModuleConstants:
    """Test module-level constants replacing dataclass fields"""

    def test_ws_url_is_module_constant(self):
        """WS_URL should be a module constant, not a Config field"""
        assert WS_URL == "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
        assert not hasattr(Config(), "ws_url"), "ws_url should not be a Config field"

    def test_default_mode_is_module_constant(self):
        """DEFAULT_MODE should be a module constant, not a Config field"""
        assert DEFAULT_MODE == "s2s"
        assert not hasattr(Config(), "mode"), "mode should not be a Config field"

    def test_default_source_language_constant(self):
        assert DEFAULT_SOURCE_LANGUAGE == "en"

    def test_default_target_language_constant(self):
        assert DEFAULT_TARGET_LANGUAGE == "zh"


class TestConfig:
    """Test configuration loading and validation"""

    def test_load_valid_config(self, tmp_path):
        """Test loading a valid configuration file"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
        }
        config_file.write_text(json.dumps(config_data))

        config = Config.load(config_file)

        assert config.app_key == "test_app_key"
        assert config.access_key == "test_access_key"
        assert config.resource_id == "test_resource_id"

    def test_load_missing_file(self, tmp_path):
        """Test error handling when config file doesn't exist"""
        config_file = tmp_path / "nonexistent.json"

        with pytest.raises(ConfigError, match="Config file not found"):
            Config.load(config_file)

    def test_load_invalid_json(self, tmp_path):
        """Test error handling for invalid JSON"""
        config_file = tmp_path / "config.json"
        config_file.write_text("{ invalid json }")

        with pytest.raises(ConfigError, match="Invalid JSON"):
            Config.load(config_file)

    def test_missing_required_field(self, tmp_path):
        """Test validation of required fields"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            # Missing access_key and resource_id
        }
        config_file.write_text(json.dumps(config_data))

        with pytest.raises(ConfigError, match="cannot be empty"):
            Config.load(config_file)

    def test_empty_field_values(self, tmp_path):
        """Test validation rejects empty strings"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
        }
        config_file.write_text(json.dumps(config_data))

        with pytest.raises(ConfigError, match="cannot be empty"):
            Config.load(config_file)

    def test_default_values(self, tmp_path):
        """Test that optional fields have sensible defaults"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
        }
        config_file.write_text(json.dumps(config_data))

        config = Config.load(config_file)

        assert config.source_language == DEFAULT_SOURCE_LANGUAGE
        assert config.target_language == DEFAULT_TARGET_LANGUAGE

    def test_output_device_name_is_transient(self, tmp_path):
        """output_device_name should be ignored when loading from JSON"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
            "output_device_name": "MacBook Pro Speakers",
        }
        config_file.write_text(json.dumps(config_data))

        config = Config.load(config_file)

        assert config.output_device_name == ""

    def test_config_load_ignores_persisted_languages(self, tmp_path):
        """Old JSON with source/target language should be ignored — always use defaults"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
            "source_language": "ja",
            "target_language": "de",
        }
        config_file.write_text(json.dumps(config_data))

        config = Config.load(config_file)

        assert config.source_language == DEFAULT_SOURCE_LANGUAGE
        assert config.target_language == DEFAULT_TARGET_LANGUAGE

    def test_config_load_ignores_old_ws_url_field(self, tmp_path):
        """Old JSON with ws_url should be silently ignored"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
            "ws_url": "wss://custom.server.com/api",
            "mode": "s2s",
        }
        config_file.write_text(json.dumps(config_data))

        # Should not raise; ws_url and mode are simply ignored
        config = Config.load(config_file)
        assert not hasattr(config, "ws_url")
        assert not hasattr(config, "mode")
