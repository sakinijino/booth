#!/usr/bin/env python3
"""Booth - Real-time translation client (CLI mode)"""

import argparse
import asyncio
import logging
import signal
import subprocess
import sys
from pathlib import Path
from typing import Optional

# Ensure project root is in sys.path when run as a script
_ROOT = Path(__file__).resolve().parent.parent
if str(_ROOT) not in sys.path:
    sys.path.insert(0, str(_ROOT))

from src.audio_device_manager import AudioDeviceManager
from src.config import CONFIG_PATH, DEFAULT_MODE, SUPPORTED_LANGUAGES, Config, ConfigError
from src.translator import Translator, TranslatorError

# Configure logging
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s",
    handlers=[logging.StreamHandler(sys.stdout)],
)
logger = logging.getLogger(__name__)


def check_prerequisites() -> dict:
    """Check that required tools are installed.

    Returns:
        Dict with 'blackhole_installed' and 'switchaudio_installed' booleans
    """
    dm = AudioDeviceManager()
    return {
        "switchaudio_installed": dm.check_switchaudio_installed(),
        "blackhole_installed": dm.get_blackhole_device_id() is not None,
    }


def check_brew_and_tools(simulate_fresh: bool = False) -> dict:
    """Interactively check and install required tools (Brew, BlackHole, SwitchAudioSource).

    All three tools are required. If any is missing and the user declines installation,
    the program exits.

    Args:
        simulate_fresh: If True, always prompt for every tool (even if already installed).
            When a tool is already installed, skip the actual brew install and print a
            notice. Useful for testing the first-run onboarding flow end-to-end.

    Returns:
        Dict with 'blackhole_installed' and 'switchaudio_installed' booleans
    """
    dm = AudioDeviceManager()

    # Step 1: Homebrew (hard requirement — no simulation bypass)
    if not dm.check_brew_installed():
        print(
            "\n❌ Homebrew 未安装，Booth 无法继续。\n"
            "请先安装 Homebrew：https://brew.sh\n"
            '  /bin/bash -c "$(curl -fsSL https://raw.githubusercontent.com/Homebrew/install/HEAD/install.sh)"'
        )
        sys.exit(1)

    # Step 2: BlackHole (required)
    bh_installed = dm.get_blackhole_device_id() is not None
    if simulate_fresh or not bh_installed:
        print("\n⚠️  BlackHole 2ch 未安装。Booth 需要它来捕获系统音频。")
        try:
            answer = input("是否现在安装？[Y/n]: ").strip().lower()
        except (EOFError, KeyboardInterrupt):
            answer = "y"

        if answer in ("", "y", "yes"):
            if simulate_fresh and bh_installed:
                print("[simulate] BlackHole 实际已安装，跳过 brew install")
            else:
                print("正在安装 BlackHole 2ch...")
                result = subprocess.run(
                    ["brew", "install", "blackhole-2ch"],
                    capture_output=False,
                )
                if result.returncode != 0:
                    print("❌ BlackHole 安装失败，请手动安装：brew install blackhole-2ch")
                    sys.exit(1)
                if dm.get_blackhole_device_id() is None:
                    print("❌ BlackHole 安装后仍未检测到，请重启后再试")
                    sys.exit(1)
                print("✅ BlackHole 2ch 安装成功")
        else:
            print("❌ BlackHole 是必需组件，无法继续。")
            sys.exit(1)

    # Step 3: SwitchAudioSource (required)
    sa_installed = dm.check_switchaudio_installed()
    if simulate_fresh or not sa_installed:
        print("\n⚠️  SwitchAudioSource 未安装。Booth 需要它来自动切换音频输出。")
        try:
            answer = input("是否现在安装？[Y/n]: ").strip().lower()
        except (EOFError, KeyboardInterrupt):
            answer = "y"

        if answer in ("", "y", "yes"):
            if simulate_fresh and sa_installed:
                print("[simulate] SwitchAudioSource 实际已安装，跳过 brew install")
            else:
                print("正在安装 SwitchAudioSource...")
                result = subprocess.run(
                    ["brew", "install", "switchaudio-osx"],
                    capture_output=False,
                )
                if result.returncode != 0:
                    print("❌ SwitchAudioSource 安装失败，请手动安装：brew install switchaudio-osx")
                    sys.exit(1)
                if not dm.check_switchaudio_installed():
                    print("❌ SwitchAudioSource 安装后仍未检测到，请重启终端后再试")
                    sys.exit(1)
                print("✅ SwitchAudioSource 安装成功")
        else:
            print("❌ SwitchAudioSource 是必需组件，无法继续。")
            sys.exit(1)

    return {
        "blackhole_installed": True,
        "switchaudio_installed": True,
    }


def select_output_device(
    devices: list[str],
    current_device: str | None = None,
) -> Optional[str]:
    """Interactive device selection for CLI.

    Args:
        devices: List of available output device names
        current_device: Currently active system output device name

    Returns:
        Selected device name, or None if no valid devices
    """
    # Filter out BlackHole from choices
    choices = [d for d in devices if "BlackHole" not in d]

    if not choices:
        logger.warning("No output devices available (excluding BlackHole)")
        return None

    # Determine default choice index (1-based)
    default_idx = 1
    if current_device and current_device in choices:
        default_idx = choices.index(current_device) + 1

    print("\n  Available output devices:")
    for i, name in enumerate(choices, 1):
        marker = " (current)" if name == current_device else ""
        print(f"    [{i}] {name}{marker}")

    while True:
        try:
            raw = input(f"\n  Select output device [{default_idx}]: ").strip()
            if raw == "":
                return choices[default_idx - 1]
            idx = int(raw)
            if 1 <= idx <= len(choices):
                return choices[idx - 1]
            print(f"  Please enter a number between 1 and {len(choices)}")
        except ValueError:
            print(f"  Please enter a number between 1 and {len(choices)}")
        except (EOFError, KeyboardInterrupt):
            return choices[default_idx - 1]


def validate_language(code: str, label: str) -> None:
    """Validate that a language code is supported by the API.

    Args:
        code: Language code to validate (e.g. "en", "zh")
        label: Human-readable label for error messages (e.g. "source", "target")

    Raises:
        SystemExit: if the code is not in SUPPORTED_LANGUAGES
    """
    if code not in SUPPORTED_LANGUAGES:
        supported = ", ".join(f"{c} ({n})" for c, n in SUPPORTED_LANGUAGES.items())
        print(
            f"Error: unsupported {label} language '{code}'\nSupported languages: {supported}",
            file=sys.stderr,
        )
        sys.exit(1)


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
        logger.info(f"Translation: {config.source_language} -> {config.target_language}")
        logger.info(f"Mode: {DEFAULT_MODE}")
        if config.output_device_name:
            logger.info(f"Output: {config.output_device_name}")
        logger.info("=" * 60)

        # Start translator (includes device management)
        await translator.start()

        logger.info("Press Ctrl+C to stop")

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

    parser.add_argument("--from", dest="source_lang", help="Source language code (e.g., en, zh)")

    parser.add_argument("--to", dest="target_lang", help="Target language code (e.g., en, zh)")

    parser.add_argument("--debug", action="store_true", help="Enable debug logging")

    parser.add_argument(
        "--first-run",
        action="store_true",
        help="Re-run all prerequisite checks interactively",
    )
    parser.add_argument(
        "--simulate-fresh",
        dest="simulate_fresh",
        action="store_true",
        help=(
            "Simulate first-run flow: prompt for every tool even if installed,"
            " skip brew install when already present"
        ),
    )

    args = parser.parse_args()

    # Configure logging level
    if args.debug:
        logging.getLogger().setLevel(logging.DEBUG)

    try:
        # Load configuration
        logger.info(f"Loading configuration from {args.config}")
        config = Config.load(args.config)

        # Override language settings if provided, with validation
        if args.source_lang:
            validate_language(args.source_lang, "source")
            config.source_language = args.source_lang
        if args.target_lang:
            validate_language(args.target_lang, "target")
            config.target_language = args.target_lang

        # Check prerequisites
        prereqs = check_prerequisites()

        if (
            not prereqs["blackhole_installed"]
            or not prereqs["switchaudio_installed"]
            or args.first_run
        ):
            prereqs = check_brew_and_tools(simulate_fresh=args.simulate_fresh)

        # Interactive device selection (SwitchAudioSource required)
        dm = AudioDeviceManager()
        current_device = dm.get_current_system_output()
        available_devices = dm.list_output_devices()

        if available_devices:
            selected = select_output_device(available_devices, current_device=current_device)
            if selected:
                config.output_device_name = selected
                logger.info(f"Output device: {selected}")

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
