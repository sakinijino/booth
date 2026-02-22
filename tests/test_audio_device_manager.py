"""Tests for audio device manager"""

from unittest.mock import MagicMock, patch

import pytest

from src.audio_device_manager import AudioDeviceError, AudioDeviceManager


@pytest.fixture
def mock_devices():
    """Mock audio devices"""
    return [
        {"name": "Built-in Output", "max_input_channels": 0, "max_output_channels": 2},
        {
            "name": "Built-in Microphone",
            "max_input_channels": 1,
            "max_output_channels": 0,
        },
        {"name": "BlackHole 2ch", "max_input_channels": 2, "max_output_channels": 2},
    ]


@pytest.fixture
def device_manager():
    """Create device manager instance"""
    return AudioDeviceManager()


def test_init(device_manager):
    """Test device manager initialization"""
    assert device_manager.original_output_device is None
    assert device_manager.original_input_device is None
    assert device_manager.blackhole_device_id is None
    assert device_manager.default_output_device_id is None


@patch("sounddevice.query_devices")
def test_detect_devices_success(mock_query, mock_devices, device_manager):
    """Test successful device detection"""
    # Mock query_devices to return our mock devices
    mock_query.side_effect = [
        mock_devices,  # First call: query all devices
        {"name": "Built-in Output", "index": 0},  # Second call: query default output
    ]

    result = device_manager.detect_devices()

    assert result["blackhole_id"] == 2
    assert result["default_output_id"] == 0
    assert len(result["devices"]) == 3
    assert device_manager.blackhole_device_id == 2
    assert device_manager.default_output_device_id == 0


@patch("sounddevice.query_devices")
def test_detect_devices_no_blackhole(mock_query, device_manager):
    """Test device detection when BlackHole is not installed"""
    # Mock devices without BlackHole
    mock_query.return_value = [
        {"name": "Built-in Output", "max_input_channels": 0, "max_output_channels": 2},
        {
            "name": "Built-in Microphone",
            "max_input_channels": 1,
            "max_output_channels": 0,
        },
    ]

    with pytest.raises(AudioDeviceError) as exc_info:
        device_manager.detect_devices()

    assert "BlackHole device not found" in str(exc_info.value)
    assert "brew install blackhole-2ch" in str(exc_info.value)


@patch("sounddevice.query_devices")
def test_detect_devices_error(mock_query, device_manager):
    """Test device detection error handling"""
    mock_query.side_effect = Exception("Device query failed")

    with pytest.raises(AudioDeviceError) as exc_info:
        device_manager.detect_devices()

    assert "Device detection failed" in str(exc_info.value)


# --- SwitchAudioSource integration tests ---


@patch("subprocess.run")
def test_check_switchaudio_installed_true(mock_run, device_manager):
    """Test SwitchAudioSource is detected when installed"""
    mock_run.return_value = MagicMock(returncode=0)

    assert device_manager.check_switchaudio_installed() is True
    mock_run.assert_called_once()


@patch("subprocess.run")
def test_check_switchaudio_installed_false(mock_run, device_manager):
    """Test SwitchAudioSource not found"""
    mock_run.side_effect = FileNotFoundError("SwitchAudioSource not found")

    assert device_manager.check_switchaudio_installed() is False


@patch("subprocess.run")
def test_list_output_devices(mock_run, device_manager):
    """Test listing output devices via SwitchAudioSource"""
    mock_run.return_value = MagicMock(
        returncode=0,
        stdout="MacBook Pro Speakers\nExternal Headphones\nBlackHole 2ch\n",
    )

    devices = device_manager.list_output_devices()

    assert devices == ["MacBook Pro Speakers", "External Headphones", "BlackHole 2ch"]
    # Verify called with correct args
    call_args = mock_run.call_args
    assert "SwitchAudioSource" in call_args[0][0]


@patch("subprocess.run")
def test_list_output_devices_not_installed(mock_run, device_manager):
    """Test listing devices when SwitchAudioSource is not installed"""
    mock_run.side_effect = FileNotFoundError()

    devices = device_manager.list_output_devices()

    assert devices == []


@patch("subprocess.run")
def test_list_output_devices_empty(mock_run, device_manager):
    """Test listing devices returns empty for blank output"""
    mock_run.return_value = MagicMock(returncode=0, stdout="\n")

    devices = device_manager.list_output_devices()

    assert devices == []


@patch("subprocess.run")
def test_get_current_system_output(mock_run, device_manager):
    """Test getting current system output via SwitchAudioSource"""
    mock_run.return_value = MagicMock(
        returncode=0,
        stdout="MacBook Pro Speakers\n",
    )

    result = device_manager.get_current_system_output()

    assert result == "MacBook Pro Speakers"


@patch("subprocess.run")
def test_get_current_system_output_not_installed(mock_run, device_manager):
    """Test getting system output when SwitchAudioSource not installed"""
    mock_run.side_effect = FileNotFoundError()

    result = device_manager.get_current_system_output()

    assert result is None


@patch("subprocess.run")
def test_get_current_system_output_error(mock_run, device_manager):
    """Test error handling when getting system output"""
    mock_run.side_effect = Exception("Command failed")

    result = device_manager.get_current_system_output()

    assert result is None


@patch("subprocess.run")
def test_set_system_output_success(mock_run, device_manager):
    """Test setting system output via SwitchAudioSource"""
    mock_run.return_value = MagicMock(returncode=0)

    result = device_manager.set_system_output("BlackHole 2ch")

    assert result is True
    call_args = mock_run.call_args
    assert "BlackHole 2ch" in call_args[0][0]


@patch("subprocess.run")
def test_set_system_output_failure(mock_run, device_manager):
    """Test failure when setting system output"""
    mock_run.return_value = MagicMock(returncode=1, stderr="Device not found")

    result = device_manager.set_system_output("NonExistent Device")

    assert result is False


@patch("subprocess.run")
def test_set_system_output_not_installed(mock_run, device_manager):
    """Test setting output when SwitchAudioSource not installed"""
    mock_run.side_effect = FileNotFoundError()

    result = device_manager.set_system_output("BlackHole 2ch")

    assert result is False


# --- Updated routing tests ---


@patch.object(AudioDeviceManager, "get_current_system_output")
def test_save_current_configuration(mock_get_output, device_manager):
    """Test saving current configuration"""
    mock_get_output.return_value = "MacBook Pro Speakers"

    device_manager.save_current_configuration()

    assert device_manager.original_output_device == "MacBook Pro Speakers"
    mock_get_output.assert_called_once()


@patch.object(AudioDeviceManager, "get_current_system_output")
def test_save_current_configuration_error(mock_get_output, device_manager):
    """Test error handling when saving configuration"""
    mock_get_output.side_effect = Exception("Failed to get output")

    # Should not raise, just log warning
    device_manager.save_current_configuration()

    assert device_manager.original_output_device is None


@patch.object(AudioDeviceManager, "set_system_output")
@patch.object(AudioDeviceManager, "save_current_configuration")
@patch.object(AudioDeviceManager, "detect_devices")
def test_setup_translation_routing_auto_switch(
    mock_detect, mock_save, mock_set_output, mock_devices, device_manager
):
    """Test that setup_translation_routing auto-switches to BlackHole"""

    def fake_detect():
        device_manager.blackhole_device_name = "BlackHole 2ch"
        device_manager.blackhole_device_id = 2

    mock_detect.side_effect = fake_detect
    mock_set_output.return_value = True

    device_manager.setup_translation_routing()

    mock_detect.assert_called_once()
    mock_save.assert_called_once()
    mock_set_output.assert_called_once_with("BlackHole 2ch")


@patch.object(AudioDeviceManager, "set_system_output")
@patch.object(AudioDeviceManager, "save_current_configuration")
@patch.object(AudioDeviceManager, "detect_devices")
def test_setup_translation_routing_switch_fails_gracefully(
    mock_detect, mock_save, mock_set_output, mock_devices, device_manager
):
    """Test routing setup continues even if auto-switch fails (fallback to manual)"""

    def fake_detect():
        device_manager.blackhole_device_name = "BlackHole 2ch"
        device_manager.blackhole_device_id = 2

    mock_detect.side_effect = fake_detect
    mock_set_output.return_value = False  # Switch failed

    # Should NOT raise - falls back to manual mode
    device_manager.setup_translation_routing()

    mock_set_output.assert_called_once_with("BlackHole 2ch")


@patch.object(AudioDeviceManager, "detect_devices")
def test_setup_translation_routing_error(mock_detect, device_manager):
    """Test error handling in setup"""
    mock_detect.side_effect = AudioDeviceError("Device detection failed")

    with pytest.raises(AudioDeviceError):
        device_manager.setup_translation_routing()


@patch.object(AudioDeviceManager, "set_system_output")
def test_restore_original_configuration(mock_set_output, device_manager):
    """Test restoring original configuration auto-switches back"""
    device_manager.original_output_device = "MacBook Pro Speakers"
    mock_set_output.return_value = True

    device_manager.restore_original_configuration()

    mock_set_output.assert_called_once_with("MacBook Pro Speakers")


@patch.object(AudioDeviceManager, "set_system_output")
def test_restore_original_configuration_no_config(mock_set_output, device_manager):
    """Test restore when no original config was saved"""
    device_manager.restore_original_configuration()

    mock_set_output.assert_not_called()


@patch.object(AudioDeviceManager, "set_system_output")
def test_restore_original_configuration_switch_fails(mock_set_output, device_manager):
    """Test restore handles switch failure gracefully"""
    device_manager.original_output_device = "MacBook Pro Speakers"
    mock_set_output.return_value = False

    # Should not raise
    device_manager.restore_original_configuration()


# --- Device ID resolution ---


@patch("sounddevice.query_devices")
def test_get_blackhole_device_id(mock_query, mock_devices, device_manager):
    """Test getting BlackHole device ID"""
    mock_query.side_effect = [
        mock_devices,
        {"name": "Built-in Output", "index": 0},
    ]

    device_id = device_manager.get_blackhole_device_id()

    assert device_id == 2


@patch("sounddevice.query_devices")
def test_get_blackhole_device_id_not_found(mock_query, device_manager):
    """Test getting BlackHole device ID when not found"""
    mock_query.return_value = [
        {"name": "Built-in Output", "max_input_channels": 0, "max_output_channels": 2},
    ]

    device_id = device_manager.get_blackhole_device_id()

    assert device_id is None


@patch("sounddevice.query_devices")
def test_get_output_device_id(mock_query, mock_devices, device_manager):
    """Test getting output device ID"""
    mock_query.side_effect = [
        mock_devices,
        {"name": "Built-in Output", "index": 0},
    ]

    device_id = device_manager.get_output_device_id()

    assert device_id == 0


@patch("sounddevice.query_devices")
def test_get_output_device_id_is_blackhole(mock_query, mock_devices, device_manager):
    """Test warning when output device is BlackHole"""
    # Mock default output to be BlackHole
    mock_query.side_effect = [
        mock_devices,
        {"name": "BlackHole 2ch", "index": 2},
    ]

    device_id = device_manager.get_output_device_id()

    assert device_id == 2  # Still returns it, but should log warning


@patch("sounddevice.query_devices")
def test_get_output_device_id_by_name(mock_query, device_manager):
    """Test resolving output device ID by name"""
    devices = [
        {"name": "Built-in Output", "max_input_channels": 0, "max_output_channels": 2},
        {
            "name": "External Headphones",
            "max_input_channels": 0,
            "max_output_channels": 2,
        },
        {"name": "BlackHole 2ch", "max_input_channels": 2, "max_output_channels": 2},
    ]
    mock_query.return_value = devices

    device_id = device_manager.get_output_device_id_by_name("External Headphones")

    assert device_id == 1


@patch("sounddevice.query_devices")
def test_get_output_device_id_by_name_not_found(mock_query, device_manager):
    """Test returns None when device name not found"""
    devices = [
        {"name": "Built-in Output", "max_input_channels": 0, "max_output_channels": 2},
    ]
    mock_query.return_value = devices

    device_id = device_manager.get_output_device_id_by_name("NonExistent")

    assert device_id is None


# --- BlackHole device name resolution ---


@patch("sounddevice.query_devices")
def test_get_blackhole_device_name(mock_query, mock_devices, device_manager):
    """Test getting the BlackHole device name for SwitchAudioSource"""
    mock_query.side_effect = [
        mock_devices,
        {"name": "Built-in Output", "index": 0},
    ]

    device_manager.detect_devices()

    assert device_manager.blackhole_device_name == "BlackHole 2ch"


# --- Context manager ---


@patch.object(AudioDeviceManager, "setup_translation_routing")
@patch.object(AudioDeviceManager, "restore_original_configuration")
def test_context_manager(mock_restore, mock_setup, device_manager):
    """Test context manager"""
    with device_manager as dm:
        assert dm is device_manager
        mock_setup.assert_called_once()

    mock_restore.assert_called_once()


class TestCheckBrewInstalled:
    def test_brew_installed(self, device_manager):
        with patch("subprocess.run") as mock_run:
            mock_run.return_value = MagicMock(returncode=0)
            assert device_manager.check_brew_installed() is True
            mock_run.assert_called_once_with(["brew", "--version"], capture_output=True, timeout=5)

    def test_brew_not_found(self, device_manager):
        with patch("subprocess.run", side_effect=FileNotFoundError):
            assert device_manager.check_brew_installed() is False

    def test_brew_timeout(self, device_manager):
        import subprocess as subprocess_module

        with patch("subprocess.run", side_effect=subprocess_module.TimeoutExpired("brew", 5)):
            assert device_manager.check_brew_installed() is False

    def test_brew_nonzero_returncode(self, device_manager):
        with patch("subprocess.run") as mock_run:
            mock_run.return_value = MagicMock(returncode=1)
            assert device_manager.check_brew_installed() is False
