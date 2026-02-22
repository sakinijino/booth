"""Main GUI application - orchestrates all components"""

import asyncio
import logging

from PySide6.QtWidgets import QApplication

from gui.floating_panel import FloatingPanel
from gui.onboarding import OnboardingWindow
from gui.popover import PopoverWindow
from gui.settings_window import SettingsWindow
from gui.state import AppState, StateManager
from gui.styles import APP_STYLE
from gui.translator_bridge import TranslatorBridge

logger = logging.getLogger(__name__)


class BoothApp:
    """Main application controller"""

    def __init__(self):
        self.state_manager = StateManager()
        self.bridge = TranslatorBridge()
        self.popover: PopoverWindow | None = None
        self.floating_panel: FloatingPanel | None = None
        self.settings_window: SettingsWindow | None = None
        self.onboarding: OnboardingWindow | None = None

    def setup(self, app: QApplication):
        """Initialize all GUI components"""
        app.setStyleSheet(APP_STYLE)

        # Keep app alive after all windows are closed (Dock icon stays)
        app.setQuitOnLastWindowClosed(False)

        # Create components
        self.popover = PopoverWindow(self.state_manager)
        self.floating_panel = FloatingPanel(self.state_manager)

        # Connect popover signals
        self.popover.start_requested.connect(self._start_translation)
        self.popover.stop_requested.connect(self._stop_translation)
        self.popover.open_settings.connect(self._show_settings)
        self.popover.open_floating_panel.connect(self._show_floating_panel)
        self.popover.volume_changed.connect(self._on_volume_changed)

        # Connect bridge signals
        self.bridge.translation_received.connect(self.state_manager.add_translation)
        self.bridge.started.connect(self._on_translation_started)
        self.bridge.stopped.connect(self._on_translation_stopped)
        self.bridge.error_occurred.connect(self._on_error)
        self.bridge.elapsed_tick.connect(self._on_elapsed_tick)

        # Check for crash recovery
        if self.state_manager.check_crash_recovery():
            logger.info("Recovered from previous crash - audio devices should be restored")

        # Show onboarding for first-time users; otherwise show main window.
        if self.state_manager.state == AppState.UNCONFIGURED:
            self._show_onboarding()
        else:
            self.popover.show()

    def show_main_window(self):
        """Bring the main window to front (called on Dock icon click)."""
        if self.onboarding and self.onboarding.isVisible():
            self.onboarding.raise_()
            self.onboarding.activateWindow()
            return
        self.popover.show()
        self.popover.raise_()
        self.popover.activateWindow()

    def _show_settings(self):
        if self.settings_window is None:
            self.settings_window = SettingsWindow(self.state_manager)
        self.settings_window.show()
        self.settings_window.raise_()
        self.settings_window.activateWindow()

    def _show_floating_panel(self):
        self.floating_panel.show()
        self.floating_panel.raise_()
        self.floating_panel.activateWindow()

    def _show_onboarding(self):
        self.onboarding = OnboardingWindow(self.state_manager)
        self.onboarding.completed.connect(self._on_onboarding_completed)
        self.onboarding.show()
        self.onboarding._center_on_screen()

    def _on_onboarding_completed(self):
        self.state_manager.set_state(AppState.IDLE)
        self.onboarding.hide()
        self.onboarding = None
        self.popover.show()
        logger.info("Onboarding completed")

    def _start_translation(self):
        config = self.state_manager.config
        if not config.is_valid():
            self.state_manager.error_occurred.emit("API 未配置", "请先在设置中填写 API 凭据")
            self.state_manager.set_state(AppState.ERROR)
            return

        self.state_manager.set_state(AppState.CONNECTING)
        asyncio.ensure_future(self._do_start(config))

    async def _do_start(self, config):
        await self.bridge.start_translation(config)
        # Save running state with original device for crash recovery
        original_device = None
        if (
            self.bridge.is_running
            and self.bridge._translator
            and self.bridge._translator.device_manager
        ):
            original_device = self.bridge._translator.device_manager.original_output_device
        self.state_manager.save_running_state(True, original_output_device=original_device)

    def _stop_translation(self):
        asyncio.ensure_future(self._do_stop())

    async def _do_stop(self):
        await self.bridge.stop_translation()
        self.state_manager.save_running_state(False)
        self.state_manager.set_state(AppState.IDLE)

    def _on_translation_started(self):
        self.state_manager.set_state(AppState.TRANSLATING)
        logger.info("Translation started")

    def _on_translation_stopped(self):
        self.state_manager.save_running_state(False)
        self.state_manager.set_state(AppState.IDLE)
        logger.info("Translation stopped")

    def _on_error(self, title: str, detail: str):
        self.state_manager.error_occurred.emit(title, detail)
        self.state_manager.set_state(AppState.ERROR)
        self.state_manager.save_running_state(False)

    def _on_volume_changed(self, volume: float):
        if self.bridge._translator and self.bridge._translator.player:
            self.bridge._translator.player.set_volume(volume)

    def _on_elapsed_tick(self, seconds: int):
        self.state_manager.elapsed_time_updated.emit(seconds)
        if self.popover is not None:
            self.popover.update_elapsed(seconds)
        if self.floating_panel is not None and self.floating_panel.isVisible():
            self.floating_panel.update_elapsed(seconds)

    def _quit(self):
        """Graceful shutdown"""
        if self.bridge.is_running:
            asyncio.ensure_future(self._quit_async())
        else:
            self._do_quit()

    async def _quit_async(self):
        await self.bridge.stop_translation()
        self.state_manager.save_running_state(False)
        self._do_quit()

    def _do_quit(self):
        self.state_manager.config.save()
        QApplication.instance().quit()
