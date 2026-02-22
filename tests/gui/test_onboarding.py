"""Tests for gui/onboarding.py OnboardingWindow"""

from unittest.mock import MagicMock, patch

import pytest

from gui.onboarding import OnboardingWindow


@pytest.fixture
def onboarding(qapp):
    mock_state = MagicMock()
    mock_state.config.app_key = ""
    mock_state.config.access_key = ""
    mock_state.config.resource_id = ""
    window = OnboardingWindow(mock_state)
    return window


class TestAudioToolsPage:
    def test_has_three_detection_frames(self, onboarding):
        """Three detection frames must exist as attributes."""
        assert hasattr(onboarding, "_brew_status_frame")
        assert hasattr(onboarding, "_bh_status_frame")
        assert hasattr(onboarding, "_sa_status_frame")

    def test_detect_audio_tools_calls_all_three(self, onboarding):
        """_detect_audio_tools() must delegate to three sub-methods."""
        with (
            patch.object(onboarding, "_detect_brew") as m1,
            patch.object(onboarding, "_detect_blackhole_device") as m2,
            patch.object(onboarding, "_detect_switchaudio") as m3,
        ):
            onboarding._detect_audio_tools()
            m1.assert_called_once()
            m2.assert_called_once()
            m3.assert_called_once()

    def test_brew_not_installed_shows_error_state(self, onboarding):
        """Missing Homebrew must show an error indicator."""
        mock_bridge = MagicMock()
        mock_bridge.check_brew_installed.return_value = False
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_brew()
        label_text = onboarding._brew_status_label.text()
        assert "未检测到" in label_text or "❌" in label_text

    def test_brew_installed_hides_install_button(self, onboarding):
        """Installed Homebrew must hide the install button."""
        mock_bridge = MagicMock()
        mock_bridge.check_brew_installed.return_value = True
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_brew()
        assert onboarding._install_brew_btn.isHidden()

    def test_switchaudio_missing_shows_red_required_style(self, onboarding):
        """Missing SwitchAudioSource must show red (required), not orange."""
        mock_bridge = MagicMock()
        mock_bridge.check_switchaudio_installed.return_value = False
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_switchaudio()
        style = onboarding._sa_status_frame.styleSheet()
        assert "#FF3B30" in style
        assert "#FF9500" not in style


class TestFrameStyleScoping:
    """QFrame stylesheets must not cascade into child QLabel widgets."""

    def test_brew_frame_child_labels_have_no_border(self, onboarding):
        """After detect_brew (error state), child labels must have no own border style."""
        mock_bridge = MagicMock()
        mock_bridge.check_brew_installed.return_value = False
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_brew()
        # The frame's own stylesheet must use a scoped selector (not plain "QFrame { … }")
        frame_css = onboarding._brew_status_frame.styleSheet()
        assert "QFrame {" not in frame_css, (
            "Plain 'QFrame { }' selector cascades into child widgets; use 'QFrame#name { }'"
        )

    def test_bh_frame_style_uses_scoped_selector(self, onboarding):
        mock_bridge = MagicMock()
        mock_bridge.check_blackhole_installed.return_value = False
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_blackhole_device()
        assert "QFrame {" not in onboarding._bh_status_frame.styleSheet()

    def test_sa_frame_style_uses_scoped_selector(self, onboarding):
        mock_bridge = MagicMock()
        mock_bridge.check_switchaudio_installed.return_value = False
        with patch("gui.onboarding.TranslatorBridge", return_value=mock_bridge):
            onboarding._detect_switchaudio()
        assert "QFrame {" not in onboarding._sa_status_frame.styleSheet()


class TestApiPageLayout:
    """API page must not contain the 4-step instructions (they overflow the fixed window)."""

    def test_api_page_has_no_step_instructions(self, onboarding):
        # Walk child labels on the API page widget (index 2 in the stack)
        api_page = onboarding._stack.widget(2)
        labels = api_page.findChildren(__import__("PySide6.QtWidgets", fromlist=["QLabel"]).QLabel)
        for lbl in labels:
            assert "注册火山引擎" not in lbl.text(), (
                "4-step instructions overflow the onboarding window;"
                " remove from onboarding, keep in settings"
            )


class TestSimulateFresh:
    """BOOTH_SIMULATE_FRESH: detect methods must show 'not installed' regardless of real state."""

    def test_detect_brew_shows_not_installed(self, onboarding):
        with patch.dict("os.environ", {"BOOTH_SIMULATE_FRESH": "1"}):
            onboarding._detect_brew()
        assert not onboarding._install_brew_btn.isHidden()
        label = onboarding._brew_status_label.text()
        assert "❌" in label or "未检测到" in label

    def test_detect_blackhole_shows_not_installed(self, onboarding):
        with patch.dict("os.environ", {"BOOTH_SIMULATE_FRESH": "1"}):
            onboarding._detect_blackhole_device()
        assert not onboarding._install_btn.isHidden()

    def test_detect_switchaudio_shows_not_installed(self, onboarding):
        with patch.dict("os.environ", {"BOOTH_SIMULATE_FRESH": "1"}):
            onboarding._detect_switchaudio()
        assert not onboarding._install_sa_btn.isHidden()
