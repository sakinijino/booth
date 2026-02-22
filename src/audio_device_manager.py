"""Audio device management for automatic routing and restoration"""

import logging
import subprocess
from typing import Dict, List, Optional

import sounddevice as sd

logger = logging.getLogger(__name__)


class AudioDeviceError(Exception):
    """Raised when there's an error with audio device management"""

    pass


class AudioDeviceManager:
    """Manages audio device routing for feedback-free translation.

    Uses SwitchAudioSource (brew install switchaudio-osx) to automatically
    switch macOS system output to BlackHole on translation start and restore
    the original device on stop.
    """

    def __init__(self):
        """Initialize audio device manager"""
        self.original_output_device: Optional[str] = None
        self.original_input_device: Optional[str] = None
        self.blackhole_device_id: Optional[int] = None
        self.blackhole_device_name: Optional[str] = None
        self.default_output_device_id: Optional[int] = None

    # --- SwitchAudioSource integration ---

    def check_brew_installed(self) -> bool:
        """Check if Homebrew is installed."""
        try:
            result = subprocess.run(
                ["brew", "--version"],
                capture_output=True,
                timeout=5,
            )
            return result.returncode == 0
        except (FileNotFoundError, subprocess.TimeoutExpired):
            return False

    def check_switchaudio_installed(self) -> bool:
        """Check if SwitchAudioSource CLI tool is installed.

        Returns:
            True if installed, False otherwise
        """
        try:
            subprocess.run(
                ["SwitchAudioSource", "-h"],
                capture_output=True,
                timeout=5,
            )
            return True
        except (FileNotFoundError, subprocess.TimeoutExpired):
            return False

    def list_output_devices(self) -> List[str]:
        """List all available output devices via SwitchAudioSource.

        Returns:
            List of device names, empty list if SwitchAudioSource not available
        """
        try:
            result = subprocess.run(
                ["SwitchAudioSource", "-a", "-t", "output"],
                capture_output=True,
                text=True,
                timeout=5,
            )
            if result.returncode != 0:
                return []
            return [line.strip() for line in result.stdout.splitlines() if line.strip()]
        except (FileNotFoundError, subprocess.TimeoutExpired, Exception) as e:
            logger.warning(f"Failed to list output devices: {e}")
            return []

    def get_current_system_output(self) -> Optional[str]:
        """Get current macOS system audio output device name.

        Returns:
            Device name string, or None if detection fails
        """
        try:
            result = subprocess.run(
                ["SwitchAudioSource", "-c"],
                capture_output=True,
                text=True,
                timeout=5,
            )
            if result.returncode == 0 and result.stdout.strip():
                return result.stdout.strip()
            return None
        except (FileNotFoundError, subprocess.TimeoutExpired, Exception) as e:
            logger.warning(f"Failed to detect system output: {e}")
            return None

    def set_system_output(self, device_name: str) -> bool:
        """Set macOS system audio output device via SwitchAudioSource.

        Args:
            device_name: Name of the device to set as system output

        Returns:
            True if successful, False otherwise
        """
        try:
            result = subprocess.run(
                ["SwitchAudioSource", "-s", device_name],
                capture_output=True,
                text=True,
                timeout=5,
            )
            if result.returncode == 0:
                logger.info(f"System output switched to: {device_name}")
                return True
            else:
                logger.warning(
                    f"Failed to switch system output to '{device_name}': "
                    f"{result.stderr.strip() if result.stderr else 'unknown error'}"
                )
                return False
        except FileNotFoundError:
            logger.warning(
                "SwitchAudioSource not installed. Install with: brew install switchaudio-osx"
            )
            return False
        except Exception as e:
            logger.error(f"Failed to set system output: {e}")
            return False

    # --- Device detection (sounddevice) ---

    def detect_devices(self) -> Dict[str, any]:  # type: ignore[valid-type]
        """Detect available audio devices.

        Returns:
            Dictionary with device information

        Raises:
            AudioDeviceError: If device detection fails
        """
        try:
            devices = sd.query_devices()
            logger.debug(f"Detected {len(devices)} audio devices")

            # Find BlackHole device
            blackhole_id = None
            blackhole_name = None
            for idx, device in enumerate(devices):
                if "BlackHole" in device["name"] and device["max_input_channels"] > 0:
                    blackhole_id = idx
                    blackhole_name = device["name"]
                    logger.info(f"Found BlackHole device: {device['name']} (id={idx})")
                    break

            if blackhole_id is None:
                raise AudioDeviceError(
                    "BlackHole device not found. "
                    "Please install BlackHole 2ch: brew install blackhole-2ch"
                )

            self.blackhole_device_id = blackhole_id
            self.blackhole_device_name = blackhole_name

            # Get default output device (Built-in Output or similar)
            default_output = sd.query_devices(kind="output")
            self.default_output_device_id = default_output["index"]
            logger.info(
                f"Default output device: {default_output['name']} (id={default_output['index']})"
            )

            return {
                "blackhole_id": blackhole_id,
                "default_output_id": self.default_output_device_id,
                "devices": devices,
            }

        except AudioDeviceError:
            raise
        except Exception as e:
            logger.error(f"Failed to detect audio devices: {e}")
            raise AudioDeviceError(f"Device detection failed: {e}")

    def get_output_device_id_by_name(self, device_name: str) -> Optional[int]:
        """Resolve an output device name to its sounddevice ID.

        Args:
            device_name: Name of the output device

        Returns:
            Device ID or None if not found
        """
        try:
            devices = sd.query_devices()
            for idx, device in enumerate(devices):
                if device["name"] == device_name and device["max_output_channels"] > 0:
                    return idx
            return None
        except Exception as e:
            logger.error(f"Error resolving device name '{device_name}': {e}")
            return None

    # --- Routing setup / teardown ---

    def save_current_configuration(self) -> None:
        """Save current audio device configuration for restoration"""
        try:
            self.original_output_device = self.get_current_system_output()
            logger.info(f"Saved current audio configuration: {self.original_output_device}")
        except Exception as e:
            logger.warning(f"Failed to save audio configuration: {e}")

    def setup_translation_routing(self) -> None:
        """Configure audio routing for translation.

        Detects devices, saves current output, and auto-switches system
        output to BlackHole via SwitchAudioSource (falls back to manual
        instructions if not available).

        Raises:
            AudioDeviceError: If device detection fails
        """
        try:
            # Detect devices
            self.detect_devices()

            # Save current configuration
            self.save_current_configuration()

            # Auto-switch system output to BlackHole
            if self.blackhole_device_name:
                switched = self.set_system_output(self.blackhole_device_name)
                if switched:
                    logger.info(f"System output auto-switched to {self.blackhole_device_name}")
                else:
                    logger.warning(
                        "\n" + "=" * 60 + "\n"
                        "MANUAL SETUP REQUIRED:\n"
                        "Please set System Settings -> Sound -> Output "
                        "to 'BlackHole 2ch'\n"
                        "Install SwitchAudioSource for auto-switching: "
                        "brew install switchaudio-osx\n" + "=" * 60
                    )

            logger.info("Audio routing configured for translation")

        except AudioDeviceError:
            raise
        except Exception as e:
            logger.error(f"Failed to setup audio routing: {e}")
            raise AudioDeviceError(f"Audio routing setup failed: {e}")

    def restore_original_configuration(self) -> None:
        """Restore original audio device configuration"""
        try:
            if self.original_output_device:
                switched = self.set_system_output(self.original_output_device)
                if switched:
                    logger.info(f"System output restored to: {self.original_output_device}")
                else:
                    logger.warning(
                        f"Failed to restore system output to "
                        f"'{self.original_output_device}'. "
                        "Please restore manually in System Settings -> Sound."
                    )
            else:
                logger.debug("No original configuration to restore")
        except Exception as e:
            logger.warning(f"Failed to restore audio configuration: {e}")

    # --- Device ID getters ---

    def get_blackhole_device_id(self) -> Optional[int]:
        """Get BlackHole device ID for audio capture.

        Returns:
            Device ID or None if not found
        """
        if self.blackhole_device_id is None:
            try:
                self.detect_devices()
            except AudioDeviceError:
                return None

        return self.blackhole_device_id

    def get_output_device_id(self) -> Optional[int]:
        """Get output device ID for translation playback (excluding BlackHole).

        Returns:
            Device ID or None if not found
        """
        if self.default_output_device_id is None:
            try:
                self.detect_devices()
            except AudioDeviceError:
                return None

        # Ensure we're not using BlackHole for output
        if self.default_output_device_id == self.blackhole_device_id:
            logger.warning("Default output is BlackHole - translation audio may not be audible")

        return self.default_output_device_id

    def __enter__(self):
        """Context manager entry"""
        self.setup_translation_routing()
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        """Context manager exit"""
        self.restore_original_configuration()
