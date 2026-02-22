"""Tests for CLI device selection flow"""

from unittest.mock import MagicMock, patch

import pytest

from scripts.cli import check_brew_and_tools, select_output_device, validate_language


def test_select_output_device_interactive():
    """Test interactive device selection"""
    devices = ["MacBook Pro Speakers", "External Headphones", "BlackHole 2ch"]

    with patch("builtins.input", return_value="2"):
        result = select_output_device(devices)

    assert result == "External Headphones"


def test_select_output_device_default():
    """Test pressing enter selects first non-BlackHole device"""
    devices = ["MacBook Pro Speakers", "External Headphones", "BlackHole 2ch"]

    with patch("builtins.input", return_value=""):
        result = select_output_device(devices)

    assert result == "MacBook Pro Speakers"


def test_select_output_device_filters_blackhole():
    """Test that BlackHole is excluded from choices"""
    devices = ["MacBook Pro Speakers", "BlackHole 2ch", "External Headphones"]

    with patch("builtins.input", return_value="1"):
        result = select_output_device(devices)

    # BlackHole should be filtered, so choice 1 = MacBook Pro Speakers
    assert result == "MacBook Pro Speakers"


def test_select_output_device_invalid_then_valid():
    """Test handling invalid input then valid input"""
    devices = ["MacBook Pro Speakers", "External Headphones"]

    with patch("builtins.input", side_effect=["abc", "0", "5", "1"]):
        result = select_output_device(devices)

    assert result == "MacBook Pro Speakers"


def test_select_output_device_marks_current():
    """Test that current device is marked in list"""
    devices = ["MacBook Pro Speakers", "External Headphones"]

    with patch("builtins.input", return_value=""):
        result = select_output_device(devices, current_device="External Headphones")

    # Default should be the current device
    assert result == "External Headphones"


def test_select_output_device_empty_list():
    """Test with no available devices"""
    result = select_output_device([])

    assert result is None


def test_select_output_device_only_blackhole():
    """Test with only BlackHole available"""
    devices = ["BlackHole 2ch"]

    result = select_output_device(devices)

    assert result is None


def test_check_prerequisites_all_installed():
    """Test prerequisite check when everything is installed"""
    from scripts.cli import check_prerequisites

    mock_dm = MagicMock()
    mock_dm.check_switchaudio_installed.return_value = True
    mock_dm.get_blackhole_device_id.return_value = 2

    with patch("scripts.cli.AudioDeviceManager", return_value=mock_dm):
        result = check_prerequisites()

    assert result["switchaudio_installed"] is True
    assert result["blackhole_installed"] is True


def test_check_prerequisites_no_blackhole():
    """Test prerequisite check when BlackHole is missing"""
    from scripts.cli import check_prerequisites

    mock_dm = MagicMock()
    mock_dm.check_switchaudio_installed.return_value = True
    mock_dm.get_blackhole_device_id.return_value = None

    with patch("scripts.cli.AudioDeviceManager", return_value=mock_dm):
        result = check_prerequisites()

    assert result["blackhole_installed"] is False


class TestValidateLanguage:
    """Test CLI language code validation"""

    def test_valid_language_passes(self):
        """Supported language codes should pass validation"""
        # Should not raise
        validate_language("en", "source")
        validate_language("zh", "target")
        validate_language("ja", "source")

    def test_unsupported_language_exits(self, capsys):
        """Unsupported language code should print error and exit"""
        with pytest.raises(SystemExit) as exc_info:
            validate_language("ko", "source")
        assert exc_info.value.code == 1
        captured = capsys.readouterr()
        assert "ko" in captured.err
        assert "en" in captured.err  # should list supported languages

    def test_error_message_shows_all_supported(self, capsys):
        """Error message should list all supported language codes"""
        with pytest.raises(SystemExit):
            validate_language("xx", "target")
        captured = capsys.readouterr()
        # All supported codes should appear in the error
        for code in ("en", "zh", "ja", "de", "fr", "es", "pt", "id"):
            assert code in captured.err


class TestCheckBrewAndTools:
    """Test check_brew_and_tools() function"""

    def test_brew_not_installed_exits(self):
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = False
        with patch("scripts.cli.AudioDeviceManager", return_value=mock_dm):
            with pytest.raises(SystemExit):
                check_brew_and_tools()

    def test_blackhole_missing_user_says_yes_installs_success(self):
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.side_effect = [None, 2]
        mock_dm.check_switchaudio_installed.return_value = True
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="y"),
            patch("subprocess.run", return_value=MagicMock(returncode=0)),
        ):
            result = check_brew_and_tools()
            assert result["blackhole_installed"] is True

    def test_blackhole_missing_user_declines_exits(self):
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.return_value = None
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="n"),
        ):
            with pytest.raises(SystemExit):
                check_brew_and_tools()

    def test_switchaudio_missing_user_says_yes_installs(self):
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.return_value = 2
        mock_dm.check_switchaudio_installed.side_effect = [False, True]
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="y"),
            patch("subprocess.run", return_value=MagicMock(returncode=0)),
        ):
            result = check_brew_and_tools()
            assert result["switchaudio_installed"] is True

    def test_switchaudio_missing_user_declines_exits(self):
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.return_value = 2
        mock_dm.check_switchaudio_installed.return_value = False
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="n"),
        ):
            with pytest.raises(SystemExit):
                check_brew_and_tools()

    def test_simulate_fresh_tools_already_installed_skips_brew_install(self):
        """simulate_fresh=True with tools already installed: prompts but skips brew install."""
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.return_value = 2  # already installed
        mock_dm.check_switchaudio_installed.return_value = True  # already installed
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="y"),
            patch("subprocess.run") as mock_run,
        ):
            result = check_brew_and_tools(simulate_fresh=True)
            mock_run.assert_not_called()  # tools already present — no brew install
            assert result["blackhole_installed"] is True
            assert result["switchaudio_installed"] is True

    def test_simulate_fresh_tools_missing_runs_brew_install(self):
        """simulate_fresh=True with tools genuinely missing: actually runs brew install."""
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.side_effect = [None, 2]  # missing → installed
        mock_dm.check_switchaudio_installed.side_effect = [False, True]
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="y"),
            patch("subprocess.run", return_value=MagicMock(returncode=0)) as mock_run,
        ):
            result = check_brew_and_tools(simulate_fresh=True)
            assert mock_run.call_count == 2  # brew install blackhole + switchaudio
            assert result["blackhole_installed"] is True
            assert result["switchaudio_installed"] is True

    def test_simulate_fresh_user_declines_exits(self):
        """simulate_fresh=True but user declines → still exits."""
        mock_dm = MagicMock()
        mock_dm.check_brew_installed.return_value = True
        mock_dm.get_blackhole_device_id.return_value = 2  # installed
        mock_dm.check_switchaudio_installed.return_value = True
        with (
            patch("scripts.cli.AudioDeviceManager", return_value=mock_dm),
            patch("builtins.input", return_value="n"),
        ):
            with pytest.raises(SystemExit):
                check_brew_and_tools(simulate_fresh=True)
