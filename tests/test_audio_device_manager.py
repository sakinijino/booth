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


@patch("subprocess.run")
def test_get_current_system_output_macos(mock_run, device_manager):
    """Test getting current system output on macOS"""
    mock_run.return_value = MagicMock(stdout="50\n", returncode=0)

    result = device_manager.get_current_system_output()

    assert result == "system_default"
    mock_run.assert_called_once()


@patch("subprocess.run")
def test_get_current_system_output_error(mock_run, device_manager):
    """Test error handling when getting system output"""
    mock_run.side_effect = Exception("AppleScript failed")

    result = device_manager.get_current_system_output()

    assert result is None


def test_set_system_output_macos(device_manager):
    """Test setting system output on macOS (not yet implemented)"""
    result = device_manager.set_system_output("BlackHole 2ch")

    # Currently returns False as it's not implemented
    assert result is False


@patch.object(AudioDeviceManager, "get_current_system_output")
def test_save_current_configuration(mock_get_output, device_manager):
    """Test saving current configuration"""
    mock_get_output.return_value = "Built-in Output"

    device_manager.save_current_configuration()

    assert device_manager.original_output_device == "Built-in Output"
    mock_get_output.assert_called_once()


@patch.object(AudioDeviceManager, "get_current_system_output")
def test_save_current_configuration_error(mock_get_output, device_manager):
    """Test error handling when saving configuration"""
    mock_get_output.side_effect = Exception("Failed to get output")

    # Should not raise, just log warning
    device_manager.save_current_configuration()

    assert device_manager.original_output_device is None


@patch.object(AudioDeviceManager, "detect_devices")
@patch.object(AudioDeviceManager, "save_current_configuration")
def test_setup_translation_routing_success(
    mock_save, mock_detect, mock_devices, device_manager
):
    """Test successful translation routing setup"""
    mock_detect.return_value = {
        "blackhole_id": 2,
        "default_output_id": 0,
        "devices": mock_devices,
    }

    device_manager.setup_translation_routing()

    mock_detect.assert_called_once()
    mock_save.assert_called_once()


@patch.object(AudioDeviceManager, "detect_devices")
def test_setup_translation_routing_error(mock_detect, device_manager):
    """Test error handling in setup"""
    mock_detect.side_effect = AudioDeviceError("Device detection failed")

    with pytest.raises(AudioDeviceError):
        device_manager.setup_translation_routing()


def test_restore_original_configuration(device_manager):
    """Test restoring original configuration"""
    device_manager.original_output_device = "Built-in Output"

    # Should not raise
    device_manager.restore_original_configuration()


def test_restore_original_configuration_no_config(device_manager):
    """Test restore when no original config was saved"""
    # Should not raise
    device_manager.restore_original_configuration()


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


@patch.object(AudioDeviceManager, "setup_translation_routing")
@patch.object(AudioDeviceManager, "restore_original_configuration")
def test_context_manager(mock_restore, mock_setup, device_manager):
    """Test context manager"""
    with device_manager as dm:
        assert dm is device_manager
        mock_setup.assert_called_once()

    mock_restore.assert_called_once()
