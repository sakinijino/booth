"""Tests for Volcano Engine WebSocket client"""

import uuid
from unittest.mock import AsyncMock, MagicMock, patch

import pytest

from src.config import Config
from src.volcano_client import VolcanoClient, VolcanoClientError


class TestVolcanoClient:
    """Test Volcano Engine WebSocket client"""

    @pytest.fixture
    def mock_config(self):
        """Create a mock configuration"""
        return Config(
            app_key="test_app_key",
            access_key="test_access_key",
            resource_id="test_resource_id",
            ws_url="wss://test.server.com/api",
            source_language="en",
            target_language="zh",
            mode="s2s",
        )

    @pytest.fixture
    def client(self, mock_config):
        """Create a VolcanoClient instance"""
        return VolcanoClient(mock_config)

    def test_client_initialization(self, client, mock_config):
        """Test client is properly initialized with config"""
        assert client.config == mock_config
        assert client.connection is None
        assert client.session_id is None

    @pytest.mark.asyncio
    async def test_build_headers(self, client):
        """Test WebSocket connection headers are built correctly"""
        conn_id = str(uuid.uuid4())
        headers = client._build_headers(conn_id)

        # Headers object supports dict-like access
        assert headers.get("X-Api-App-Key") == "test_app_key"
        assert headers.get("X-Api-Access-Key") == "test_access_key"
        assert headers.get("X-Api-Resource-Id") == "test_resource_id"
        assert headers.get("X-Api-Connect-Id") == conn_id

    @pytest.mark.asyncio
    async def test_connect_success(self, client):
        """Test successful WebSocket connection"""
        mock_ws = AsyncMock()
        mock_ws.response = MagicMock()
        mock_ws.response.headers = {"X-Tt-Logid": "test-log-id"}

        with patch(
            "websockets.connect", new=AsyncMock(return_value=mock_ws)
        ) as mock_connect:
            await client.connect()

            assert client.connection is not None
            assert client.log_id == "test-log-id"
            mock_connect.assert_called_once()

    @pytest.mark.asyncio
    async def test_connect_failure(self, client):
        """Test connection failure handling"""
        with patch("websockets.connect", side_effect=Exception("Connection failed")):
            with pytest.raises(VolcanoClientError, match="Failed to connect"):
                await client.connect()

    @pytest.mark.asyncio
    async def test_disconnect(self, client):
        """Test graceful disconnection"""
        mock_ws = AsyncMock()
        client.connection = mock_ws

        await client.disconnect()

        mock_ws.close.assert_called_once()
        assert client.connection is None
        assert client.session_id is None

    @pytest.mark.asyncio
    async def test_disconnect_when_not_connected(self, client):
        """Test disconnect does nothing when not connected"""
        await client.disconnect()  # Should not raise

    @pytest.mark.asyncio
    async def test_start_session_success(self, client):
        """Test starting a translation session"""
        mock_ws = AsyncMock()
        mock_response = MagicMock()
        # Simulate SessionStarted event (Type.SessionStarted = 150)
        mock_response.event = 150
        mock_response.response_meta.SessionID = "test-session-id"
        mock_response.response_meta.Message = ""

        client.connection = mock_ws

        with patch.object(
            client, "_receive_response", new=AsyncMock(return_value=mock_response)
        ):
            session_id = await client.start_session()

            assert session_id == "test-session-id"
            assert client.session_id == "test-session-id"
            mock_ws.send.assert_called_once()

    @pytest.mark.asyncio
    async def test_start_session_without_connection(self, client):
        """Test starting session fails without connection"""
        with pytest.raises(VolcanoClientError, match="Not connected"):
            await client.start_session()

    @pytest.mark.asyncio
    async def test_start_session_failure(self, client):
        """Test handling of session start failure"""
        mock_ws = AsyncMock()
        mock_response = MagicMock()
        mock_response.event = 999  # Wrong event type
        mock_response.response_meta.Message = "Session failed"

        client.connection = mock_ws

        with patch.object(client, "_receive_response", return_value=mock_response):
            with pytest.raises(VolcanoClientError, match="Failed to start session"):
                await client.start_session()

    @pytest.mark.asyncio
    async def test_end_session(self, client):
        """Test ending a translation session"""
        mock_ws = AsyncMock()
        client.connection = mock_ws
        client.session_id = "test-session-id"

        await client.end_session()

        mock_ws.send.assert_called_once()
        assert client.session_id is None

    @pytest.mark.asyncio
    async def test_send_audio_chunk(self, client):
        """Test sending audio data"""
        mock_ws = AsyncMock()
        client.connection = mock_ws
        client.session_id = "test-session-id"

        audio_data = b"fake audio data"
        await client.send_audio_chunk(audio_data)

        mock_ws.send.assert_called_once()

    @pytest.mark.asyncio
    async def test_send_audio_without_session(self, client):
        """Test sending audio fails without active session"""
        mock_ws = AsyncMock()
        client.connection = mock_ws

        with pytest.raises(VolcanoClientError, match="No active session"):
            await client.send_audio_chunk(b"audio data")

    @pytest.mark.asyncio
    async def test_context_manager(self, mock_config):
        """Test client can be used as async context manager"""
        mock_ws = AsyncMock()
        mock_ws.response = MagicMock()
        mock_ws.response.headers = {"X-Tt-Logid": "test-log-id"}

        with patch("websockets.connect", new=AsyncMock(return_value=mock_ws)):
            async with VolcanoClient(mock_config) as client:
                assert client.connection is not None

            # Should disconnect after context
            mock_ws.close.assert_called_once()
