"""Translation coordinator - integrates capture, translation, and playback"""

import asyncio
import logging
from typing import Optional

from src.audio_capture import AudioCapture, AudioCaptureError
from src.audio_device_manager import AudioDeviceError, AudioDeviceManager
from src.audio_player import AudioPlayer, AudioPlayerError
from src.config import Config
from src.python_protogen.common.events_pb2 import Type  # type: ignore[attr-defined]
from src.volcano_client import VolcanoClient, VolcanoClientError

logger = logging.getLogger(__name__)


class TranslatorError(Exception):
    """Raised when there's an error in the translation pipeline"""

    pass


class Translator:
    """Coordinates real-time translation pipeline"""

    def __init__(self, config: Config):
        """
        Initialize translator

        Args:
            config: Application configuration
        """
        self.config = config
        self.client: Optional[VolcanoClient] = None
        self.capture: Optional[AudioCapture] = None
        self.player: Optional[AudioPlayer] = None
        self.device_manager: Optional[AudioDeviceManager] = None
        self.is_running: bool = False
        self._translation_task: Optional[asyncio.Task] = None
        self._audio_queue: asyncio.Queue = asyncio.Queue()
        self._current_sentence_audio: list = (
            []
        )  # Buffer for accumulating sentence audio

    async def start(self) -> None:
        """
        Start the translation pipeline

        Raises:
            TranslatorError: If failed to start components
        """
        try:
            logger.info("Starting translation pipeline...")

            # Setup audio device routing
            self.device_manager = AudioDeviceManager()
            self.device_manager.setup_translation_routing()

            # Get device IDs
            blackhole_id = self.device_manager.get_blackhole_device_id()

            # Resolve output device: use configured name if set, else default
            output_id = None
            if self.config.output_device_name:
                output_id = self.device_manager.get_output_device_id_by_name(
                    self.config.output_device_name
                )
                if output_id is not None:
                    logger.info(
                        f"Using configured output device: "
                        f"{self.config.output_device_name} (id={output_id})"
                    )
                else:
                    logger.warning(
                        f"Configured output device '{self.config.output_device_name}' "
                        f"not found, falling back to default"
                    )
            if output_id is None:
                output_id = self.device_manager.get_output_device_id()

            # Initialize Volcano API client
            self.client = VolcanoClient(self.config)
            await self.client.connect()
            await self.client.start_session()

            # Initialize audio capture with BlackHole
            self.capture = AudioCapture(device_id=blackhole_id)
            self.capture.start()

            # Initialize audio player with non-BlackHole output
            self.player = AudioPlayer(device_id=output_id)
            self.player.start()

            self.is_running = True
            logger.info("Translation pipeline started successfully")

        except (
            VolcanoClientError,
            AudioCaptureError,
            AudioPlayerError,
            AudioDeviceError,
        ) as e:
            logger.error(f"Failed to start translation pipeline: {e}")
            await self.stop()
            raise TranslatorError(f"Failed to start translator: {e}")

    async def stop(self) -> None:
        """Stop the translation pipeline"""
        logger.info("Stopping translation pipeline...")
        self.is_running = False

        # Cancel translation task if running
        if self._translation_task and not self._translation_task.done():
            self._translation_task.cancel()
            try:
                await self._translation_task
            except asyncio.CancelledError:
                pass

        # Stop components in reverse order
        if self.player:
            self.player.stop()

        if self.capture:
            self.capture.stop()

        if self.client:
            try:
                await self.client.end_session()
                await self.client.disconnect()
            except Exception as e:
                logger.warning(f"Error disconnecting client: {e}")

        # Restore audio device configuration
        if self.device_manager:
            self.device_manager.restore_original_configuration()

        logger.info("Translation pipeline stopped")

    async def _send_audio_chunk(self, audio_chunk: bytes) -> None:
        """Send audio chunk to API without waiting for response"""
        try:
            logger.debug(f"Sending audio chunk: {len(audio_chunk)} bytes")
            assert self.client is not None
            await self.client.send_audio_chunk(audio_chunk)
        except Exception as e:
            logger.error(f"Error sending audio chunk: {e}")
            raise TranslatorError(f"Failed to send audio chunk: {e}")

    async def _receive_responses(self) -> None:
        """Continuously receive translation responses and queue audio"""
        try:
            assert self.client is not None
            while self.is_running:
                # Receive translation response
                response = await self.client._receive_response()

                logger.debug(
                    f"Received response: event={response.event}, "
                    f"has_data={len(response.data) if response.data else 0}, "
                    f"text={response.text if response.text else 'None'}"
                )

                # Event 350 = TTSSentenceStart - start accumulating
                if response.event == Type.TTSSentenceStart:
                    self._current_sentence_audio = []
                    logger.debug("Started new sentence audio buffer")

                # Event 352 = TTSResponse - accumulate audio chunks
                elif (
                    response.event == Type.TTSResponse
                    and response.data
                    and len(response.data) > 0
                ):
                    self._current_sentence_audio.append(response.data)
                    logger.debug(
                        f"Accumulated audio chunk: {len(response.data)} bytes "
                        f"(total chunks: {len(self._current_sentence_audio)})"
                    )

                # Event 351 = TTSSentenceEnd - queue complete sentence
                elif response.event == Type.TTSSentenceEnd:
                    if self._current_sentence_audio:
                        # Concatenate all chunks into complete Ogg file
                        complete_audio = b"".join(self._current_sentence_audio)
                        logger.debug(
                            f"Sentence complete, queueing {len(complete_audio)} "
                            f"bytes from {len(self._current_sentence_audio)} chunks"
                        )
                        await self._audio_queue.put(complete_audio)
                        self._current_sentence_audio = []

                # Log translation text (only complete sentences in non-debug mode)
                if response.text:
                    # Event 652 = SourceSubtitleEnd (original complete sentence)
                    # Event 655 = TranslationSubtitleEnd (translated complete)
                    if response.event in (
                        Type.SourceSubtitleEnd,
                        Type.TranslationSubtitleEnd,
                    ):
                        # Always show complete sentences
                        event_name = (
                            "Original"
                            if response.event == Type.SourceSubtitleEnd
                            else "Translation"
                        )
                        logger.info(f"📝 {event_name}: {response.text}")
                    else:
                        # Show partial results only in debug mode
                        logger.debug(
                            f"📝 Partial (event={response.event}): {response.text}"
                        )

        except asyncio.CancelledError:
            logger.debug("Receive task cancelled")
        except Exception as e:
            logger.error(f"Error receiving responses: {e}")
            raise TranslatorError(f"Failed to receive responses: {e}")

    async def _play_audio_queue(self) -> None:
        """Continuously play audio from queue"""
        try:
            while self.is_running:
                try:
                    # Wait for audio from queue with timeout
                    audio_data = await asyncio.wait_for(
                        self._audio_queue.get(), timeout=1.0
                    )

                    logger.info(
                        f"🔊 Playing translated audio ({len(audio_data)} bytes)"
                    )
                    assert self.player is not None
                    await self.player.play(audio_data)

                except asyncio.TimeoutError:
                    # No audio in queue, continue
                    continue

        except asyncio.CancelledError:
            logger.debug("Play task cancelled")
        except Exception as e:
            logger.error(f"Error playing audio: {e}")
            raise TranslatorError(f"Failed to play audio: {e}")

    async def _run_translation_loop(self) -> None:
        """Main translation loop - captures and sends audio"""
        logger.info("Starting audio capture loop...")

        try:
            assert self.capture is not None
            while self.is_running:
                try:
                    # Capture audio chunk with timeout
                    audio_chunk = await self.capture.read_chunk(timeout=1.0)

                    # Send to API (non-blocking)
                    await self._send_audio_chunk(audio_chunk)

                except AudioCaptureError as e:
                    # Timeout during silence is normal - just continue
                    if "Timeout" in str(e):
                        logger.debug("No audio input (silence)")
                        continue
                    else:
                        # Real capture error
                        logger.error(f"Audio capture error: {e}")
                        raise

        except asyncio.CancelledError:
            logger.info("Audio capture loop cancelled")
            raise
        except Exception as e:
            logger.error(f"Unexpected error in capture loop: {e}", exc_info=True)
            raise TranslatorError(f"Capture loop failed: {e}")

    async def run(self) -> None:
        """
        Run the translation pipeline

        Raises:
            TranslatorError: If translation fails
        """
        if not self.is_running:
            raise TranslatorError("Translator not started. Call start() first.")

        try:
            await self._run_translation_loop()
        except asyncio.CancelledError:
            logger.info("Translation cancelled")
        finally:
            await self.stop()

    async def __aenter__(self):
        """Async context manager entry"""
        await self.start()
        return self

    async def __aexit__(self, exc_type, exc_val, exc_tb):
        """Async context manager exit"""
        await self.stop()
