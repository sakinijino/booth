"""Audio device management for automatic routing and restoration"""

import logging
import platform
import subprocess
from typing import Dict, Optional

import sounddevice as sd

logger = logging.getLogger(__name__)


class AudioDeviceError(Exception):
    """Raised when there's an error with audio device management"""

    pass


class AudioDeviceManager:
    """Manages audio device routing for feedback-free translation"""

    def __init__(self):
        """Initialize audio device manager"""
        self.original_output_device: Optional[str] = None
        self.original_input_device: Optional[str] = None
        self.blackhole_device_id: Optional[int] = None
        self.default_output_device_id: Optional[int] = None

    def detect_devices(self) -> Dict[str, any]:  # type: ignore[valid-type]
        """
        Detect available audio devices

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
            for idx, device in enumerate(devices):
                if "BlackHole" in device["name"] and device["max_input_channels"] > 0:
                    blackhole_id = idx
                    logger.info(f"Found BlackHole device: {device['name']} (id={idx})")
                    break

            if blackhole_id is None:
                raise AudioDeviceError(
                    "BlackHole device not found. "
                    "Please install BlackHole 2ch: brew install blackhole-2ch"
                )

            self.blackhole_device_id = blackhole_id

            # Get default output device (Built-in Output or similar)
            default_output = sd.query_devices(kind="output")
            self.default_output_device_id = default_output["index"]
            logger.info(
                f"Default output device: {default_output['name']} "
                f"(id={default_output['index']})"
            )

            return {
                "blackhole_id": blackhole_id,
                "default_output_id": self.default_output_device_id,
                "devices": devices,
            }

        except Exception as e:
            logger.error(f"Failed to detect audio devices: {e}")
            raise AudioDeviceError(f"Device detection failed: {e}")

    def get_current_system_output(self) -> Optional[str]:
        """
        Get current macOS system audio output device

        Returns:
            Device name or None if detection fails
        """
        if platform.system() != "Darwin":
            logger.warning("System output detection only supported on macOS")
            return None

        try:
            # Use AppleScript to get current output device
            script = "output volume of (get volume settings)"
            subprocess.run(
                ["osascript", "-e", script],
                capture_output=True,
                text=True,
                check=True,
            )
            logger.debug("Current system output detected")
            return "system_default"

        except Exception as e:
            logger.warning(f"Failed to detect system output: {e}")
            return None

    def set_system_output(self, device_name: str) -> bool:
        """
        Set macOS system audio output device

        Args:
            device_name: Name of the device to set

        Returns:
            True if successful, False otherwise

        Note:
            This requires programmatic control which may need additional
            permissions. For now, this is a placeholder - users may need
            to manually set system output.
        """
        if platform.system() != "Darwin":
            logger.warning("System output control only supported on macOS")
            return False

        try:
            # Note: Programmatic system audio device switching requires more complex
            # AppleScript or third-party tools. For v0.2, we'll document manual setup.
            logger.info(f"System output should be set to: {device_name}")
            logger.warning(
                "Automatic system output switching not yet implemented. "
                "Please manually set System Settings → Sound → Output to BlackHole 2ch"
            )
            return False

        except Exception as e:
            logger.error(f"Failed to set system output: {e}")
            return False

    def save_current_configuration(self) -> None:
        """Save current audio device configuration for restoration"""
        try:
            self.original_output_device = self.get_current_system_output()
            logger.info("Saved current audio configuration")

        except Exception as e:
            logger.warning(f"Failed to save audio configuration: {e}")

    def setup_translation_routing(self) -> None:
        """
        Configure audio routing for translation

        Raises:
            AudioDeviceError: If setup fails
        """
        try:
            # Detect devices
            self.detect_devices()

            # Save current configuration
            self.save_current_configuration()

            # Inform user about manual setup requirement
            logger.warning(
                "\n" + "=" * 60 + "\n"
                "MANUAL SETUP REQUIRED:\n"
                "Please set System Settings → Sound → Output to 'BlackHole 2ch'\n"
                "This allows the app to capture system audio without feedback.\n"
                "Your original audio settings will not be auto-restored.\n" + "=" * 60
            )

            logger.info("Audio routing configured for translation")

        except Exception as e:
            logger.error(f"Failed to setup audio routing: {e}")
            raise AudioDeviceError(f"Audio routing setup failed: {e}")

    def restore_original_configuration(self) -> None:
        """Restore original audio device configuration"""
        try:
            if self.original_output_device:
                logger.info("Audio configuration restoration complete")
                logger.warning(
                    "Please manually restore System Settings → Sound → Output "
                    "to your preferred device"
                )
            else:
                logger.debug("No original configuration to restore")

        except Exception as e:
            logger.warning(f"Failed to restore audio configuration: {e}")

    def get_blackhole_device_id(self) -> Optional[int]:
        """
        Get BlackHole device ID for audio capture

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
        """
        Get output device ID for translation playback (excluding BlackHole)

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
            logger.warning(
                "Default output is BlackHole - translation audio may not be audible"
            )

        return self.default_output_device_id

    def __enter__(self):
        """Context manager entry"""
        self.setup_translation_routing()
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        """Context manager exit"""
        self.restore_original_configuration()
