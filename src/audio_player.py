"""Audio player for translated audio output"""

import asyncio
import logging
import os
import sys
import threading
from typing import Dict, Optional

import ffmpeg
import numpy as np
import sounddevice as sd

logger = logging.getLogger(__name__)


def _get_ffmpeg_path() -> str:
    """Prefer bundled ffmpeg (py2app Contents/MacOS/), fall back to PATH."""
    bundled = os.path.join(os.path.dirname(sys.executable), "ffmpeg")
    if os.path.isfile(bundled) and os.access(bundled, os.X_OK):
        return bundled
    return "ffmpeg"


class AudioPlayerError(Exception):
    """Raised when there's an error with audio playback"""

    pass


class AudioPlayer:
    """Plays translated audio received from Volcano Engine"""

    # Audio configuration matching Volcano Engine output
    SAMPLE_RATE = 24000
    CHANNELS = 1

    def __init__(self, device_id: Optional[int] = None):
        """
        Initialize the audio player

        Args:
            device_id: Output device ID (None for default, excludes BlackHole)
        """
        self.stream: Optional[sd.OutputStream] = None
        self.is_playing: bool = False
        self._device_id: Optional[int] = device_id
        self._volume: float = 1.0
        self._volume_lock = threading.Lock()

    def start(self) -> None:
        """
        Start the audio player and open output stream

        Raises:
            AudioPlayerError: If failed to start audio stream
        """
        # Use provided device_id or find a non-BlackHole output device
        target_device = self._device_id
        if target_device is None:
            target_device = self._find_output_device()

        logger.info(f"Starting audio player with device ID: {target_device}")

        try:
            # Open output stream
            self.stream = sd.OutputStream(
                device=target_device,
                samplerate=self.SAMPLE_RATE,
                channels=self.CHANNELS,
                dtype=np.int16,
            )
            self.stream.start()

            self.is_playing = True
            logger.info(
                f"Audio player started (rate={self.SAMPLE_RATE}Hz, channels={self.CHANNELS})"
            )

        except Exception as e:
            logger.error(f"Failed to start audio player: {e}")
            raise AudioPlayerError(f"Failed to start audio player: {e}")

    def stop(self) -> None:
        """Stop the audio player and close streams"""
        if not self.is_playing:
            return

        try:
            if self.stream:
                self.stream.stop()
                self.stream.close()
                self.stream = None

            self.is_playing = False
            logger.info("Audio player stopped")

        except Exception as e:
            logger.error(f"Error stopping audio player: {e}")

    async def play(self, opus_data: bytes) -> None:
        """
        Play opus-encoded audio data (non-blocking)

        Args:
            opus_data: Ogg Opus-encoded audio bytes

        Raises:
            AudioPlayerError: If player not started or decode fails
        """
        if not self.is_playing or not self.stream:
            raise AudioPlayerError("Audio player not started")

        try:
            # Decode ogg_opus to PCM using ffmpeg (run in executor to avoid blocking)
            loop = asyncio.get_event_loop()
            pcm_data = await loop.run_in_executor(None, self._decode_opus, opus_data)

            # Play PCM audio (run in executor to avoid blocking)
            await loop.run_in_executor(None, self._play_pcm, pcm_data)

        except Exception as e:
            logger.error(f"Failed to decode/play audio: {e}")
            raise AudioPlayerError(f"Failed to decode audio: {e}")

    def _decode_opus(self, opus_data: bytes) -> bytes:
        """Decode Ogg Opus to PCM (synchronous helper)"""
        process = (
            ffmpeg.input("pipe:", format="ogg")
            .output(
                "pipe:",
                format="s16le",
                acodec="pcm_s16le",
                ac=self.CHANNELS,
                ar=self.SAMPLE_RATE,
            )
            .run_async(pipe_stdin=True, pipe_stdout=True, pipe_stderr=True, cmd=_get_ffmpeg_path())
        )

        # Send opus data and get PCM output
        pcm_data, stderr = process.communicate(input=opus_data)

        if process.returncode != 0:
            error_msg = stderr.decode() if stderr else "Unknown error"
            raise Exception(f"ffmpeg decode failed: {error_msg}")

        return pcm_data

    def _play_pcm(self, pcm_data: bytes) -> None:
        """Play PCM audio (synchronous helper)"""
        # Convert to numpy array
        audio_array = np.frombuffer(pcm_data, dtype=np.int16)

        # Reshape for channels if needed
        if self.CHANNELS > 1:
            audio_array = audio_array.reshape(-1, self.CHANNELS)

        # Apply volume scaling
        audio_array = self._apply_volume(audio_array)

        # Play PCM audio
        assert self.stream is not None, "AudioPlayer.start() must be called before play()"
        self.stream.write(audio_array)

    def set_volume(self, volume: float) -> None:
        """Set playback volume, clamped to [0.0, 1.5]."""
        clamped = max(0.0, min(1.5, volume))
        with self._volume_lock:
            self._volume = clamped

    def _apply_volume(self, audio_array: np.ndarray) -> np.ndarray:
        """Scale PCM samples by current volume (thread-safe)."""
        with self._volume_lock:
            volume = self._volume
        if volume == 1.0:
            return audio_array  # fast path — no copy
        scaled = audio_array.astype(np.float32) * volume
        return np.clip(scaled, -32768, 32767).astype(np.int16)

    def _find_output_device(self) -> Optional[int]:
        """
        Find suitable output device (excluding BlackHole)

        Returns:
            Device ID or None for default
        """
        try:
            devices = sd.query_devices()
            default_output = sd.query_devices(kind="output")

            # Check if default output is BlackHole
            if "BlackHole" in default_output["name"]:
                logger.warning(
                    f"Default output is BlackHole ({default_output['name']}), "
                    "searching for alternative..."
                )

                # Find first non-BlackHole output device
                for idx, device in enumerate(devices):
                    if device["max_output_channels"] > 0 and "BlackHole" not in device["name"]:
                        logger.info(f"Using alternative output device: {device['name']} (id={idx})")
                        return idx

                logger.warning(
                    "No non-BlackHole output found, translation audio may not be audible"
                )

            return None  # Use default

        except Exception as e:
            logger.error(f"Error finding output device: {e}")
            return None

    def get_audio_config(self) -> Dict[str, any]:  # type: ignore[valid-type]
        """
        Get audio configuration parameters

        Returns:
            Dictionary with audio config
        """
        return {
            "format": "ogg_opus",
            "sample_rate": self.SAMPLE_RATE,
            "channels": self.CHANNELS,
        }

    def __enter__(self):
        """Context manager entry"""
        self.start()
        return self

    def __exit__(self, exc_type, exc_val, exc_tb):
        """Context manager exit"""
        self.stop()
