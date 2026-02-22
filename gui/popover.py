"""Main popover window - simulates NSPopover behavior with a frameless window"""

import logging

from PySide6.QtCore import Qt, Signal
from PySide6.QtGui import QFont, QTextCursor
from PySide6.QtWidgets import (
    QComboBox,
    QFrame,
    QHBoxLayout,
    QLabel,
    QPushButton,
    QSlider,
    QStackedWidget,
    QTextEdit,
    QVBoxLayout,
    QWidget,
)

from gui.state import AppState, StateManager
from gui.styles import font
from src.config import SUPPORTED_LANGUAGES

logger = logging.getLogger(__name__)


class PopoverWindow(QWidget):
    """Main control panel window"""

    open_settings = Signal()
    open_floating_panel = Signal()
    start_requested = Signal()
    stop_requested = Signal()
    volume_changed = Signal(float)

    def __init__(self, state_manager: StateManager, parent=None):
        super().__init__(parent)
        self.state_manager = state_manager
        self._elapsed_seconds = 0

        self.setWindowTitle("Booth")
        self.setAttribute(Qt.WidgetAttribute.WA_TranslucentBackground, False)
        self.setMinimumWidth(320)

        # Main layout
        main_layout = QVBoxLayout(self)
        main_layout.setContentsMargins(16, 16, 16, 12)
        main_layout.setSpacing(12)

        # Stacked widget for idle/translating views
        self._stack = QStackedWidget()
        main_layout.addWidget(self._stack)

        # Idle view
        self._idle_view = self._build_idle_view()
        self._stack.addWidget(self._idle_view)

        # Translating view
        self._translating_view = self._build_translating_view()
        self._stack.addWidget(self._translating_view)

        # Error view
        self._error_view = self._build_error_view()
        self._stack.addWidget(self._error_view)

        # Bottom toolbar (shared)
        separator = QFrame()
        separator.setObjectName("separator")
        separator.setFrameShape(QFrame.Shape.HLine)
        separator.setFixedHeight(1)
        main_layout.addWidget(separator)

        bottom = QHBoxLayout()
        settings_btn = QPushButton("⚙ 设置")
        settings_btn.setObjectName("linkButton")
        settings_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        settings_btn.clicked.connect(self.open_settings.emit)
        bottom.addWidget(settings_btn)
        bottom.addStretch()
        version_label = QLabel("v1.0")
        version_label.setStyleSheet("color: rgba(128,128,128,0.6); font-size: 11px;")
        bottom.addWidget(version_label)
        main_layout.addLayout(bottom)

        # Connect state changes
        state_manager.state_changed.connect(self._on_state_changed)
        state_manager.translation_text.connect(self._on_translation_text)
        state_manager.error_occurred.connect(self._on_error)
        state_manager.warning_cleared.connect(self._on_warning_cleared)

        self._show_idle()

    def _build_idle_view(self) -> QWidget:
        widget = QWidget()
        layout = QVBoxLayout(widget)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(12)

        # Title
        title = QLabel("🌐 Booth")
        title.setFont(font(16, QFont.Weight.DemiBold))
        title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(title)

        # Language selector row
        lang_row = QHBoxLayout()

        self._source_lang = QComboBox()
        for code, name in SUPPORTED_LANGUAGES.items():
            self._source_lang.addItem(name, code)
        idx = self._source_lang.findData(self.state_manager.config.source_language)
        if idx >= 0:
            self._source_lang.setCurrentIndex(idx)
        self._source_lang.setMinimumWidth(100)

        swap_btn = QPushButton("⇄")
        swap_btn.setFixedSize(36, 36)
        swap_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        swap_btn.setStyleSheet(
            "font-size: 18px; border: 1px solid rgba(128,128,128,0.3); border-radius: 18px;"
        )
        swap_btn.clicked.connect(self._swap_languages)

        self._target_lang = QComboBox()
        for code, name in SUPPORTED_LANGUAGES.items():
            self._target_lang.addItem(name, code)
        idx = self._target_lang.findData(self.state_manager.config.target_language)
        if idx >= 0:
            self._target_lang.setCurrentIndex(idx)
        self._target_lang.setMinimumWidth(100)

        lang_row.addWidget(self._source_lang)
        lang_row.addWidget(swap_btn)
        lang_row.addWidget(self._target_lang)
        layout.addLayout(lang_row)

        # Output device selector
        device_row = QHBoxLayout()
        device_icon = QLabel("🔊")
        device_icon.setFixedWidth(20)
        device_row.addWidget(device_icon)

        self._output_device = QComboBox()
        self._output_device.setMinimumWidth(200)
        self._refresh_output_devices()
        device_row.addWidget(self._output_device)
        layout.addLayout(device_row)

        # Start button
        self._start_btn = QPushButton("▶  开始翻译")
        self._start_btn.setObjectName("primaryButton")
        self._start_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._start_btn.clicked.connect(self._on_start_clicked)
        layout.addWidget(self._start_btn)

        return widget

    def _build_translating_view(self) -> QWidget:
        widget = QWidget()
        layout = QVBoxLayout(widget)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(8)

        # Status bar
        status_frame = QFrame()
        status_frame.setObjectName("statusBar")
        status_layout = QHBoxLayout(status_frame)
        status_layout.setContentsMargins(10, 6, 10, 6)

        self._status_dot = QLabel("🔵")
        self._status_dot.setFixedWidth(20)
        status_layout.addWidget(self._status_dot)

        self._status_label = QLabel("翻译中")
        self._status_label.setFont(font(12, QFont.Weight.Medium))
        status_layout.addWidget(self._status_label)

        status_layout.addStretch()

        self._elapsed_label = QLabel("00:00")
        self._elapsed_label.setStyleSheet("color: rgba(128,128,128,0.8); font-size: 12px;")
        status_layout.addWidget(self._elapsed_label)
        layout.addWidget(status_frame)

        # Warning banner (hidden by default)
        self._warning_banner = QFrame()
        self._warning_banner.setObjectName("warningBanner")
        warn_layout = QHBoxLayout(self._warning_banner)
        warn_layout.setContentsMargins(8, 6, 8, 6)
        self._warning_label = QLabel()
        self._warning_label.setWordWrap(True)
        self._warning_label.setStyleSheet("font-size: 12px;")
        warn_layout.addWidget(self._warning_label)
        self._warning_banner.hide()
        layout.addWidget(self._warning_banner)

        # Translation text area
        self._translation_area = QTextEdit()
        self._translation_area.setObjectName("translationArea")
        self._translation_area.setReadOnly(True)
        self._translation_area.setMinimumHeight(200)
        self._translation_area.setFont(font(13))
        layout.addWidget(self._translation_area)

        # Volume row
        volume_row = QHBoxLayout()
        volume_label = QLabel("音量")
        volume_label.setFixedWidth(36)
        volume_row.addWidget(volume_label)

        self._volume_slider = QSlider(Qt.Orientation.Horizontal)
        self._volume_slider.setRange(0, 150)
        self._volume_slider.setSingleStep(5)
        self._volume_slider.setPageStep(10)
        self._volume_slider.setValue(100)
        volume_row.addWidget(self._volume_slider)

        self._volume_pct_label = QLabel("100%")
        self._volume_pct_label.setFixedWidth(38)
        self._volume_pct_label.setAlignment(
            Qt.AlignmentFlag.AlignRight | Qt.AlignmentFlag.AlignVCenter
        )
        volume_row.addWidget(self._volume_pct_label)

        self._volume_slider.valueChanged.connect(self._on_volume_changed)
        layout.addLayout(volume_row)

        # Bottom buttons
        btn_row = QHBoxLayout()
        popup_btn = QPushButton("📌 弹出窗口")
        popup_btn.setObjectName("secondaryButton")
        popup_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        popup_btn.clicked.connect(self._on_popup_clicked)
        btn_row.addWidget(popup_btn)

        btn_row.addStretch()

        stop_btn = QPushButton("■ 停止翻译")
        stop_btn.setObjectName("dangerButton")
        stop_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        stop_btn.clicked.connect(self._on_stop_clicked)
        btn_row.addWidget(stop_btn)
        layout.addLayout(btn_row)

        return widget

    def _build_error_view(self) -> QWidget:
        widget = QWidget()
        layout = QVBoxLayout(widget)
        layout.setContentsMargins(0, 0, 0, 0)
        layout.setSpacing(12)

        # Error icon and text
        error_frame = QFrame()
        error_frame.setObjectName("errorBanner")
        error_layout = QVBoxLayout(error_frame)

        self._error_icon = QLabel("❌")
        self._error_icon.setFont(font(28))
        self._error_icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        error_layout.addWidget(self._error_icon)

        self._error_title = QLabel("错误")
        self._error_title.setFont(font(15, QFont.Weight.DemiBold))
        self._error_title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._error_title.setWordWrap(True)
        error_layout.addWidget(self._error_title)

        self._error_detail = QLabel()
        self._error_detail.setWordWrap(True)
        self._error_detail.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._error_detail.setStyleSheet("color: rgba(128,128,128,0.8); font-size: 12px;")
        error_layout.addWidget(self._error_detail)

        layout.addWidget(error_frame)

        # Action buttons
        btn_row = QHBoxLayout()
        retry_btn = QPushButton("重试")
        retry_btn.setObjectName("primaryButton")
        retry_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        retry_btn.clicked.connect(self._on_start_clicked)
        btn_row.addWidget(retry_btn)

        settings_btn = QPushButton("检查设置")
        settings_btn.setObjectName("secondaryButton")
        settings_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        settings_btn.clicked.connect(self.open_settings.emit)
        btn_row.addWidget(settings_btn)
        layout.addLayout(btn_row)

        cancel_btn = QPushButton("取消")
        cancel_btn.setObjectName("linkButton")
        cancel_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        cancel_btn.clicked.connect(lambda: self._show_idle())
        cancel_btn.setFixedHeight(30)
        layout.addWidget(cancel_btn, alignment=Qt.AlignmentFlag.AlignCenter)

        return widget

    def _swap_languages(self):
        src_idx = self._source_lang.currentIndex()
        tgt_idx = self._target_lang.currentIndex()
        self._source_lang.setCurrentIndex(tgt_idx)
        self._target_lang.setCurrentIndex(src_idx)

    def _refresh_output_devices(self):
        """Populate output device dropdown via SwitchAudioSource"""
        self._output_device.clear()
        try:
            from gui.translator_bridge import TranslatorBridge

            bridge = TranslatorBridge()
            devices = bridge.list_output_devices()
            current = bridge.get_current_system_output()
            saved = self.state_manager.config.output_device_name

            select_idx = 0
            for i, name in enumerate(devices):
                if "BlackHole" in name:
                    continue
                self._output_device.addItem(name)
                # Prefer saved config, then current system output
                if saved and name == saved:
                    select_idx = self._output_device.count() - 1
                elif not saved and name == current:
                    select_idx = self._output_device.count() - 1

            if self._output_device.count() > 0:
                self._output_device.setCurrentIndex(select_idx)
        except Exception as e:
            logger.warning(f"Failed to enumerate output devices: {e}")

    def _on_start_clicked(self):
        # Update config with current selections
        self.state_manager.config.source_language = self._source_lang.currentData()
        self.state_manager.config.target_language = self._target_lang.currentData()
        if self._output_device.currentText():
            self.state_manager.config.output_device_name = self._output_device.currentText()
        self._start_btn.setEnabled(False)
        self._start_btn.setText("连接中...")
        self.start_requested.emit()

    def _on_volume_changed(self, value: int):
        self._volume_pct_label.setText(f"{value}%")
        self.volume_changed.emit(value / 100.0)

    def _on_stop_clicked(self):
        self.stop_requested.emit()

    def _on_popup_clicked(self):
        self.open_floating_panel.emit()
        self.hide()

    def _on_state_changed(self, state: AppState):
        if state == AppState.IDLE:
            self._show_idle()
        elif state == AppState.CONNECTING:
            self._start_btn.setEnabled(False)
            self._start_btn.setText("连接中...")
        elif state == AppState.TRANSLATING:
            self._show_translating()
        elif state == AppState.WARNING:
            self._status_dot.setText("⚠️")
            self._status_label.setText("连接警告")
        elif state == AppState.ERROR:
            pass  # Error view is shown via _on_error

    def _on_translation_text(self, source: str, translated: str):
        config = self.state_manager.config
        cursor = self._translation_area.textCursor()
        cursor.movePosition(QTextCursor.MoveOperation.End)

        # Add separator between entries; characterCount() == 1 means the document
        # only has the empty paragraph terminator — skip the separator.
        if self._translation_area.document().characterCount() > 1:
            cursor.insertHtml(
                "<br><hr style='border: none; border-top: 1px solid rgba(128,128,128,0.2);'><br>"
            )

        if source and config.show_source_text:
            cursor.insertHtml(
                f"<p style='color: gray; font-size: {config.font_size - 2}px;'>{source}</p>"
            )

        cursor.insertHtml(
            f"<p style='font-size: {config.font_size}px; font-weight: 500;'>{translated}</p>"
        )
        self._translation_area.setTextCursor(cursor)

        if config.auto_scroll:
            self._translation_area.verticalScrollBar().setValue(
                self._translation_area.verticalScrollBar().maximum()
            )

    def _on_error(self, title: str, detail: str):
        self._error_title.setText(title)
        self._error_detail.setText(detail)
        self._stack.setCurrentWidget(self._error_view)
        self.setFixedHeight(self.sizeHint().height())

    def _on_warning_cleared(self):
        self._warning_banner.hide()
        self._status_dot.setText("🔵")
        self._status_label.setText("翻译中")

    def _show_idle(self):
        self._start_btn.setEnabled(True)
        self._start_btn.setText("▶  开始翻译")
        self._stack.setCurrentWidget(self._idle_view)
        self.setFixedHeight(self.sizeHint().height())

    def _show_translating(self):
        self._translation_area.clear()
        self._warning_banner.hide()
        self._status_dot.setText("🔵")
        self._status_label.setText("翻译中")
        self._elapsed_label.setText("00:00")
        self._volume_slider.setValue(100)
        self._stack.setCurrentWidget(self._translating_view)
        self.setFixedHeight(min(420, self.sizeHint().height()))

    def update_elapsed(self, seconds: int):
        self._elapsed_seconds = seconds
        m, s = divmod(seconds, 60)
        self._elapsed_label.setText(f"{m:02d}:{s:02d}")

    def show_warning(self, message: str):
        self._warning_label.setText(f"⚠️ {message}")
        self._warning_banner.show()
        self._status_dot.setText("⚠️")
        self._status_label.setText("连接警告")
