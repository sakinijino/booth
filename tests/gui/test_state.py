"""Tests for gui/state.py - AppConfig and StateManager"""

import json
from unittest.mock import patch

from gui.state import AppConfig, AppState, StateManager
from src.config import DEFAULT_SOURCE_LANGUAGE, DEFAULT_TARGET_LANGUAGE

# ---------------------------------------------------------------------------
# AppConfig tests (no Qt required)
# ---------------------------------------------------------------------------


def test_app_config_defaults():
    config = AppConfig()
    assert config.app_key == ""
    assert config.access_key == ""
    assert config.resource_id == "volc.service_type.10053"
    assert config.source_language == DEFAULT_SOURCE_LANGUAGE
    assert config.target_language == DEFAULT_TARGET_LANGUAGE
    assert config.onboarding_completed is False


def test_app_config_is_valid():
    config = AppConfig(
        app_key="mykey",
        access_key="myaccess",
        resource_id="volc.service_type.10053",
    )
    assert config.is_valid() is True


def test_app_config_invalid_when_empty():
    config = AppConfig()
    assert config.is_valid() is False


def test_app_config_invalid_when_partial():
    config = AppConfig(app_key="key")
    assert config.is_valid() is False


def test_app_config_is_a_config():
    """AppConfig inherits Config — no adapter needed."""
    from src.config import Config

    assert issubclass(AppConfig, Config)
    app_config = AppConfig(app_key="k", access_key="a", resource_id="r")
    assert isinstance(app_config, Config)
    assert app_config.app_key == "k"


def test_app_config_save_load(tmp_path, monkeypatch):
    monkeypatch.setattr("gui.state.CONFIG_PATH", tmp_path / "config.json")

    config = AppConfig(
        app_key="saved_key",
        access_key="saved_access",
        resource_id="volc.r",
        source_language="zh",
        target_language="en",
        onboarding_completed=True,
    )
    config.save()

    loaded = AppConfig.load()
    assert loaded.app_key == "saved_key"
    assert loaded.access_key == "saved_access"
    assert loaded.resource_id == "volc.r"
    # Languages are transient — always reset to defaults on load
    assert loaded.source_language == DEFAULT_SOURCE_LANGUAGE
    assert loaded.target_language == DEFAULT_TARGET_LANGUAGE
    assert loaded.onboarding_completed is True


def test_app_config_save_does_not_persist_languages(tmp_path, monkeypatch):
    """source_language, target_language, output_device_name should be absent from saved JSON"""
    config_file = tmp_path / "config.json"
    monkeypatch.setattr("gui.state.CONFIG_PATH", config_file)

    config = AppConfig(
        app_key="k",
        access_key="a",
        resource_id="r",
        source_language="ja",
        target_language="de",
        output_device_name="MacBook Pro Speakers",
    )
    config.save()

    data = json.loads(config_file.read_text())
    assert "source_language" not in data
    assert "target_language" not in data
    assert "output_device_name" not in data
    assert "font_size" not in data


def test_app_config_has_no_font_size_field():
    assert not hasattr(AppConfig(), "font_size")


def test_app_config_load_resets_language_to_default(tmp_path, monkeypatch):
    """Even if old JSON has language fields, loaded config must use defaults"""
    config_file = tmp_path / "config.json"
    monkeypatch.setattr("gui.state.CONFIG_PATH", config_file)

    # Manually write a JSON that contains language fields (legacy data)
    config_file.write_text(
        json.dumps(
            {
                "app_key": "k",
                "access_key": "a",
                "resource_id": "r",
                "source_language": "ja",
                "target_language": "de",
            }
        )
    )

    loaded = AppConfig.load()
    assert loaded.source_language == DEFAULT_SOURCE_LANGUAGE
    assert loaded.target_language == DEFAULT_TARGET_LANGUAGE


def test_app_config_load_resets_output_device_to_default(tmp_path, monkeypatch):
    """Old JSON with output_device_name should be ignored — always reset to empty string"""
    config_file = tmp_path / "config.json"
    monkeypatch.setattr("gui.state.CONFIG_PATH", config_file)

    config_file.write_text(
        json.dumps(
            {
                "app_key": "k",
                "access_key": "a",
                "resource_id": "r",
                "output_device_name": "MacBook Pro Speakers",
            }
        )
    )

    loaded = AppConfig.load()
    assert loaded.output_device_name == ""


def test_app_config_load_missing_file(tmp_path, monkeypatch):
    monkeypatch.setattr("gui.state.CONFIG_PATH", tmp_path / "nonexistent.json")

    config = AppConfig.load()
    assert config.app_key == ""
    assert config.access_key == ""


# ---------------------------------------------------------------------------
# StateManager tests (require qapp for QObject)
# ---------------------------------------------------------------------------


def test_state_manager_initial_unconfigured(qapp):
    with patch(
        "gui.state.AppConfig.load",
        return_value=AppConfig(onboarding_completed=False),
    ):
        manager = StateManager()
    assert manager.state == AppState.UNCONFIGURED


def test_state_manager_initial_idle(qapp):
    with patch(
        "gui.state.AppConfig.load",
        return_value=AppConfig(onboarding_completed=True),
    ):
        manager = StateManager()
    assert manager.state == AppState.IDLE


def test_state_manager_set_state_emits_signal(qapp):
    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    received = []
    manager.state_changed.connect(lambda s: received.append(s))

    manager.set_state(AppState.IDLE)
    assert received == [AppState.IDLE]


def test_state_manager_no_duplicate_emit(qapp):
    with patch(
        "gui.state.AppConfig.load",
        return_value=AppConfig(onboarding_completed=True),
    ):
        manager = StateManager()
    # manager starts as IDLE

    received = []
    manager.state_changed.connect(lambda s: received.append(s))

    manager.set_state(AppState.IDLE)  # same state, no emit
    assert received == []

    manager.set_state(AppState.TRANSLATING)
    assert received == [AppState.TRANSLATING]


def test_state_manager_add_translation_emits_signal(qapp):
    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    received = []
    manager.translation_text.connect(lambda s, t: received.append((s, t)))

    manager.add_translation("hello", "你好")
    assert received == [("hello", "你好")]


def test_state_manager_crash_recovery_detected(qapp, tmp_path, monkeypatch):
    state_file = tmp_path / "state.json"
    state_file.write_text(json.dumps({"was_translating": True}))
    monkeypatch.setattr("gui.state.STATE_FILE", state_file)

    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    result = manager.check_crash_recovery()
    assert result is True
    assert not state_file.exists()


def test_state_manager_save_running_state_with_device(qapp, tmp_path, monkeypatch):
    state_file = tmp_path / "state.json"
    monkeypatch.setattr("gui.state.STATE_FILE", state_file)
    monkeypatch.setattr("gui.state.CONFIG_PATH", tmp_path / "config.json")

    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    manager.save_running_state(True, original_output_device="MacBook Pro Speakers")

    data = json.loads(state_file.read_text())
    assert data["was_translating"] is True
    assert data["original_output_device"] == "MacBook Pro Speakers"


def test_state_manager_crash_recovery_restores_device(qapp, tmp_path, monkeypatch):
    """On crash recovery, restore original output device via SwitchAudioSource"""
    state_file = tmp_path / "state.json"
    state_file.write_text(
        json.dumps(
            {
                "was_translating": True,
                "original_output_device": "MacBook Pro Speakers",
            }
        )
    )
    monkeypatch.setattr("gui.state.STATE_FILE", state_file)

    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    with patch("gui.state.AudioDeviceManager") as mock_dm_cls:
        mock_dm = mock_dm_cls.return_value
        mock_dm.set_system_output.return_value = True

        result = manager.check_crash_recovery()

    assert result is True
    mock_dm.set_system_output.assert_called_once_with("MacBook Pro Speakers")
    assert not state_file.exists()


def test_state_manager_no_crash_recovery(qapp, tmp_path, monkeypatch):
    monkeypatch.setattr("gui.state.STATE_FILE", tmp_path / "no_state.json")

    with patch("gui.state.AppConfig.load", return_value=AppConfig()):
        manager = StateManager()

    result = manager.check_crash_recovery()
    assert result is False
