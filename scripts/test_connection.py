#!/usr/bin/env python3
"""Simple test script to verify connection to Volcano Engine API"""

import asyncio
import logging
import sys
from pathlib import Path

# Ensure project root is in sys.path when run as a script
_ROOT = Path(__file__).resolve().parent.parent
if str(_ROOT) not in sys.path:
    sys.path.insert(0, str(_ROOT))

from src.config import CONFIG_PATH, Config, ConfigError
from src.volcano_client import VolcanoClient, VolcanoClientError

# Configure logging
logging.basicConfig(
    level=logging.INFO, format="%(asctime)s - %(name)s - %(levelname)s - %(message)s"
)
logger = logging.getLogger(__name__)


async def test_connection():
    """Test basic connection and session management"""
    try:
        # Load configuration
        config_path = CONFIG_PATH
        logger.info(f"Loading configuration from {config_path}")
        config = Config.load(config_path)
        logger.info("Configuration loaded successfully")
        logger.info(f"  - WebSocket URL: {config.ws_url}")
        logger.info(
            f"  - App Key: {config.app_key[:10]}..."
            if config.app_key
            else "  - App Key: MISSING"
        )
        logger.info(
            f"  - Access Key: {config.access_key[:10]}..."
            if config.access_key
            else "  - Access Key: MISSING"
        )
        logger.info(f"  - Resource ID: {config.resource_id}")
        logger.info(f"  - Source language: {config.source_language}")
        logger.info(f"  - Target language: {config.target_language}")
        logger.info(f"  - Mode: {config.mode}")

        # Test connection
        logger.info("\nConnecting to Volcano Engine...")
        async with VolcanoClient(config) as client:
            logger.info(f"Connected successfully (log_id={client.log_id})")

            # Test session start
            logger.info("\nStarting translation session...")
            session_id = await client.start_session()
            logger.info(f"Session started successfully (session_id={session_id})")

            # Test session end
            logger.info("\nEnding translation session...")
            await client.end_session()
            logger.info("Session ended successfully")

        logger.info("\nConnection test completed successfully!")
        return True

    except ConfigError as e:
        logger.error(f"Configuration error: {e}")
        return False
    except VolcanoClientError as e:
        logger.error(f"Volcano client error: {e}")
        return False
    except Exception as e:
        logger.error(f"Unexpected error: {e}", exc_info=True)
        return False


if __name__ == "__main__":
    logger.info("=" * 60)
    logger.info("Volcano Engine API Connection Test")
    logger.info("=" * 60)

    success = asyncio.run(test_connection())

    logger.info("=" * 60)
    if success:
        logger.info("All tests passed")
    else:
        logger.error("Tests failed")
    logger.info("=" * 60)
