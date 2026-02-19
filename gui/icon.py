"""App icon generator — draws the Booth icon programmatically.

The design is a macOS-style rounded-square with a blue gradient background
and five white soundwave bars, matching the tray icon style.
"""

from PySide6.QtCore import Qt
from PySide6.QtGui import QColor, QIcon, QLinearGradient, QPainter, QPixmap


def create_app_icon(size: int = 512) -> QPixmap:
    """Return a square QPixmap at *size* × *size* logical pixels.

    Suitable for QApplication.setWindowIcon() and NSApplication.setApplicationIconImage_().
    """
    pixmap = QPixmap(size, size)
    pixmap.fill(QColor(0, 0, 0, 0))

    painter = QPainter(pixmap)
    painter.setRenderHint(QPainter.RenderHint.Antialiasing)
    painter.setPen(Qt.PenStyle.NoPen)

    # ── Background: blue rounded rectangle (macOS icon proportions) ──────────
    radius = size * 0.22
    gradient = QLinearGradient(0, 0, 0, size)
    gradient.setColorAt(0.0, QColor("#3395FF"))  # lighter blue at top
    gradient.setColorAt(1.0, QColor("#0055CC"))  # deeper blue at bottom
    painter.setBrush(gradient)
    painter.drawRoundedRect(0, 0, size, size, radius, radius)

    # ── Soundwave bars: 5 white vertical bars ────────────────────────────────
    painter.setBrush(QColor(255, 255, 255, 230))

    bar_heights_pct = [0.28, 0.48, 0.64, 0.48, 0.28]
    n = len(bar_heights_pct)
    bar_w = int(size * 0.09)
    gap = int(size * 0.045)
    total_w = n * bar_w + (n - 1) * gap
    start_x = (size - total_w) // 2
    center_y = size // 2
    corner = bar_w // 4

    for i, h_pct in enumerate(bar_heights_pct):
        h = int(size * h_pct)
        x = start_x + i * (bar_w + gap)
        y = center_y - h // 2
        painter.drawRoundedRect(x, y, bar_w, h, corner, corner)

    painter.end()
    return pixmap


def get_app_qicon(size: int = 512) -> QIcon:
    """Return a QIcon built from the app icon pixmap."""
    return QIcon(create_app_icon(size))
