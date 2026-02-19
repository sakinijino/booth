"""Volcano Engine WebSocket client for real-time translation"""

import logging
import uuid
from typing import Optional

import websockets
from websockets import Headers
from websockets.asyncio.client import ClientConnection

from src.config import Config

# Import protobuf files in dependency order to avoid descriptor pool errors
# IMPORTANT: These imports must be in this specific order to avoid protobuf errors
# ruff: noqa: I001
# isort: off
from src.python_protogen.common import rpcmeta_pb2  # type: ignore[attr-defined]  # noqa: F401
from src.python_protogen.common.events_pb2 import Type  # type: ignore[attr-defined]
from src.python_protogen.products.understanding.base import au_base_pb2  # type: ignore[attr-defined]  # noqa: F401
from src.python_protogen.products.understanding.ast.ast_service_pb2 import (  # type: ignore[attr-defined]
    TranslateRequest,
    TranslateResponse,
)

# isort: on

logger = logging.getLogger(__name__)


class VolcanoClientError(Exception):
    """Raised when there's an error with the Volcano client"""

    pass


class VolcanoClient:
    """WebSocket client for Volcano Engine translation API"""

    def __init__(self, config: Config):
        """
        Initialize the Volcano client

        Args:
            config: Application configuration
        """
        self.config = config
        self.connection: Optional[ClientConnection] = None
        self.session_id: Optional[str] = None
        self.log_id: Optional[str] = None
        self.conn_id: Optional[str] = None

    def _build_headers(self, conn_id: str) -> Headers:
        """
        Build WebSocket connection headers

        Args:
            conn_id: Connection ID

        Returns:
            Headers object
        """
        return Headers(
            {
                "X-Api-App-Key": self.config.app_key,
                "X-Api-Access-Key": self.config.access_key,
                "X-Api-Resource-Id": self.config.resource_id,
                "X-Api-Connect-Id": conn_id,
            }
        )

    async def connect(self) -> None:
        """
        Establish WebSocket connection to Volcano Engine

        Raises:
            VolcanoClientError: If connection fails
        """
        try:
            self.conn_id = str(uuid.uuid4())
            headers = self._build_headers(self.conn_id)

            self.connection = await websockets.connect(
                self.config.ws_url,
                additional_headers=headers,
                max_size=1000000000,
                ping_interval=None,
            )

            response = self.connection.response
            self.log_id = response.headers.get("X-Tt-Logid") if response else None
            logger.info(
                f"Connected to Volcano Engine "
                f"(logid={self.log_id}, conn_id={self.conn_id})"
            )

        except Exception as e:
            logger.error(f"Failed to connect to Volcano Engine: {e}")
            raise VolcanoClientError(f"Failed to connect: {e}")

    async def disconnect(self) -> None:
        """Close the WebSocket connection"""
        if self.connection:
            await self.connection.close()
            self.connection = None
            self.session_id = None
            logger.info("Disconnected from Volcano Engine")

    async def start_session(self) -> str:
        """
        Start a translation session

        Returns:
            Session ID

        Raises:
            VolcanoClientError: If not connected or session start fails
        """
        if not self.connection:
            raise VolcanoClientError("Not connected to Volcano Engine")

        self.session_id = str(uuid.uuid4())

        # Build start session request
        request = TranslateRequest()
        request.request_meta.SessionID = self.session_id
        request.event = Type.StartSession
        request.user.uid = "booth_client"
        request.user.did = "booth_client"

        # Configure audio formats
        request.source_audio.format = "wav"
        request.source_audio.rate = 16000
        request.source_audio.bits = 16
        request.source_audio.channel = 1

        request.target_audio.format = "ogg_opus"
        request.target_audio.rate = 24000

        # Configure translation parameters
        request.request.mode = self.config.mode
        request.request.source_language = self.config.source_language
        request.request.target_language = self.config.target_language

        # Send request
        await self.connection.send(request.SerializeToString())

        # Wait for response
        response = await self._receive_response()

        if response.event != Type.SessionStarted:
            error_msg = (
                response.response_meta.Message
                if hasattr(response.response_meta, "Message")
                else "Unknown error"
            )
            logger.error(f"Failed to start session: {error_msg} (logid={self.log_id})")
            raise VolcanoClientError(f"Failed to start session: {error_msg}")

        # Use our generated session_id (API may return empty)
        # If API returns a session_id, use it; otherwise keep ours
        if response.response_meta.SessionID:
            self.session_id = response.response_meta.SessionID

        logger.info(f"Session started (ID={self.session_id})")
        return self.session_id

    async def end_session(self) -> None:
        """
        End the current translation session

        Raises:
            VolcanoClientError: If not connected or no active session
        """
        if not self.connection:
            raise VolcanoClientError("Not connected to Volcano Engine")

        if not self.session_id:
            logger.warning("No active session to end")
            return

        # Build end session request
        request = TranslateRequest()
        request.request_meta.SessionID = self.session_id
        request.event = Type.FinishSession
        request.user.uid = "booth_client"
        request.user.did = "booth_client"

        # Send request
        await self.connection.send(request.SerializeToString())
        logger.info(f"Session ended (ID={self.session_id})")

        self.session_id = None

    async def send_audio_chunk(self, audio_data: bytes) -> None:
        """
        Send audio data for translation

        Args:
            audio_data: Raw audio bytes

        Raises:
            VolcanoClientError: If not connected or no active session
        """
        if not self.connection:
            raise VolcanoClientError("Not connected to Volcano Engine")

        if not self.session_id:
            raise VolcanoClientError("No active session")

        # Build task request
        request = TranslateRequest()
        request.request_meta.SessionID = self.session_id
        request.event = Type.TaskRequest
        request.user.uid = "booth_client"
        request.user.did = "booth_client"

        # Set audio data
        request.source_audio.format = "wav"
        request.source_audio.rate = 16000
        request.source_audio.bits = 16
        request.source_audio.channel = 1
        request.source_audio.binary_data = audio_data

        request.target_audio.format = "ogg_opus"
        request.target_audio.rate = 24000

        # Send request
        await self.connection.send(request.SerializeToString())

    async def _receive_response(self) -> TranslateResponse:
        """
        Receive and parse a response from the server

        Returns:
            Parsed TranslateResponse

        Raises:
            VolcanoClientError: If not connected
        """
        if not self.connection:
            raise VolcanoClientError("Not connected to Volcano Engine")

        response_data = await self.connection.recv()
        response = TranslateResponse()
        response.ParseFromString(response_data)

        return response

    async def __aenter__(self):
        """Async context manager entry"""
        await self.connect()
        return self

    async def __aexit__(self, exc_type, exc_val, exc_tb):
        """Async context manager exit"""
        await self.disconnect()
