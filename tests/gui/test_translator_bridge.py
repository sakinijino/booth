"""Tests for gui/translator_bridge.py - TranslatorBridge"""

import asyncio
from unittest.mock import AsyncMock, MagicMock, patch

from gui.state import AppConfig
from gui.translator_bridge import TranslatorBridge
from src.audio_device_manager import AudioDeviceError
from src.translator import TranslatorError

# ---------------------------------------------------------------------------
# Initial state
# ---------------------------------------------------------------------------


def test_bridge_initial_not_running(qapp):
    bridge = TranslatorBridge()
    assert bridge.is_running is False


# ---------------------------------------------------------------------------
# check_blackhole_installed
# ---------------------------------------------------------------------------


def test_check_blackhole_installed_true(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.blackhole_device_id = 1

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_blackhole_installed()

    assert result is True


def test_check_blackhole_not_installed(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.detect_devices.side_effect = AudioDeviceError("not found")

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_blackhole_installed()

    assert result is False


def test_check_blackhole_none_device_id(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.blackhole_device_id = None

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_blackhole_installed()

    assert result is False


# ---------------------------------------------------------------------------
# start_translation
# ---------------------------------------------------------------------------


def _make_mock_translator():
    mock = AsyncMock()
    mock.is_running = False
    mock._run_translation_loop = AsyncMock(return_value=None)
    mock._play_audio_queue = AsyncMock(return_value=None)
    mock._current_sentence_audio = []
    mock._audio_queue = AsyncMock()
    return mock


async def _cleanup(bridge):
    await asyncio.sleep(0)
    for task in bridge._tasks:
        if not task.done():
            task.cancel()
            try:
                await task
            except (asyncio.CancelledError, Exception):
                pass


async def test_start_translation_passes_config_to_translator(qapp):
    """AppConfig is passed directly to Translator — no adapter layer."""
    bridge = TranslatorBridge()
    mock_config = MagicMock(spec=AppConfig)
    mock_translator = _make_mock_translator()

    with patch("gui.translator_bridge.Translator", return_value=mock_translator) as MockTranslator:
        await bridge.start_translation(mock_config)

    MockTranslator.assert_called_once_with(mock_config)
    await _cleanup(bridge)


async def test_start_translation_success(qapp):
    bridge = TranslatorBridge()
    mock_config = MagicMock(spec=AppConfig)
    mock_translator = _make_mock_translator()

    started_received = []
    bridge.started.connect(lambda: started_received.append(True))

    with patch("gui.translator_bridge.Translator", return_value=mock_translator):
        await bridge.start_translation(mock_config)

    assert bridge.is_running is True
    assert started_received == [True]
    await _cleanup(bridge)


async def test_start_translation_error(qapp):
    bridge = TranslatorBridge()
    mock_config = MagicMock(spec=AppConfig)

    mock_translator = AsyncMock()
    mock_translator.start.side_effect = TranslatorError("connection failed")

    error_received = []
    bridge.error_occurred.connect(lambda t, d: error_received.append((t, d)))

    with patch("gui.translator_bridge.Translator", return_value=mock_translator):
        await bridge.start_translation(mock_config)

    assert bridge.is_running is False
    assert len(error_received) == 1
    assert "无法启动翻译" in error_received[0][0]


# ---------------------------------------------------------------------------
# stop_translation
# ---------------------------------------------------------------------------


async def test_stop_translation_noop_when_not_running(qapp):
    bridge = TranslatorBridge()

    stopped_received = []
    bridge.stopped.connect(lambda: stopped_received.append(True))

    await bridge.stop_translation()

    assert bridge.is_running is False
    assert stopped_received == []


async def test_stop_translation_cancels_tasks(qapp):
    bridge = TranslatorBridge()

    async def blocking():
        await asyncio.sleep(100)

    task1 = asyncio.create_task(blocking())
    task2 = asyncio.create_task(blocking())
    bridge._tasks = [task1, task2]
    bridge._is_running = True
    bridge._translator = AsyncMock()

    stopped_received = []
    bridge.stopped.connect(lambda: stopped_received.append(True))

    await bridge.stop_translation()

    assert bridge.is_running is False
    assert task1.cancelled()
    assert task2.cancelled()
    assert stopped_received == [True]


# ---------------------------------------------------------------------------
# test_connection
# ---------------------------------------------------------------------------


# ---------------------------------------------------------------------------
# check_switchaudio_installed
# ---------------------------------------------------------------------------


def test_check_switchaudio_installed_true(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.check_switchaudio_installed.return_value = True

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_switchaudio_installed()

    assert result is True


def test_check_switchaudio_installed_false(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.check_switchaudio_installed.return_value = False

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_switchaudio_installed()

    assert result is False


# ---------------------------------------------------------------------------
# check_brew_installed
# ---------------------------------------------------------------------------


def test_check_brew_installed_true(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.check_brew_installed.return_value = True

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_brew_installed()

    assert result is True


def test_check_brew_installed_false(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.check_brew_installed.return_value = False

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.check_brew_installed()

    assert result is False


# ---------------------------------------------------------------------------
# list_output_devices
# ---------------------------------------------------------------------------


def test_list_output_devices(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.list_output_devices.return_value = [
        "MacBook Pro Speakers",
        "External Headphones",
    ]

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.list_output_devices()

    assert result == ["MacBook Pro Speakers", "External Headphones"]


# ---------------------------------------------------------------------------
# get_current_system_output
# ---------------------------------------------------------------------------


def test_get_current_system_output(qapp):
    bridge = TranslatorBridge()

    mock_mgr = MagicMock()
    mock_mgr.get_current_system_output.return_value = "MacBook Pro Speakers"

    with patch("gui.translator_bridge.AudioDeviceManager", return_value=mock_mgr):
        result = bridge.get_current_system_output()

    assert result == "MacBook Pro Speakers"


# ---------------------------------------------------------------------------
# test_connection
# ---------------------------------------------------------------------------


async def test_test_connection_success(qapp):
    bridge = TranslatorBridge()
    mock_config = MagicMock(spec=AppConfig)
    mock_client = AsyncMock()

    with patch("src.volcano_client.VolcanoClient", return_value=mock_client):
        success, msg = await bridge.test_connection(mock_config)

    assert success is True
    assert msg == "连接成功！"
    mock_client.connect.assert_called_once()
    mock_client.start_session.assert_called_once()
    mock_client.end_session.assert_called_once()
    mock_client.disconnect.assert_called_once()


async def test_test_connection_failure(qapp):
    bridge = TranslatorBridge()
    mock_config = MagicMock(spec=AppConfig)

    mock_client = AsyncMock()
    mock_client.connect.side_effect = Exception("conn refused")

    with patch("src.volcano_client.VolcanoClient", return_value=mock_client):
        success, msg = await bridge.test_connection(mock_config)

    assert success is False
    assert "连接失败" in msg
    assert "conn refused" in msg
