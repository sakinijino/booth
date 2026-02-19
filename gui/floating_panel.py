"""Floating translation panel - detached window for translation text"""

import logging

from PySide6.QtCore import QSettings, Qt
from PySide6.QtGui import QAction, QTextCursor
from PySide6.QtWidgets import (
    QComboBox,
    QFrame,
    QHBoxLayout,
    QLabel,
    QMainWindow,
    QPushButton,
    QTextEdit,
    QToolBar,
    QVBoxLayout,
    QWidget,
)

from gui.state import StateManager
from gui.styles import font

logger = logging.getLogger(__name__)


class FloatingPanel(QMainWindow):
    """Floating translation panel for persistent text display"""

    def __init__(self, state_manager: StateManager, parent=None):
        super().__init__(parent)
        self.state_manager = state_manager
        self._is_pinned = False
        self._auto_scroll = True
        self._word_count = 0
        self._font_size = state_manager.config.font_size

        self.setWindowTitle("Booth")
        self.setMinimumSize(300, 200)
        self.resize(400, 500)

        # Restore window geometry
        settings = QSettings("Booth", "FloatingPanel")
        geometry = settings.value("geometry")
        if geometry:
            self.restoreGeometry(geometry)

        self._setup_ui()
        self._setup_toolbar()

        # Connect signals
        state_manager.translation_text.connect(self._on_translation_text)
        state_manager.state_changed.connect(self._on_state_changed)

    def _setup_toolbar(self):
        toolbar = QToolBar()
        toolbar.setMovable(False)
        toolbar.setFloatable(False)

        # Pin button
        self._pin_action = QAction("📌", self)
        self._pin_action.setCheckable(True)
        self._pin_action.setToolTip("窗口置顶")
        self._pin_action.toggled.connect(self._toggle_pin)
        toolbar.addAction(self._pin_action)

        toolbar.addSeparator()

        # Font size selector
        font_label = QAction("Aa", self)
        font_label.setEnabled(False)
        toolbar.addAction(font_label)

        self._font_combo = QComboBox()
        for size in [12, 14, 16, 18, 20]:
            self._font_combo.addItem(f"{size}pt", size)
        idx = self._font_combo.findData(self._font_size)
        if idx >= 0:
            self._font_combo.setCurrentIndex(idx)
        self._font_combo.currentIndexChanged.connect(self._on_font_changed)
        toolbar.addWidget(self._font_combo)

        self.addToolBar(toolbar)

    def _setup_ui(self):
        central = QWidget()
        self.setCentralWidget(central)
        layout = QVBoxLayout(central)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(0)

        # Translation text area
        self._text_area = QTextEdit()
        self._text_area.setReadOnly(True)
        self._text_area.setFont(font(self._font_size))
        self._text_area.setStyleSheet("QTextEdit { border: none; padding: 12px; }")
        self._text_area.verticalScrollBar().valueChanged.connect(self._on_scroll)
        layout.addWidget(self._text_area)

        # "Back to latest" button (hidden initially)
        self._scroll_btn = QPushButton("↓ 回到最新")
        self._scroll_btn.setObjectName("secondaryButton")
        self._scroll_btn.setFixedHeight(28)
        self._scroll_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._scroll_btn.clicked.connect(self._scroll_to_bottom)
        self._scroll_btn.hide()
        layout.addWidget(self._scroll_btn)

        # Status bar
        status_frame = QFrame()
        status_frame.setStyleSheet(
            "QFrame { background-color: palette(window);"
            " border-top: 1px solid rgba(128,128,128,0.2); padding: 4px 12px; }"
        )
        status_layout = QHBoxLayout(status_frame)
        status_layout.setContentsMargins(12, 4, 12, 4)

        self._status_label = QLabel("🔵 翻译中")
        self._status_label.setStyleSheet("font-size: 12px;")
        status_layout.addWidget(self._status_label)

        status_layout.addStretch()

        self._elapsed_label = QLabel("00:00")
        self._elapsed_label.setStyleSheet(
            "color: rgba(128,128,128,0.8); font-size: 12px;"
        )
        status_layout.addWidget(self._elapsed_label)

        self._word_label = QLabel("共 0 字")
        self._word_label.setStyleSheet(
            "color: rgba(128,128,128,0.8); font-size: 12px; margin-left: 12px;"
        )
        status_layout.addWidget(self._word_label)

        layout.addWidget(status_frame)

    def _toggle_pin(self, checked: bool):
        self._is_pinned = checked
        if checked:
            self.setWindowFlags(self.windowFlags() | Qt.WindowType.WindowStaysOnTopHint)
        else:
            self.setWindowFlags(
                self.windowFlags() & ~Qt.WindowType.WindowStaysOnTopHint
            )
        self.show()  # Need to re-show after changing window flags

    def _on_font_changed(self, index: int):
        size = self._font_combo.currentData()
        if size:
            self._font_size = size
            self._text_area.setFont(font(size))
            self.state_manager.config.font_size = size

    def _on_scroll(self, value: int):
        sb = self._text_area.verticalScrollBar()
        at_bottom = value >= sb.maximum() - 10
        if at_bottom:
            self._auto_scroll = True
            self._scroll_btn.hide()
        else:
            self._auto_scroll = False
            self._scroll_btn.show()

    def _scroll_to_bottom(self):
        self._auto_scroll = True
        self._scroll_btn.hide()
        sb = self._text_area.verticalScrollBar()
        sb.setValue(sb.maximum())

    def _on_translation_text(self, source: str, translated: str):
        cursor = self._text_area.textCursor()
        cursor.movePosition(QTextCursor.MoveOperation.End)

        config = self.state_manager.config

        # characterCount() == 1 means the document only has the empty paragraph
        # terminator — no real content yet, so skip the separator.
        if self._text_area.document().characterCount() > 1:
            cursor.insertHtml(
                "<br><hr style='border: none; border-top: 1px solid rgba(128,128,128,0.2);'><br>"
            )

        if source and config.show_source_text:
            cursor.insertHtml(
                f"<p style='color: gray; font-size: {self._font_size - 2}px;'>{source}</p>"
            )
        cursor.insertHtml(
            f"<p style='font-size: {self._font_size}px; font-weight: 500;'>{translated}</p>"
        )
        self._text_area.setTextCursor(cursor)

        self._word_count += len(translated)
        self._word_label.setText(f"共 {self._word_count} 字")

        if self._auto_scroll:
            sb = self._text_area.verticalScrollBar()
            sb.setValue(sb.maximum())

    def _on_state_changed(self, state):
        from gui.state import AppState

        if state == AppState.TRANSLATING:
            self._status_label.setText("🔵 翻译中")
        elif state == AppState.IDLE:
            self._status_label.setText("⏹ 已停止")
        elif state == AppState.WARNING:
            self._status_label.setText("⚠️ 连接警告")

    def update_elapsed(self, seconds: int):
        m, s = divmod(seconds, 60)
        self._elapsed_label.setText(f"{m:02d}:{s:02d}")

    def clear_content(self):
        self._text_area.clear()
        self._word_count = 0
        self._word_label.setText("共 0 字")

    def closeEvent(self, event):
        """Save geometry on close, but don't stop translation"""
        settings = QSettings("Booth", "FloatingPanel")
        settings.setValue("geometry", self.saveGeometry())
        event.accept()
