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


# Main application stylesheet - uses system colors where possible
APP_STYLE = """

/* Primary action button (Start Translation) */
QPushButton#primaryButton {
    background-color: #007AFF;
    color: white;
    border: none;
    border-radius: 8px;
    padding: 10px 20px;
    font-size: 15px;
    font-weight: 500;
    min-height: 36px;
}
QPushButton#primaryButton:hover {
    background-color: #0066DD;
}
QPushButton#primaryButton:pressed {
    background-color: #0055CC;
}
QPushButton#primaryButton:disabled {
    background-color: #B0B0B0;
}

/* Danger button (Stop Translation) */
QPushButton#dangerButton {
    background-color: transparent;
    color: #FF3B30;
    border: 1px solid #FF3B30;
    border-radius: 8px;
    padding: 8px 16px;
    font-size: 14px;
    min-height: 32px;
}
QPushButton#dangerButton:hover {
    background-color: rgba(255, 59, 48, 0.1);
}

/* Secondary button */
QPushButton#secondaryButton {
    background-color: rgba(128, 128, 128, 0.1);
    color: palette(text);
    border: 1px solid rgba(128, 128, 128, 0.3);
    border-radius: 8px;
    padding: 8px 16px;
    font-size: 14px;
    min-height: 32px;
}
QPushButton#secondaryButton:hover {
    background-color: rgba(128, 128, 128, 0.2);
}

/* Link button */
QPushButton#linkButton {
    background-color: transparent;
    color: #007AFF;
    border: none;
    padding: 4px;
    font-size: 13px;
    text-decoration: underline;
}

/* Status bar */
QFrame#statusBar {
    background-color: rgba(0, 122, 255, 0.08);
    border-radius: 6px;
    padding: 6px 10px;
}

/* Warning banner */
QFrame#warningBanner {
    background-color: rgba(255, 204, 0, 0.15);
    border: 1px solid rgba(255, 204, 0, 0.3);
    border-radius: 6px;
    padding: 8px;
}

/* Error banner */
QFrame#errorBanner {
    background-color: rgba(255, 59, 48, 0.08);
    border-radius: 8px;
    padding: 12px;
}

/* Translation text area */
QTextEdit#translationArea {
    background-color: transparent;
    border: none;
    padding: 8px;
}

/* Settings input fields */
QLineEdit {
    border: 1px solid rgba(128, 128, 128, 0.3);
    border-radius: 6px;
    padding: 6px 10px;
    font-size: 13px;
    min-height: 28px;
}
QLineEdit:focus {
    border-color: #007AFF;
}

/* Combo boxes */
QComboBox {
    border: 1px solid rgba(128, 128, 128, 0.3);
    border-radius: 6px;
    padding: 6px 10px;
    font-size: 13px;
    min-height: 28px;
}

/* Tab widget */
QTabWidget::pane {
    border: none;
    padding-top: 8px;
}
QTabBar::tab {
    padding: 8px 16px;
    font-size: 13px;
    border: none;
    border-bottom: 2px solid transparent;
    margin-right: 4px;
}
QTabBar::tab:selected {
    border-bottom-color: #007AFF;
    color: #007AFF;
}

/* Separator line */
QFrame#separator {
    background-color: rgba(128, 128, 128, 0.2);
    max-height: 1px;
}

/* Onboarding step indicator */
QLabel#stepIndicator {
    font-size: 24px;
    color: rgba(128, 128, 128, 0.5);
}
QLabel#stepIndicatorActive {
    font-size: 24px;
    color: #007AFF;
}
"""
