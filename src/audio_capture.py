"""Audio capture for system audio input"""

import asyncio
import logging
from typing import Dict, Optional

import numpy as np
import sounddevice as sd

logger = logging.getLogger(__name__)


class AudioCaptureError(Exception):
    """Raised when there's an error with audio capture"""

    pass


class AudioCapture:
    """Captures system audio for translation"""

    # Audio configuration matching Volcano Engine requirements
    SAMPLE_RATE = 16000  # Volcano API requires 16kHz
    CHANNELS = 1  # Mono
    DTYPE = np.int16
    BLOCKSIZE = 1600  # 100ms at 16kHz

    def __init__(self, device_id: Optional[int] = None):
        """
        Initialize the audio capture

        Args:
            device_id: Input device ID (None for auto-detection of BlackHole)
        """
        self.stream: Optional[sd.InputStream] = None
        self.is_capturing: bool = False
        self.audio_queue: asyncio.Queue = asyncio.Queue()
        self._loop: Optional[asyncio.AbstractEventLoop] = None
        self._device_id: Optional[int] = device_id

    def start(self, device: Optional[int] = None) -> None:
        """
        Start audio capture

        Args:
            device: Input device index (overrides device_id from __init__)

        Raises:
            AudioCaptureError: If failed to start capture
        """
        # Use provided device, or fall back to __init__ device_id,
        # or auto-detect BlackHole
        target_device = device if device is not None else self._device_id

        if target_device is None:
            # Auto-detect BlackHole
            target_device = self._find_blackhole_device()
            if target_device is None:
                logger.warning("BlackHole not found, using default device")

        logger.info(f"Starting audio capture with device ID: {target_device}")
        try:
            # Capture the current event loop for thread-safe queue operations
            try:
                self._loop = asyncio.get_running_loop()
            except RuntimeError:
                # No running loop, will be set when read_chunk is first called
                self._loop = None

            # Open input stream
            self.stream = sd.InputStream(
                device=target_device,
                samplerate=self.SAMPLE_RATE,
                channels=self.CHANNELS,
                dtype=self.DTYPE,
                blocksize=self.BLOCKSIZE,
                callback=self._audio_callback,
            )
            self.stream.start()

            self.is_capturing = True
            logger.info(
                f"Audio capture started "
                f"(rate={self.SAMPLE_RATE}Hz, channels={self.CHANNELS})"
            )

        except Exception as e:
            logger.error(f"Failed to start audio capture: {e}")
            raise AudioCaptureError(f"Failed to start audio capture: {e}")

    def stop(self) -> None:
        """Stop audio capture"""
        if not self.is_capturing:
            return

        try:
            if self.stream:
                self.stream.stop()
                self.stream.close()
                self.stream = None

            # Clear asyncio queue
            while not self.audio_queue.empty():
                try:
                    self.audio_queue.get_nowait()
                except asyncio.QueueEmpty:
                    break

            self.is_capturing = False
            self._loop = None
            logger.info("Audio capture stopped")

        except Exception as e:
            logger.error(f"Error stopping audio capture: {e}")

    def _audio_callback(self, indata, frames, time_info, status):
        """
        Callback function called by sounddevice for each audio block

        Args:
            indata: Input audio data as numpy array
            frames: Number of frames
            time_info: Time information
            status: Stream status
        """
        if status:
            logger.warning(f"Audio capture status: {status}")

        if not self.is_capturing:
            return

        # Convert to bytes and add to queue thread-safely
        audio_bytes = indata.copy().tobytes()

        # Use call_soon_threadsafe to put items from audio thread into asyncio queue
        if self._loop and not self._loop.is_closed():
            self._loop.call_soon_threadsafe(self.audio_queue.put_nowait, audio_bytes)
        else:
            # Fallback: try to put directly (for tests that don't have event loop)
            try:
                self.audio_queue.put_nowait(audio_bytes)
            except Exception as e:
                logger.warning(f"Failed to queue audio: {e}")

    async def read_chunk(self, timeout: float = 5.0) -> bytes:
        """
        Read one chunk of audio data

        Args:
            timeout: Maximum time to wait for data in seconds

        Returns:
            Audio data as bytes

        Raises:
            AudioCaptureError: If not capturing or timeout
        """
        if not self.is_capturing:
            raise AudioCaptureError("Audio capture not started")

        # Ensure loop is captured for callback
        if self._loop is None:
            self._loop = asyncio.get_running_loop()

        try:
            # Directly await asyncio.Queue (no threading needed)
            audio_data = await asyncio.wait_for(self.audio_queue.get(), timeout=timeout)
            return audio_data

        except asyncio.TimeoutError:
            raise AudioCaptureError(f"Timeout waiting for audio data ({timeout}s)")

    def _find_blackhole_device(self) -> Optional[int]:
        """
        Find BlackHole device ID

        Returns:
            Device ID or None if not found
        """
        try:
            devices = sd.query_devices()
            for idx, device in enumerate(devices):
                if "BlackHole" in device["name"] and device["max_input_channels"] > 0:
                    logger.info(f"Found BlackHole device: {device['name']} (id={idx})")
                    return idx
            logger.warning("BlackHole device not found")
            return None
        except Exception as e:
            logger.error(f"Error finding BlackHole device: {e}")
            return None

    def get_audio_config(self) -> Dict[str, any]:  # type: ignore[valid-type]
        """
        Get audio configuration parameters

        Returns:
            Dictionary with audio config
        """
        return {
            "sample_rate": self.SAMPLE_RATE,
            "channels": self.CHANNELS,
            "dtype": self.DTYPE,
        }

    def __enter__(self):
        """Context manager entry"""
        self.start()
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        """Context manager exit"""
        self.stop()
