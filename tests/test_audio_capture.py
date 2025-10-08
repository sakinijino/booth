"""Tests for audio capture"""

import asyncio
from unittest.mock import MagicMock, patch

import numpy as np
import pytest

from src.audio_capture import AudioCapture, AudioCaptureError


class TestAudioCapture:
    """Test audio capture functionality"""

    @pytest.fixture
    def capture(self):
        """Create an AudioCapture instance"""
        cap = AudioCapture()
        yield cap
        # Cleanup after test
        if cap.is_capturing:
            cap.stop()
        # Clear any remaining queue items
        while not cap.audio_queue.empty():
            try:
                cap.audio_queue.get_nowait()
            except asyncio.QueueEmpty:
                break

    def test_capture_initialization(self, capture):
        """Test capture is properly initialized"""
        assert capture.stream is None
        assert capture.is_capturing is False
        assert capture.audio_queue is not None

    def test_start_opens_input_stream(self, capture):
        """Test starting capture opens input stream"""
        mock_stream = MagicMock()

        with patch("sounddevice.InputStream", return_value=mock_stream):
            capture.start()

            assert capture.is_capturing is True
            assert capture.stream is not None
            mock_stream.start.assert_called_once()

            # Cleanup
            capture.stop()

    def test_stop_closes_stream(self, capture):
        """Test stopping capture closes stream"""
        mock_stream = MagicMock()
        capture.stream = mock_stream
        capture.is_capturing = True

        capture.stop()

        mock_stream.stop.assert_called_once()
        mock_stream.close.assert_called_once()
        assert capture.is_capturing is False
        assert capture.stream is None

    def test_stop_when_not_capturing(self, capture):
        """Test stop does nothing when not capturing"""
        capture.stop()  # Should not raise

    @pytest.mark.asyncio
    async def test_read_chunk(self, capture):
        """Test reading audio chunk from queue"""
        capture.is_capturing = True

        # Simulate audio data in queue
        test_audio = np.array([1, 2, 3, 4], dtype=np.int16)
        capture.audio_queue.put_nowait(test_audio.tobytes())

        chunk = await capture.read_chunk()

        assert chunk == test_audio.tobytes()

        # Cleanup
        capture.is_capturing = False

    @pytest.mark.asyncio
    async def test_read_chunk_when_not_capturing(self, capture):
        """Test reading chunk fails when not capturing"""
        with pytest.raises(AudioCaptureError, match="not started"):
            await capture.read_chunk()

    @pytest.mark.asyncio
    async def test_read_chunk_timeout(self, capture):
        """Test read chunk handles timeout gracefully"""
        capture.is_capturing = True

        # Empty queue, should timeout
        with pytest.raises(AudioCaptureError, match="Timeout"):
            await capture.read_chunk(timeout=0.1)

        # Cleanup
        capture.is_capturing = False

    def test_audio_callback_processes_data(self, capture):
        """Test audio callback processes input data"""
        capture.is_capturing = True

        # Simulate audio input
        indata = np.array([[100], [200], [300]], dtype=np.int16)
        frames = 3
        time_info = None
        status = None

        # Call the callback directly (no need for real audio device)
        capture._audio_callback(indata, frames, time_info, status)

        # Check data was added to queue
        assert not capture.audio_queue.empty()
        queued_data = capture.audio_queue.get_nowait()
        assert len(queued_data) > 0

        # Cleanup
        capture.is_capturing = False

    def test_context_manager(self):
        """Test capture can be used as context manager"""
        mock_stream = MagicMock()

        with patch("sounddevice.InputStream", return_value=mock_stream):
            with AudioCapture() as capture:
                assert capture.is_capturing is True

            # Should stop after context
            mock_stream.stop.assert_called_once()
            mock_stream.close.assert_called_once()

    def test_get_audio_config(self, capture):
        """Test getting audio configuration"""
        config = capture.get_audio_config()

        assert config["sample_rate"] == 16000
        assert config["channels"] == 1
        assert config["dtype"] == np.int16
