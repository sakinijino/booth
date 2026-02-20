"""Tests for translation coordinator"""

import asyncio
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from src.config import Config
from src.translator import Translator


class TestTranslator:
    """Test translation coordinator"""

    @pytest.fixture
    def mock_config(self):
        """Create mock configuration"""
        return Config(
            app_key="test_key",
            access_key="test_access",
            resource_id="test_resource",
            source_language="en",
            target_language="zh",
        )

    @pytest.fixture
    def translator(self, mock_config):
        """Create Translator instance"""
        return Translator(mock_config)

    def test_translator_initialization(self, translator, mock_config):
        """Test translator is properly initialized"""
        assert translator.config == mock_config
        assert translator.client is None
        assert translator.capture is None
        assert translator.player is None
        assert translator.is_running is False

    @pytest.mark.asyncio
    async def test_start_initializes_components(self, translator):
        """Test starting translator initializes all components"""
        mock_client = AsyncMock()
        mock_capture = MagicMock()
        mock_player = MagicMock()

        with (
            patch("src.translator.VolcanoClient", return_value=mock_client),
            patch("src.translator.AudioCapture", return_value=mock_capture),
            patch("src.translator.AudioPlayer", return_value=mock_player),
        ):
            await translator.start()

            assert translator.client is not None
            assert translator.capture is not None
            assert translator.player is not None
            assert translator.is_running is True

            mock_client.connect.assert_called_once()
            mock_client.start_session.assert_called_once()
            mock_capture.start.assert_called_once()
            mock_player.start.assert_called_once()

    @pytest.mark.asyncio
    async def test_stop_cleanup_components(self, translator):
        """Test stopping translator cleans up all components"""
        mock_client = AsyncMock()
        mock_capture = MagicMock()
        mock_player = MagicMock()

        translator.client = mock_client
        translator.capture = mock_capture
        translator.player = mock_player
        translator.is_running = True

        await translator.stop()

        mock_client.end_session.assert_called_once()
        mock_client.disconnect.assert_called_once()
        mock_capture.stop.assert_called_once()
        mock_player.stop.assert_called_once()
        assert translator.is_running is False

    @pytest.mark.asyncio
    async def test_send_audio_chunk(self, translator):
        """Test sending a single audio chunk"""
        mock_client = AsyncMock()
        translator.client = mock_client
        translator.is_running = True

        audio_chunk = b"fake audio data"

        await translator._send_audio_chunk(audio_chunk)

        mock_client.send_audio_chunk.assert_called_once_with(audio_chunk)

    @pytest.mark.asyncio
    async def test_run_translation_loop(self, translator):
        """Test main translation loop"""
        mock_client = AsyncMock()
        mock_capture = AsyncMock()
        mock_player = AsyncMock()

        translator.client = mock_client
        translator.capture = mock_capture
        translator.player = mock_player
        translator.is_running = True

        # Simulate 3 audio chunks then stop
        audio_chunks = [b"chunk1", b"chunk2", b"chunk3"]
        mock_capture.read_chunk.side_effect = audio_chunks + [asyncio.CancelledError()]

        mock_response = MagicMock()
        mock_response.data = b"translated"
        mock_client._receive_response = AsyncMock(return_value=mock_response)

        # Run should handle cancellation gracefully
        try:
            await translator._run_translation_loop()
        except asyncio.CancelledError:
            pass

        # Should have processed 3 chunks
        assert mock_capture.read_chunk.call_count == 4  # 3 + 1 cancelled

    @pytest.mark.asyncio
    async def test_context_manager(self, mock_config):
        """Test translator can be used as async context manager"""
        mock_client = AsyncMock()
        mock_capture = MagicMock()
        mock_player = MagicMock()

        with (
            patch("src.translator.VolcanoClient", return_value=mock_client),
            patch("src.translator.AudioCapture", return_value=mock_capture),
            patch("src.translator.AudioPlayer", return_value=mock_player),
        ):
            async with Translator(mock_config) as translator:
                assert translator.is_running is True

            # Should cleanup after context
            mock_client.end_session.assert_called_once()
            mock_client.disconnect.assert_called_once()

    @pytest.mark.asyncio
    async def test_start_uses_output_device_name(self, mock_config):
        """Test that start resolves output_device_name to device ID"""
        mock_config.output_device_name = "External Headphones"
        translator = Translator(mock_config)

        mock_client = AsyncMock()
        mock_capture = MagicMock()
        mock_player = MagicMock()
        mock_dm = MagicMock()
        mock_dm.get_blackhole_device_id.return_value = 2
        mock_dm.get_output_device_id.return_value = 0
        mock_dm.get_output_device_id_by_name.return_value = 5

        with (
            patch("src.translator.VolcanoClient", return_value=mock_client),
            patch("src.translator.AudioCapture", return_value=mock_capture),
            patch(
                "src.translator.AudioPlayer", return_value=mock_player
            ) as mock_player_cls,
            patch("src.translator.AudioDeviceManager", return_value=mock_dm),
        ):
            await translator.start()

            # Should resolve by name, not use default
            mock_dm.get_output_device_id_by_name.assert_called_once_with(
                "External Headphones"
            )
            # AudioPlayer should get the resolved device ID
            mock_player_cls.assert_called_once_with(device_id=5)

    @pytest.mark.asyncio
    async def test_start_falls_back_to_default_output(self, mock_config):
        """Test that start uses default output when no name is configured"""
        mock_config.output_device_name = ""
        translator = Translator(mock_config)

        mock_client = AsyncMock()
        mock_capture = MagicMock()
        mock_player = MagicMock()
        mock_dm = MagicMock()
        mock_dm.get_blackhole_device_id.return_value = 2
        mock_dm.get_output_device_id.return_value = 0

        with (
            patch("src.translator.VolcanoClient", return_value=mock_client),
            patch("src.translator.AudioCapture", return_value=mock_capture),
            patch(
                "src.translator.AudioPlayer", return_value=mock_player
            ) as mock_player_cls,
            patch("src.translator.AudioDeviceManager", return_value=mock_dm),
        ):
            await translator.start()

            # Should NOT try to resolve by name
            mock_dm.get_output_device_id_by_name.assert_not_called()
            # Should use default
            mock_player_cls.assert_called_once_with(device_id=0)

    @pytest.mark.asyncio
    async def test_receive_and_queue_audio(self, translator):
        """Test receiving responses and queuing audio"""
        from src.python_protogen.common.events_pb2 import Type

        mock_client = AsyncMock()
        translator.client = mock_client
        translator.is_running = True

        # Mock response sequence: Event 350 -> 352 -> 351
        mock_responses = [
            # TTSSentenceStart
            MagicMock(event=Type.TTSSentenceStart, data=b"", text=""),
            # TTSResponse with audio chunk
            MagicMock(event=Type.TTSResponse, data=b"audio_chunk_1", text=""),
            # TTSSentenceEnd - should trigger queueing
            MagicMock(event=Type.TTSSentenceEnd, data=b"", text=""),
            # Stop the loop
        ]

        call_count = [0]

        async def mock_receive():
            if call_count[0] < len(mock_responses):
                response = mock_responses[call_count[0]]
                call_count[0] += 1
                return response
            else:
                translator.is_running = False
                await asyncio.sleep(0.1)
                return MagicMock(event=Type.SessionFinished, data=b"", text="")

        mock_client._receive_response = mock_receive

        # Run receive task briefly
        receive_task = asyncio.create_task(translator._receive_responses())
        await asyncio.sleep(0.2)
        translator.is_running = False

        try:
            await asyncio.wait_for(receive_task, timeout=1.0)
        except asyncio.TimeoutError:
            receive_task.cancel()
            try:
                await receive_task
            except asyncio.CancelledError:
                pass

        # Check that audio was queued
        assert not translator._audio_queue.empty()
        queued_audio = await translator._audio_queue.get()
        assert queued_audio == b"audio_chunk_1"
