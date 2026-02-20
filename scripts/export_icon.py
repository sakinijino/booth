#!/usr/bin/env python3
"""Generate Booth.icns from the app icon code.

Usage:
    uv run python scripts/export_icon.py [output.icns]
"""

import os
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from PySide6.QtWidgets import QApplication

app = QApplication.instance() or QApplication(sys.argv)

from gui.icon import create_app_icon  # noqa: E402 — needs QApplication first

output = Path(sys.argv[1]) if len(sys.argv) > 1 else ROOT / "AppIcon.icns"

# iconutil expects an .iconset directory with these specific filenames
SIZES = [16, 32, 128, 256, 512]

with tempfile.TemporaryDirectory() as tmp:
    iconset = Path(tmp) / "AppIcon.iconset"
    iconset.mkdir()

    for size in SIZES:
        pixmap = create_app_icon(size)
        pixmap.save(str(iconset / f"icon_{size}x{size}.png"), "PNG")
        # @2x (Retina)
        pixmap2x = create_app_icon(size * 2)
        pixmap2x.save(str(iconset / f"icon_{size}x{size}@2x.png"), "PNG")

    ret = os.system(f"iconutil --convert icns --output '{output}' '{iconset}'")
    if ret != 0:
        print("❌ iconutil failed", file=sys.stderr)
        sys.exit(1)

print(f"✅ Icon saved to {output}")
