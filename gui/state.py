"""Application state management"""

import enum
import json
import logging
from dataclasses import dataclass

from PySide6.QtCore import QObject, Signal

from src.audio_device_manager import AudioDeviceManager
from src.config import _TRANSIENT_FIELDS, CONFIG_PATH, Config

logger = logging.getLogger(__name__)

STATE_FILE = CONFIG_PATH.parent / "state.json"


class AppState(enum.Enum):
    UNCONFIGURED = "unconfigured"
    IDLE = "idle"
    CONNECTING = "connecting"
    TRANSLATING = "translating"
    WARNING = "warning"
    ERROR = "error"


@dataclass
class TranslationEntry:
    source_text: str = ""
    translated_text: str = ""
    timestamp: float = 0.0


@dataclass
class AppConfig(Config):
    """Extends Config with GUI-only preferences.

    API credentials (app_key, access_key, resource_id, source_language,
    target_language, mode, ws_url) are inherited from Config.

    Persisted to ~/.booth/config.json via save() / load().
    """

    show_source_text: bool = True
    auto_scroll: bool = True
    onboarding_completed: bool = False

    def save(self) -> None:
        CONFIG_PATH.parent.mkdir(parents=True, exist_ok=True)
        data = {
            f: getattr(self, f) for f in self.__dataclass_fields__ if f not in _TRANSIENT_FIELDS
        }
        with open(CONFIG_PATH, "w") as f:
            json.dump(data, f, indent=2)
        logger.info(f"Config saved to {CONFIG_PATH}")

    @classmethod
    def load(cls) -> "AppConfig":  # type: ignore[override]
        if not CONFIG_PATH.exists():
            return cls()
        try:
            with open(CONFIG_PATH) as f:
                data = json.load(f)
            return cls(
                **{
                    k: v
                    for k, v in data.items()
                    if k in cls.__dataclass_fields__ and k not in _TRANSIENT_FIELDS
                }
            )
        except Exception as e:
            logger.warning(f"Failed to load config: {e}")
            return cls()


class StateManager(QObject):
    """Central state manager with Qt signals for GUI updates"""

    state_changed = Signal(AppState)
    translation_text = Signal(str, str)  # source_text, translated_text
    error_occurred = Signal(str, str)  # error_title, error_detail
    connection_warning = Signal(str)
    warning_cleared = Signal()
    elapsed_time_updated = Signal(int)  # seconds

    def __init__(self):
        super().__init__()
        self.config = AppConfig.load()
        configured = self.config.onboarding_completed
        self._state = AppState.IDLE if configured else AppState.UNCONFIGURED
        self._translation_history: list[TranslationEntry] = []

    @property
    def state(self) -> AppState:
        return self._state

    def set_state(self, new_state: AppState) -> None:
        if new_state != self._state:
            old = self._state
            self._state = new_state
            logger.info(f"State: {old.value} -> {new_state.value}")
            self.state_changed.emit(new_state)

    def add_translation(self, source: str, translated: str) -> None:
        import time

        self._translation_history.append(TranslationEntry(source, translated, time.time()))
        self.translation_text.emit(source, translated)

    def clear_history(self) -> None:
        self._translation_history = []

    def check_crash_recovery(self) -> bool:
        """Return True if the app crashed mid-translation last run.

        If the previous session stored an original_output_device, attempt
        to restore it via SwitchAudioSource.
        """
        if STATE_FILE.exists():
            try:
                with open(STATE_FILE) as f:
                    data = json.load(f)
                if data.get("was_translating", False):
                    logger.info("Detected previous crash during translation")

                    # Restore original audio output if saved
                    original_device = data.get("original_output_device")
                    if original_device:
                        try:
                            dm = AudioDeviceManager()
                            if dm.set_system_output(original_device):
                                logger.info(f"Restored audio output to: {original_device}")
                            else:
                                logger.warning(
                                    f"Could not restore audio output to: {original_device}"
                                )
                        except Exception as e:
                            logger.warning(f"Error restoring audio output: {e}")

                    STATE_FILE.unlink()
                    return True
            except Exception:
                pass
            STATE_FILE.unlink(missing_ok=True)
        return False

    def save_running_state(
        self,
        is_translating: bool,
        original_output_device: str | None = None,
    ) -> None:
        """Persist running state for crash recovery.

        Args:
            is_translating: Whether translation is currently active
            original_output_device: The system output device before switching
                to BlackHole, so it can be restored on crash recovery
        """
        CONFIG_PATH.parent.mkdir(parents=True, exist_ok=True)
        data: dict = {"was_translating": is_translating}
        if original_output_device:
            data["original_output_device"] = original_output_device
        with open(STATE_FILE, "w") as f:
            json.dump(data, f)
