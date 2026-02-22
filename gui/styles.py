"""Stylesheet definitions and font helpers for the GUI"""

from PySide6.QtGui import QFont


def font(size: int, weight: QFont.Weight = QFont.Weight.Normal) -> QFont:
    """Return a QFont at the given point size/weight using the system default family.

    Using QFont() with no family avoids Qt's alias-lookup cost that occurs when
    a named family (e.g. "SF Pro Text") is not found in the font database.
    """
    f = QFont()
    f.setPointSize(size)
    f.setWeight(weight)
    return f


# Main application stylesheet
APP_STYLE = """

/* ── Primary button (Start Translation) ─────────────────────────────── */

QPushButton#primaryButton {
    background-color: #007AFF;
    color: white;
    border: none;
    border-radius: 8px;
    padding: 10px 20px;
    font-size: 15px;
    font-weight: 600;
    min-height: 36px;
}
QPushButton#primaryButton:hover   { background-color: #0066DD; }
QPushButton#primaryButton:pressed { background-color: #0053C4; }
QPushButton#primaryButton:disabled {
    background-color: rgba(0, 122, 255, 0.32);
    color: rgba(255, 255, 255, 0.55);
}

/* ── Danger button (Stop Translation) ──────────────────────────────── */

QPushButton#dangerButton {
    background-color: transparent;
    color: #FF3B30;
    border: 1px solid rgba(255, 59, 48, 0.60);
    border-radius: 8px;
    padding: 8px 16px;
    font-size: 14px;
    font-weight: 500;
    min-height: 32px;
}
QPushButton#dangerButton:hover {
    background-color: rgba(255, 59, 48, 0.08);
    border-color: #FF3B30;
}
QPushButton#dangerButton:pressed { background-color: rgba(255, 59, 48, 0.18); }

/* ── Secondary button ───────────────────────────────────────────────── */

QPushButton#secondaryButton {
    background-color: rgba(128, 128, 128, 0.08);
    color: palette(text);
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 8px;
    padding: 8px 16px;
    font-size: 14px;
    min-height: 24px;
}
QPushButton#secondaryButton:hover {
    background-color: rgba(128, 128, 128, 0.14);
    border-color: rgba(128, 128, 128, 0.42);
}
QPushButton#secondaryButton:pressed { background-color: rgba(128, 128, 128, 0.22); }

/* ── Compact button (inline, e.g. "验证 API Key") ───────────────────── */

QPushButton#compactButton {
    background-color: rgba(128, 128, 128, 0.08);
    color: palette(text);
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 6px;
    padding: 4px 12px;
    font-size: 12px;
}
QPushButton#compactButton:hover {
    background-color: rgba(128, 128, 128, 0.14);
    border-color: rgba(128, 128, 128, 0.42);
}
QPushButton#compactButton:pressed { background-color: rgba(128, 128, 128, 0.22); }
QPushButton#compactButton:disabled {
    color: rgba(128, 128, 128, 0.42);
    border-color: rgba(128, 128, 128, 0.14);
}

/* ── Link / text button ─────────────────────────────────────────────── */

QPushButton#linkButton {
    background-color: transparent;
    color: #007AFF;
    border: none;
    padding: 4px 6px;
    font-size: 13px;
}
QPushButton#linkButton:hover   { color: #0066DD; }
QPushButton#linkButton:pressed { color: #0053C4; }

/* ── Circular swap button (⇄)
     Activate by adding:  swap_btn.setObjectName("swapButton")  ────── */

QPushButton#swapButton {
    font-size: 18px;
    background-color: transparent;
    color: rgba(128, 128, 128, 0.80);
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 18px;
}
QPushButton#swapButton:hover {
    background-color: rgba(128, 128, 128, 0.10);
    color: palette(text);
    border-color: rgba(128, 128, 128, 0.45);
}
QPushButton#swapButton:pressed { background-color: rgba(128, 128, 128, 0.20); }

/* ── Icon-only button (e.g. 👁 password toggle)
     Activate by adding:  btn.setObjectName("iconButton")  ──────────── */

QPushButton#iconButton {
    background-color: transparent;
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 7px;
    font-size: 14px;
}
QPushButton#iconButton:hover    { background-color: rgba(128, 128, 128, 0.10); }
QPushButton#iconButton:pressed  { background-color: rgba(128, 128, 128, 0.20); }
QPushButton#iconButton:checked  {
    background-color: rgba(0, 122, 255, 0.10);
    border-color: rgba(0, 122, 255, 0.35);
}

/* ── Status / banner frames ─────────────────────────────────────────── */

QFrame#statusBar {
    background-color: rgba(0, 122, 255, 0.07);
    border: 1px solid rgba(0, 122, 255, 0.14);
    border-radius: 8px;
}
QFrame#warningBanner {
    background-color: rgba(255, 204, 0, 0.10);
    border: 1px solid rgba(255, 204, 0, 0.28);
    border-radius: 8px;
}
QFrame#errorBanner {
    background-color: rgba(255, 59, 48, 0.06);
    border: 1px solid rgba(255, 59, 48, 0.16);
    border-radius: 10px;
}

/* ── Translation text area ──────────────────────────────────────────── */

QTextEdit#translationArea {
    background-color: transparent;
    border: none;
    padding: 4px 8px;
    selection-background-color: rgba(0, 122, 255, 0.22);
}

/* ── Input fields ───────────────────────────────────────────────────── */

QLineEdit {
    background-color: rgba(128, 128, 128, 0.06);
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 7px;
    padding: 6px 10px;
    font-size: 13px;
    min-height: 28px;
}
QLineEdit:hover { border-color: rgba(128, 128, 128, 0.42); }
QLineEdit:focus {
    background-color: rgba(0, 122, 255, 0.03);
    border: 2px solid #007AFF;
}
QLineEdit:disabled { color: rgba(128, 128, 128, 0.42); }

/* ── Combo boxes ────────────────────────────────────────────────────── */

QComboBox {
    background-color: rgba(128, 128, 128, 0.06);
    border: 1px solid rgba(128, 128, 128, 0.22);
    border-radius: 7px;
    padding: 5px 10px;
    font-size: 13px;
    min-height: 28px;
}
QComboBox:hover { border-color: rgba(128, 128, 128, 0.42); }
QComboBox:focus { border: 2px solid #007AFF; }
QComboBox::drop-down {
    subcontrol-origin: padding;
    subcontrol-position: right center;
    width: 20px;
    border: none;
}
QComboBox QAbstractItemView {
    selection-background-color: rgba(0, 122, 255, 0.15);
    selection-color: palette(text);
    outline: none;
}

/* ── Tab widget ─────────────────────────────────────────────────────── */

QTabWidget::pane { border: none; padding-top: 8px; }
QTabBar::tab {
    padding: 8px 16px;
    font-size: 13px;
    border: none;
    border-bottom: 2px solid transparent;
    margin-right: 2px;
    color: rgba(128, 128, 128, 0.75);
}
QTabBar::tab:selected {
    border-bottom-color: #007AFF;
    color: #007AFF;
    font-weight: 500;
}
QTabBar::tab:hover:!selected {
    color: palette(text);
    border-bottom-color: rgba(128, 128, 128, 0.28);
}

/* ── Checkboxes ─────────────────────────────────────────────────────── */

QCheckBox {
    font-size: 13px;
    spacing: 8px;
}
QCheckBox::indicator {
    width: 16px;
    height: 16px;
    border: 1px solid rgba(128, 128, 128, 0.45);
    border-radius: 4px;
    background-color: rgba(128, 128, 128, 0.05);
}
QCheckBox::indicator:hover {
    border-color: #007AFF;
    background-color: rgba(0, 122, 255, 0.05);
}
QCheckBox::indicator:checked {
    background-color: #007AFF;
    border-color: #007AFF;
}
QCheckBox::indicator:checked:hover { background-color: #0066DD; }

/* ── Progress bar ───────────────────────────────────────────────────── */

QProgressBar {
    border: none;
    border-radius: 3px;
    background-color: rgba(128, 128, 128, 0.15);
    max-height: 6px;
    font-size: 0px;   /* hide percentage text */
}
QProgressBar::chunk {
    background-color: #007AFF;
    border-radius: 3px;
}

/* ── Scrollbars ─────────────────────────────────────────────────────── */

QScrollBar:vertical {
    background: transparent;
    width: 8px;
    margin: 0;
}
QScrollBar::handle:vertical {
    background: rgba(128, 128, 128, 0.30);
    border-radius: 4px;
    min-height: 24px;
}
QScrollBar::handle:vertical:hover { background: rgba(128, 128, 128, 0.52); }
QScrollBar::add-line:vertical,
QScrollBar::sub-line:vertical,
QScrollBar::add-page:vertical,
QScrollBar::sub-page:vertical { background: transparent; height: 0; width: 0; }

QScrollBar:horizontal {
    background: transparent;
    height: 8px;
    margin: 0;
}
QScrollBar::handle:horizontal {
    background: rgba(128, 128, 128, 0.30);
    border-radius: 4px;
    min-width: 24px;
}
QScrollBar::handle:horizontal:hover { background: rgba(128, 128, 128, 0.52); }
QScrollBar::add-line:horizontal,
QScrollBar::sub-line:horizontal,
QScrollBar::add-page:horizontal,
QScrollBar::sub-page:horizontal { background: transparent; height: 0; width: 0; }

/* ── Toolbar (FloatingPanel) ────────────────────────────────────────── */

QToolBar {
    background-color: transparent;
    border: none;
    border-bottom: 1px solid rgba(128, 128, 128, 0.14);
    spacing: 4px;
    padding: 2px 6px;
}
QToolBar QToolButton {
    background-color: transparent;
    border: none;
    border-radius: 6px;
    padding: 4px 6px;
    font-size: 13px;
    color: rgba(128, 128, 128, 0.75);
}
QToolBar QToolButton:hover {
    background-color: rgba(128, 128, 128, 0.10);
    color: palette(text);
}
QToolBar QToolButton:pressed { background-color: rgba(128, 128, 128, 0.18); }
QToolBar QToolButton:checked {
    color: #007AFF;
    background-color: rgba(0, 122, 255, 0.10);
}

/* ── Separator ──────────────────────────────────────────────────────── */

QFrame#separator {
    background-color: rgba(128, 128, 128, 0.16);
    max-height: 1px;
    border: none;
}

/* ── Step indicators (Onboarding) ───────────────────────────────────── */

QLabel#stepIndicator       { font-size: 24px; color: rgba(128, 128, 128, 0.38); }
QLabel#stepIndicatorActive { font-size: 24px; color: #007AFF; }

"""
