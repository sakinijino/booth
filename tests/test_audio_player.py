"""Tests for audio player"""

from unittest.mock import MagicMock, patch

import numpy as np
import pytest

from src.audio_player import AudioPlayer, AudioPlayerError


class TestAudioPlayer:
    """Test audio playback functionality"""

    @pytest.fixture
    def player(self):
        """Create an AudioPlayer instance"""
        return AudioPlayer()

    def test_player_initialization(self, player):
        """Test player is properly initialized"""
        assert player.stream is None
        assert player.is_playing is False

    def test_start_opens_audio_stream(self, player):
        """Test starting player opens audio stream"""
        mock_stream = MagicMock()

        with patch("sounddevice.OutputStream", return_value=mock_stream):
            player.start()

            assert player.is_playing is True
            assert player.stream is not None
            mock_stream.start.assert_called_once()

    def test_stop_closes_stream(self, player):
        """Test stopping player closes stream"""
        mock_stream = MagicMock()
        player.stream = mock_stream
        player.is_playing = True

        player.stop()

        mock_stream.stop.assert_called_once()
        mock_stream.close.assert_called_once()
        assert player.is_playing is False
        assert player.stream is None

    def test_stop_when_not_playing(self, player):
        """Test stop does nothing when not playing"""
        player.stop()  # Should not raise

    @pytest.mark.asyncio
    async def test_play_opus_audio(self, player):
        """Test playing opus audio data"""
        mock_stream = MagicMock()
        mock_process = MagicMock()

        player.stream = mock_stream
        player.is_playing = True

        opus_data = b"fake opus audio"
        # Create realistic PCM data (16-bit integers)
        pcm_data = np.array([100, 200, 300, 400], dtype=np.int16).tobytes()
        mock_process.communicate.return_value = (pcm_data, b"")
        mock_process.returncode = 0

        with patch("ffmpeg.input") as mock_input:
            mock_output = MagicMock()
            mock_input.return_value.output.return_value = mock_output
            mock_output.run_async.return_value = mock_process

            await player.play(opus_data)

            # Verify ffmpeg was configured correctly
            mock_input.assert_called_once_with("pipe:", format="ogg")
            mock_output.run_async.assert_called_once()

            # Verify stream.write was called with numpy array
            assert mock_stream.write.called
            written_data = mock_stream.write.call_args[0][0]
            assert isinstance(written_data, np.ndarray)

    @pytest.mark.asyncio
    async def test_play_without_starting(self, player):
        """Test playing fails when player not started"""
        with pytest.raises(AudioPlayerError, match="not started"):
            await player.play(b"audio data")

    @pytest.mark.asyncio
    async def test_play_handles_decode_error(self, player):
        """Test graceful handling of decode errors"""
        mock_stream = MagicMock()
        mock_process = MagicMock()

        player.stream = mock_stream
        player.is_playing = True

        mock_process.communicate.return_value = (b"", b"ffmpeg error")
        mock_process.returncode = 1

        with patch("ffmpeg.input") as mock_input:
            mock_output = MagicMock()
            mock_input.return_value.output.return_value = mock_output
            mock_output.run_async.return_value = mock_process

            with pytest.raises(AudioPlayerError, match="Failed to decode"):
                await player.play(b"bad audio data")

    def test_context_manager(self):
        """Test player can be used as context manager"""
        mock_stream = MagicMock()

        with patch("sounddevice.OutputStream", return_value=mock_stream):
            with AudioPlayer() as player:
                assert player.is_playing is True

            # Should stop after context
            mock_stream.stop.assert_called_once()
            mock_stream.close.assert_called_once()

    def test_get_audio_config(self, player):
        """Test getting audio configuration"""
        config = player.get_audio_config()

        assert config["format"] == "ogg_opus"
        assert config["sample_rate"] == 24000
        assert config["channels"] == 1


class TestAudioPlayerVolume:
    """Test volume control functionality"""

    @pytest.fixture
    def player(self):
        return AudioPlayer()

    def test_default_volume(self, player):
        """AudioPlayer starts with volume 1.0"""
        assert player._volume == 1.0

    def test_set_volume_clamps_low(self, player):
        """Volume below 0.0 is clamped to 0.0"""
        player.set_volume(-0.5)
        assert player._volume == 0.0

    def test_set_volume_clamps_high(self, player):
        """Volume above 1.5 is clamped to 1.5"""
        player.set_volume(2.0)
        assert player._volume == 1.5

    def test_set_volume_within_range(self, player):
        """Volume within [0.0, 1.5] is set as-is"""
        player.set_volume(0.75)
        assert player._volume == 0.75

    def test_apply_volume_unity_fast_path(self, player):
        """volume=1.0 returns the same object (no copy)"""
        arr = np.array([100, 200, 300], dtype=np.int16)
        result = player._apply_volume(arr)
        assert result is arr

    def test_apply_volume_no_overflow(self, player):
        """volume=1.5 clips int16 max (32767) to 32767, not wrap-around"""
        player.set_volume(1.5)
        arr = np.array([32767, -32768, 1000], dtype=np.int16)
        result = player._apply_volume(arr)
        assert result.dtype == np.int16
        assert result[0] == 32767  # clipped, not wrapped
        assert result[1] == -32768  # clipped at min
        assert result[2] == 1500  # 1000 * 1.5

    def test_apply_volume_silence(self, player):
        """volume=0.0 produces all-zero output"""
        player.set_volume(0.0)
        arr = np.array([1000, -500, 32767], dtype=np.int16)
        result = player._apply_volume(arr)
        assert np.all(result == 0)

    def test_set_volume_thread_safety(self, player):
        """Concurrent set_volume and _apply_volume calls must not raise"""
        import threading

        errors = []

        def writer():
            for v in [0.0, 0.5, 1.0, 1.5, 0.25]:
                try:
                    player.set_volume(v)
                except Exception as e:
                    errors.append(e)

        def reader():
            arr = np.array([1000, 2000, 3000], dtype=np.int16)
            for _ in range(20):
                try:
                    player._apply_volume(arr)
                except Exception as e:
                    errors.append(e)

        threads = [threading.Thread(target=writer) for _ in range(3)]
        threads += [threading.Thread(target=reader) for _ in range(3)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()

        assert errors == []
