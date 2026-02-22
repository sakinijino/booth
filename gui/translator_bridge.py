"""Bridge between GUI and src/ Translator - runs async translation in qasync loop"""

import asyncio
import logging
from typing import TYPE_CHECKING, Optional

if TYPE_CHECKING:
    from gui.state import AppConfig

from PySide6.QtCore import QObject, QTimer, Signal

from src.audio_device_manager import AudioDeviceError, AudioDeviceManager
from src.python_protogen.common.events_pb2 import Type  # type: ignore[attr-defined]
from src.translator import Translator, TranslatorError

logger = logging.getLogger(__name__)


class TranslatorBridge(QObject):
    """Bridges the async Translator with the Qt GUI via signals"""

    # Signals for GUI updates
    translation_received = Signal(str, str)  # source_text, translated_text
    status_changed = Signal(str)  # status message
    error_occurred = Signal(str, str)  # title, detail
    started = Signal()
    stopped = Signal()
    elapsed_tick = Signal(int)  # seconds elapsed

    def __init__(self):
        super().__init__()
        self._translator: Optional[Translator] = None
        self._tasks: list[asyncio.Task] = []
        self._is_running = False
        self._elapsed_seconds = 0
        self._elapsed_timer = QTimer()
        self._elapsed_timer.setInterval(1000)
        self._elapsed_timer.timeout.connect(self._on_tick)

    @property
    def is_running(self) -> bool:
        return self._is_running

    def _on_tick(self):
        self._elapsed_seconds += 1
        self.elapsed_tick.emit(self._elapsed_seconds)

    async def start_translation(self, config: "AppConfig") -> None:
        """Start translation pipeline"""
        try:
            self.status_changed.emit("正在连接...")

            self._translator = Translator(config)
            await self._translator.start()

            self._is_running = True
            self._elapsed_seconds = 0
            self._elapsed_timer.start()

            # Create the 3 concurrent tasks (same as main.py)
            capture_task = asyncio.create_task(self._translator._run_translation_loop())
            receive_task = asyncio.create_task(self._run_receive_with_signals())
            play_task = asyncio.create_task(self._translator._play_audio_queue())
            self._tasks = [capture_task, receive_task, play_task]

            self.started.emit()
            self.status_changed.emit("翻译中")

            # Monitor tasks for errors
            asyncio.create_task(self._monitor_tasks())

        except (TranslatorError, AudioDeviceError) as e:
            self._is_running = False
            self.error_occurred.emit("无法启动翻译", str(e))
        except Exception as e:
            self._is_running = False
            logger.error(f"Unexpected error starting translation: {e}", exc_info=True)
            self.error_occurred.emit("启动失败", str(e))

    async def _run_receive_with_signals(self) -> None:
        """Custom receive loop that emits Qt signals for text updates"""
        translator = self._translator
        if translator is None:
            return
        try:
            assert translator.client is not None
            while translator.is_running:
                response = await translator.client._receive_response()

                logger.debug(
                    f"Received: event={response.event}, "
                    f"data={len(response.data) if response.data else 0}"
                )

                # Handle TTS audio accumulation (same as Translator._receive_responses)
                if response.event == Type.TTSSentenceStart:
                    translator._current_sentence_audio = []
                elif (
                    response.event == Type.TTSResponse and response.data and len(response.data) > 0
                ):
                    translator._current_sentence_audio.append(response.data)
                elif response.event == Type.TTSSentenceEnd:
                    if translator._current_sentence_audio:
                        complete_audio = b"".join(translator._current_sentence_audio)
                        await translator._audio_queue.put(complete_audio)
                        translator._current_sentence_audio = []

                # Emit text signals for GUI
                if response.text:
                    if response.event == Type.SourceSubtitleEnd:
                        # Store source text, will pair with translation
                        self._last_source_text = response.text
                    elif response.event == Type.TranslationSubtitleEnd:
                        source = getattr(self, "_last_source_text", "")
                        self.translation_received.emit(source, response.text)
                        self._last_source_text = ""

        except asyncio.CancelledError:
            logger.debug("Receive task cancelled")
        except Exception as e:
            logger.error(f"Error in receive loop: {e}")
            if self._is_running:
                self.error_occurred.emit("翻译连接中断", str(e))

    async def _monitor_tasks(self) -> None:
        """Monitor running tasks for unexpected completion"""
        try:
            if not self._tasks:
                return
            done, pending = await asyncio.wait(self._tasks, return_when=asyncio.FIRST_EXCEPTION)
            for task in done:
                if task.exception() and self._is_running:
                    exc = task.exception()
                    logger.error(f"Task failed: {exc}")
                    self.error_occurred.emit("翻译出错", str(exc))
                    await self.stop_translation()
                    break
        except asyncio.CancelledError:
            pass

    async def stop_translation(self) -> None:
        """Stop translation pipeline"""
        if not self._is_running:
            return

        self._is_running = False
        self._elapsed_timer.stop()
        self.status_changed.emit("正在停止...")

        # Cancel all tasks
        for task in self._tasks:
            if not task.done():
                task.cancel()
                try:
                    await task
                except (asyncio.CancelledError, Exception):
                    pass
        self._tasks.clear()

        # Stop translator
        if self._translator:
            try:
                await self._translator.stop()
            except Exception as e:
                logger.warning(f"Error stopping translator: {e}")
            self._translator = None

        self.stopped.emit()
        self.status_changed.emit("已停止")

    def check_blackhole_installed(self) -> bool:
        """Check if BlackHole audio device is available"""
        try:
            mgr = AudioDeviceManager()
            mgr.detect_devices()
            return mgr.blackhole_device_id is not None
        except AudioDeviceError:
            return False

    def check_switchaudio_installed(self) -> bool:
        """Check if SwitchAudioSource CLI tool is available"""
        mgr = AudioDeviceManager()
        return mgr.check_switchaudio_installed()

    def check_brew_installed(self) -> bool:
        """Check if Homebrew is installed"""
        mgr = AudioDeviceManager()
        return mgr.check_brew_installed()

    def list_output_devices(self) -> list[str]:
        """List available output devices (via SwitchAudioSource)"""
        mgr = AudioDeviceManager()
        return mgr.list_output_devices()

    def get_current_system_output(self) -> str | None:
        """Get current macOS system audio output device name"""
        mgr = AudioDeviceManager()
        return mgr.get_current_system_output()

    async def test_connection(self, config: "AppConfig") -> tuple[bool, str]:
        """Test API connection with given config"""
        try:
            from src.volcano_client import VolcanoClient

            client = VolcanoClient(config)
            await client.connect()
            await client.start_session()
            await client.end_session()
            await client.disconnect()
            return True, "连接成功！"
        except Exception as e:
            return False, f"连接失败: {e}"
