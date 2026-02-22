#!/usr/bin/env python3
"""Booth - macOS GUI Application Entry Point

Uses PySide6 + qasync to bridge Qt event loop with asyncio,
enabling the existing async translation pipeline to run
alongside the GUI without blocking.
"""

import asyncio
import logging
import sys

import qasync
from PySide6.QtCore import QEvent, Signal
from PySide6.QtWidgets import QApplication

from gui.controller import BoothApp
from gui.icon import create_app_icon, get_app_qicon

# Configure logging
logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s - %(name)s - %(levelname)s - %(message)s",
    handlers=[logging.StreamHandler(sys.stdout)],
)
logger = logging.getLogger(__name__)


class RTApplication(QApplication):
    """QApplication subclass that emits a signal when the Dock icon is clicked."""

    reopen = Signal()

    def event(self, e):
        if e.type() == QEvent.Type.ApplicationActivate:
            self.reopen.emit()
        return super().event(e)


def _setup_macos_app(app: QApplication) -> None:
    """Configure macOS-specific app identity.

    Must be called AFTER QApplication() because Qt's initializer calls
    [NSApplication sharedApplication] and resets the activation policy to
    Regular — we need to override it afterwards.
    """
    try:
        from AppKit import (  # type: ignore[import-not-found]
            NSApplication,
            NSApplicationActivationPolicyRegular,
            NSImage,
        )
        from Foundation import NSBundle, NSData  # type: ignore[import-not-found]
        from PySide6.QtCore import QBuffer

        ns_app = NSApplication.sharedApplication()

        # Regular mode: show Dock icon and standard app menu bar
        ns_app.setActivationPolicy_(NSApplicationActivationPolicyRegular)

        # Fix the app name shown in the menu bar (otherwise shows "python3")
        info = NSBundle.mainBundle().infoDictionary()
        info["CFBundleName"] = "Booth"
        info["CFBundleDisplayName"] = "Booth"

        # Set the app icon so it appears correctly in Dock / Force Quit / Activity Monitor
        pixmap = create_app_icon(512)
        buf = QBuffer()
        buf.open(QBuffer.OpenModeFlag.WriteOnly)
        pixmap.save(buf, "PNG")
        png_bytes = bytes(buf.data())  # type: ignore[call-overload]
        ns_data = NSData.dataWithBytes_length_(png_bytes, len(png_bytes))
        ns_image = NSImage.alloc().initWithData_(ns_data)
        ns_app.setApplicationIconImage_(ns_image)

    except ImportError:
        logger.debug("pyobjc not available – app will show in Dock as 'python3'")
    except Exception as e:
        logger.debug(f"macOS app setup failed: {e}")


def main():
    """Launch the GUI application with qasync event loop integration"""

    # Parse optional --debug flag
    if "--debug" in sys.argv:
        logging.getLogger().setLevel(logging.DEBUG)
        sys.argv.remove("--debug")

    # Parse optional --first-run / --simulate-fresh flags
    first_run = "--first-run" in sys.argv
    simulate_fresh = "--simulate-fresh" in sys.argv
    for flag in ["--first-run", "--simulate-fresh"]:
        if flag in sys.argv:
            sys.argv.remove(flag)

    if first_run:
        from gui.state import AppConfig

        cfg = AppConfig.load()
        cfg.onboarding_completed = False
        cfg.save()

    if simulate_fresh:
        import os as _os

        _os.environ["BOOTH_SIMULATE_FRESH"] = "1"

    # Create Qt application first (use RTApplication for Dock icon click handling)
    app = RTApplication(sys.argv)
    app.setApplicationName("Booth")
    app.setOrganizationName("Booth")

    # Set app icon for Qt (affects any Qt-managed window title bars and Dock)
    app.setWindowIcon(get_app_qicon())

    # Apply macOS-specific configuration AFTER QApplication is ready
    _setup_macos_app(app)

    # Create qasync event loop - bridges Qt and asyncio
    loop = qasync.QEventLoop(app)
    asyncio.set_event_loop(loop)

    # Create and setup the main app controller
    rt_app = BoothApp()
    rt_app.setup(app)
    app.reopen.connect(rt_app.show_main_window)  # Dock icon click → show window

    # Run the combined Qt + asyncio event loop
    logger.info("Booth GUI started")
    with loop:
        loop.run_forever()


if __name__ == "__main__":
    main()
