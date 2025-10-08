"""Tests for configuration management"""

import json

import pytest

from src.config import Config, ConfigError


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

        with pytest.raises(ConfigError, match="Missing required field"):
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

        assert config.ws_url == "wss://openspeech.bytedance.com/api/v4/ast/v2/translate"
        assert config.source_language == "en"
        assert config.target_language == "zh"
        assert config.mode == "s2s"

    def test_custom_optional_values(self, tmp_path):
        """Test overriding optional configuration values"""
        config_file = tmp_path / "config.json"
        config_data = {
            "app_key": "test_app_key",
            "access_key": "test_access_key",
            "resource_id": "test_resource_id",
            "source_language": "zh",
            "target_language": "en",
            "ws_url": "wss://custom.server.com/api",
        }
        config_file.write_text(json.dumps(config_data))

        config = Config.load(config_file)

        assert config.source_language == "zh"
        assert config.target_language == "en"
        assert config.ws_url == "wss://custom.server.com/api"
