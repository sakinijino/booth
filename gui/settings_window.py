"""Settings window with tabbed interface"""

import asyncio
import logging

import sounddevice as sd
from PySide6.QtCore import Qt
from PySide6.QtGui import QFont
from PySide6.QtWidgets import (
    QCheckBox,
    QComboBox,
    QDialog,
    QFormLayout,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QPushButton,
    QTabWidget,
    QVBoxLayout,
    QWidget,
)

from gui.state import StateManager
from gui.styles import font
from src.config import SUPPORTED_LANGUAGES

logger = logging.getLogger(__name__)


class SettingsWindow(QDialog):
    """Settings dialog with tabs"""

    def __init__(self, state_manager: StateManager, parent=None):
        super().__init__(parent)
        self.state_manager = state_manager

        self.setWindowTitle("设置")
        self.setFixedSize(520, 420)
        self.setWindowFlags(self.windowFlags() & ~Qt.WindowType.WindowContextHelpButtonHint)

        layout = QVBoxLayout(self)
        layout.setContentsMargins(0, 0, 0, 0)

        # Tab widget
        tabs = QTabWidget()
        tabs.addTab(self._build_general_tab(), "通用")
        tabs.addTab(self._build_api_tab(), "API 配置")
        tabs.addTab(self._build_audio_tab(), "音频")
        tabs.addTab(self._build_about_tab(), "关于")
        layout.addWidget(tabs)

    def _build_general_tab(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(16)

        # Language preferences
        lang_label = QLabel("默认语言")
        lang_label.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(lang_label)

        form = QFormLayout()
        form.setSpacing(8)

        self._source_lang = QComboBox()
        for code, name in SUPPORTED_LANGUAGES.items():
            self._source_lang.addItem(name, code)
        idx = self._source_lang.findData(self.state_manager.config.source_language)
        if idx >= 0:
            self._source_lang.setCurrentIndex(idx)
        self._source_lang.currentIndexChanged.connect(self._save_general)
        form.addRow("源语言", self._source_lang)

        self._target_lang = QComboBox()
        for code, name in SUPPORTED_LANGUAGES.items():
            self._target_lang.addItem(name, code)
        idx = self._target_lang.findData(self.state_manager.config.target_language)
        if idx >= 0:
            self._target_lang.setCurrentIndex(idx)
        self._target_lang.currentIndexChanged.connect(self._save_general)
        form.addRow("目标语言", self._target_lang)

        layout.addLayout(form)

        # Display preferences
        display_label = QLabel("翻译显示")
        display_label.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(display_label)

        form2 = QFormLayout()
        form2.setSpacing(8)

        self._font_size = QComboBox()
        for s in [12, 14, 16, 18, 20]:
            self._font_size.addItem(f"{s}pt", s)
        idx = self._font_size.findData(self.state_manager.config.font_size)
        if idx >= 0:
            self._font_size.setCurrentIndex(idx)
        self._font_size.currentIndexChanged.connect(self._save_general)
        form2.addRow("字体大小", self._font_size)

        layout.addLayout(form2)

        self._show_source = QCheckBox("显示原文（在译文上方显示原文）")
        self._show_source.setChecked(self.state_manager.config.show_source_text)
        self._show_source.toggled.connect(self._save_general)
        layout.addWidget(self._show_source)

        self._auto_scroll = QCheckBox("自动滚动到最新内容")
        self._auto_scroll.setChecked(self.state_manager.config.auto_scroll)
        self._auto_scroll.toggled.connect(self._save_general)
        layout.addWidget(self._auto_scroll)

        layout.addStretch()
        return page

    def _build_api_tab(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(12)

        title = QLabel("火山引擎凭据")
        title.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(title)

        form = QFormLayout()
        form.setSpacing(8)

        self._api_app_key = QLineEdit()
        self._api_app_key.setText(self.state_manager.config.app_key)
        self._api_app_key.setPlaceholderText("输入 App Key")
        self._api_app_key.textChanged.connect(self._save_api)
        form.addRow("App Key", self._api_app_key)

        # Access key with show/hide toggle
        ak_row = QHBoxLayout()
        self._api_access_key = QLineEdit()
        self._api_access_key.setEchoMode(QLineEdit.EchoMode.Password)
        self._api_access_key.setText(self.state_manager.config.access_key)
        self._api_access_key.setPlaceholderText("输入 Access Key")
        self._api_access_key.textChanged.connect(self._save_api)
        ak_row.addWidget(self._api_access_key)

        toggle_btn = QPushButton("👁")
        toggle_btn.setFixedSize(32, 32)
        toggle_btn.setCheckable(True)
        toggle_btn.toggled.connect(
            lambda checked: self._api_access_key.setEchoMode(
                QLineEdit.EchoMode.Normal if checked else QLineEdit.EchoMode.Password
            )
        )
        ak_row.addWidget(toggle_btn)

        form.addRow("Access Key", ak_row)

        self._api_resource_id = QLineEdit()
        self._api_resource_id.setText(self.state_manager.config.resource_id)
        self._api_resource_id.textChanged.connect(self._save_api)
        form.addRow("Resource ID", self._api_resource_id)

        layout.addLayout(form)

        # Test connection
        test_row = QHBoxLayout()
        self._test_btn = QPushButton("🔗 测试连接")
        self._test_btn.setObjectName("secondaryButton")
        self._test_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._test_btn.clicked.connect(self._test_connection)
        test_row.addWidget(self._test_btn)

        self._test_result = QLabel()
        self._test_result.setStyleSheet("font-size: 12px;")
        test_row.addWidget(self._test_result)
        test_row.addStretch()
        layout.addLayout(test_row)

        steps = QLabel(
            "获取凭据步骤：\n"
            "1. 注册火山引擎账号（volcengine.com）\n"
            "2. 控制台 → 语音技术 → 实时语音翻译 → 开通服务\n"
            "3. 控制台 → 应用管理 → 创建应用，获取 App Key\n"
            "4. 控制台 → API 访问密钥，生成 Access Key"
        )
        steps.setStyleSheet("font-size: 12px; color: rgba(128,128,128,0.7);")
        steps.setWordWrap(True)
        layout.addWidget(steps)

        layout.addStretch()
        return page

    def _build_audio_tab(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setSpacing(12)

        # BlackHole status
        bh_title = QLabel("音频输入")
        bh_title.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(bh_title)

        bh_row = QHBoxLayout()
        self._bh_status = QLabel("正在检测...")
        bh_row.addWidget(self._bh_status)
        bh_row.addStretch()

        detect_btn = QPushButton("重新检测")
        detect_btn.setObjectName("secondaryButton")
        detect_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        detect_btn.clicked.connect(self._detect_blackhole)
        bh_row.addWidget(detect_btn)
        layout.addLayout(bh_row)

        # SwitchAudioSource status
        sa_title = QLabel("自动切换")
        sa_title.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(sa_title)

        sa_row = QHBoxLayout()
        self._sa_status = QLabel("正在检测...")
        sa_row.addWidget(self._sa_status)
        sa_row.addStretch()

        sa_detect_btn = QPushButton("重新检测")
        sa_detect_btn.setObjectName("secondaryButton")
        sa_detect_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        sa_detect_btn.clicked.connect(self._detect_switchaudio)
        sa_row.addWidget(sa_detect_btn)
        layout.addLayout(sa_row)

        # Output device
        out_title = QLabel("翻译输出")
        out_title.setFont(font(13, QFont.Weight.DemiBold))
        layout.addWidget(out_title)

        self._output_device = QComboBox()
        self._refresh_output_devices()
        self._output_device.currentIndexChanged.connect(self._save_audio)
        layout.addWidget(self._output_device)

        desc = QLabel("（翻译音频播放到此设备）")
        desc.setStyleSheet("color: rgba(128,128,128,0.6); font-size: 12px;")
        layout.addWidget(desc)

        layout.addStretch()

        # Detect tools on open
        self._detect_blackhole()
        self._detect_switchaudio()

        return page

    def _build_about_tab(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setContentsMargins(20, 20, 20, 20)
        layout.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.setSpacing(12)

        icon = QLabel("🎙")
        icon.setFont(font(36))
        icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(icon)

        name = QLabel("Booth")
        name.setFont(font(18, QFont.Weight.DemiBold))
        name.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(name)

        version = QLabel("版本 1.0.0")
        version.setStyleSheet("color: rgba(128,128,128,0.8); font-size: 13px;")
        version.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(version)

        copyright_label = QLabel("© 2026 Booth")
        copyright_label.setStyleSheet("color: rgba(128,128,128,0.6); font-size: 12px;")
        copyright_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(copyright_label)

        layout.addStretch()
        return page

    def _save_general(self):
        config = self.state_manager.config
        config.source_language = self._source_lang.currentData()
        config.target_language = self._target_lang.currentData()
        config.font_size = self._font_size.currentData() or 14
        config.show_source_text = self._show_source.isChecked()
        config.auto_scroll = self._auto_scroll.isChecked()
        config.save()

    def _save_api(self):
        config = self.state_manager.config
        config.app_key = self._api_app_key.text().strip()
        config.access_key = self._api_access_key.text().strip()
        config.resource_id = self._api_resource_id.text().strip()
        config.save()

    def _save_audio(self):
        idx = self._output_device.currentIndex()
        if idx >= 0:
            self.state_manager.config.output_device_name = self._output_device.currentText()
            self.state_manager.config.save()

    def _detect_blackhole(self):
        from gui.translator_bridge import TranslatorBridge

        bridge = TranslatorBridge()
        if bridge.check_blackhole_installed():
            self._bh_status.setText("✅ BlackHole 2ch 已安装")
            self._bh_status.setStyleSheet("color: #34C759; font-size: 13px;")
        else:
            self._bh_status.setText("❌ BlackHole 2ch 未安装")
            self._bh_status.setStyleSheet("color: #FF3B30; font-size: 13px;")

    def _detect_switchaudio(self):
        from gui.translator_bridge import TranslatorBridge

        bridge = TranslatorBridge()
        if bridge.check_switchaudio_installed():
            self._sa_status.setText("✅ SwitchAudioSource 已安装")
            self._sa_status.setStyleSheet("color: #34C759; font-size: 13px;")
        else:
            self._sa_status.setText("❌ SwitchAudioSource 未安装")
            self._sa_status.setStyleSheet("color: #FF3B30; font-size: 13px;")

    def _refresh_output_devices(self):
        self._output_device.clear()
        try:
            from gui.translator_bridge import TranslatorBridge

            bridge = TranslatorBridge()
            devices = bridge.list_output_devices()
            saved = self.state_manager.config.output_device_name
            select_idx = 0

            for name in devices:
                if "BlackHole" in name:
                    continue
                self._output_device.addItem(name)
                if name == saved:
                    select_idx = self._output_device.count() - 1

            if self._output_device.count() > 0:
                self._output_device.setCurrentIndex(select_idx)
        except Exception as e:
            logger.warning(f"Failed to enumerate devices: {e}")
            # Fallback to sounddevice enumeration
            try:
                devices = sd.query_devices()
                for idx, dev in enumerate(devices):
                    if dev["max_output_channels"] > 0 and "BlackHole" not in dev["name"]:
                        self._output_device.addItem(dev["name"], idx)
            except Exception:
                pass

    def _test_connection(self):
        self._test_btn.setEnabled(False)
        self._test_result.setText("正在测试...")
        self._test_result.setStyleSheet("font-size: 12px; color: rgba(128,128,128,0.8);")

        from gui.translator_bridge import TranslatorBridge

        bridge = TranslatorBridge()

        async def _do_test():
            try:
                success, msg = await bridge.test_connection(self.state_manager.config)
                if success:
                    self._test_result.setText(f"✅ {msg}")
                    self._test_result.setStyleSheet("font-size: 12px; color: #34C759;")
                else:
                    self._test_result.setText(f"❌ {msg}")
                    self._test_result.setStyleSheet("font-size: 12px; color: #FF3B30;")
            except Exception as e:
                self._test_result.setText(f"❌ {e}")
                self._test_result.setStyleSheet("font-size: 12px; color: #FF3B30;")
            finally:
                self._test_btn.setEnabled(True)

        asyncio.ensure_future(_do_test())
