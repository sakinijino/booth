#!/usr/bin/env python3
"""Booth - Real-time translation client (CLI mode)"""
import argparse
import asyncio
import logging
import signal
import sys
from pathlib import Path

# Ensure project root is in sys.path when run as a script
_ROOT = Path(__file__).resolve().parent.parent
if str(_ROOT) not in sys.path:
    sys.path.insert(0, str(_ROOT))

from src.config import CONFIG_PATH, Config, ConfigError
from src.translator import Translator, TranslatorError

# Configure logging
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s",
    handlers=[logging.StreamHandler(sys.stdout)],
)
logger = logging.getLogger(__name__)


class GracefulShutdown:
    """Handle graceful shutdown on SIGINT/SIGTERM"""

    def __init__(self):
        self.shutdown_requested = False

    def request_shutdown(self, signum, frame):
        """Request shutdown"""
        if not self.shutdown_requested:
            logger.info("\nShutdown requested... (press Ctrl+C again to force quit)")
            self.shutdown_requested = True
        else:
            logger.warning("Force quitting...")
            sys.exit(1)


async def run_translator(config: Config) -> int:
    """
    Run the translation pipeline

    Args:
        config: Application configuration
    """
    translator = Translator(config)
    shutdown_handler = GracefulShutdown()

    # Register signal handlers
    signal.signal(signal.SIGINT, shutdown_handler.request_shutdown)
    signal.signal(signal.SIGTERM, shutdown_handler.request_shutdown)

    try:
        logger.info("=" * 60)
        logger.info("Booth - Real-time Translation Client")
        logger.info("=" * 60)
        logger.info(f"Translation: {config.source_language} → {config.target_language}")
        logger.info(f"Mode: {config.mode}")
        logger.info("")
        logger.info("SETUP INSTRUCTIONS:")
        logger.info("  1. Set System Settings → Sound → Output to 'BlackHole 2ch'")
        logger.info("  2. Translation audio will play through your built-in speakers")
        logger.info("  3. Press Ctrl+C to stop")
        logger.info("=" * 60)

        # Start translator (includes device management)
        await translator.start()

        # Create three concurrent tasks
        capture_task = asyncio.create_task(translator._run_translation_loop())
        receive_task = asyncio.create_task(translator._receive_responses())
        play_task = asyncio.create_task(translator._play_audio_queue())

        # Wait for shutdown signal or task completion
        while not shutdown_handler.shutdown_requested:
            done, pending = await asyncio.wait(
                [capture_task, receive_task, play_task],
                timeout=0.1,
                return_when=asyncio.FIRST_COMPLETED,
            )
            if done:
                # One of the tasks completed (likely an error)
                break

        # Cancel tasks if still running
        for task in [capture_task, receive_task, play_task]:
            if not task.done():
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass

    except (ConfigError, TranslatorError) as e:
        logger.error(f"Translation error: {e}")
        return 1
    except Exception as e:
        logger.error(f"Unexpected error: {e}", exc_info=True)
        return 1
    finally:
        logger.info("\nStopping translator...")
        await translator.stop()
        logger.info("Translator stopped. Goodbye!")

    return 0


def main():
    """Main entry point"""
    parser = argparse.ArgumentParser(
        description="Booth - Real-time translation client for macOS",
        formatter_class=argparse.RawDescriptionHelpFormatter,
        epilog="""
Examples:
  # Use default config (~/.booth/config.json)
  %(prog)s

  # Specify config file explicitly
  %(prog)s --config /path/to/config.json

  # Override language direction
  %(prog)s --from en --to zh

  # Enable debug logging
  %(prog)s --debug
        """,
    )

    parser.add_argument(
        "--config",
        type=Path,
        default=CONFIG_PATH,
        help=f"Path to configuration file (default: {CONFIG_PATH})",
    )

    parser.add_argument(
        "--from", dest="source_lang", help="Source language code (e.g., en, zh)"
    )

    parser.add_argument(
        "--to", dest="target_lang", help="Target language code (e.g., en, zh)"
    )

    parser.add_argument("--debug", action="store_true", help="Enable debug logging")

    args = parser.parse_args()

    # Configure logging level
    if args.debug:
        logging.getLogger().setLevel(logging.DEBUG)

    try:
        # Load configuration
        logger.info(f"Loading configuration from {args.config}")
        config = Config.load(args.config)

        # Override language settings if provided
        if args.source_lang:
            config.source_language = args.source_lang
        if args.target_lang:
            config.target_language = args.target_lang

        # Run translator
        exit_code = asyncio.run(run_translator(config))
        sys.exit(exit_code or 0)

    except ConfigError as e:
        logger.error(f"Configuration error: {e}")
        logger.error(f"Please check your config file at {args.config}")
        sys.exit(1)
    except KeyboardInterrupt:
        logger.info("\nInterrupted by user")
        sys.exit(0)
    except Exception as e:
        logger.error(f"Fatal error: {e}", exc_info=True)
        sys.exit(1)


if __name__ == "__main__":
    main()
