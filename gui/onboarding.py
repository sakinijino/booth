"""Onboarding flow for first-time users"""

import asyncio
import logging

from PySide6.QtCore import Qt, Signal
from PySide6.QtGui import QFont
from PySide6.QtWidgets import (
    QFrame,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QProgressBar,
    QPushButton,
    QStackedWidget,
    QVBoxLayout,
    QWidget,
)

from gui.state import StateManager
from gui.styles import font

logger = logging.getLogger(__name__)


class OnboardingWindow(QWidget):
    """Step-by-step onboarding wizard"""

    completed = Signal()

    def __init__(self, state_manager: StateManager, parent=None):
        super().__init__(parent)
        self.state_manager = state_manager
        self._current_step = 0

        self.setWindowTitle("Booth 设置向导")
        self.setFixedSize(340, 380)

        main_layout = QVBoxLayout(self)
        main_layout.setContentsMargins(20, 20, 20, 20)
        main_layout.setSpacing(12)

        # Stacked pages
        self._stack = QStackedWidget()
        main_layout.addWidget(self._stack)

        # Step indicator
        self._step_indicator = QLabel()
        self._step_indicator.setAlignment(Qt.AlignmentFlag.AlignCenter)
        self._step_indicator.setStyleSheet("font-size: 16px;")
        main_layout.addWidget(self._step_indicator)

        # Navigation buttons
        nav_row = QHBoxLayout()
        self._back_btn = QPushButton("← 上一步")
        self._back_btn.setObjectName("linkButton")
        self._back_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._back_btn.clicked.connect(self._go_back)
        nav_row.addWidget(self._back_btn)

        nav_row.addStretch()

        self._next_btn = QPushButton("下一步 →")
        self._next_btn.setObjectName("primaryButton")
        self._next_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._next_btn.clicked.connect(self._go_next)
        nav_row.addWidget(self._next_btn)
        main_layout.addLayout(nav_row)

        # Build pages
        self._stack.addWidget(self._build_welcome_page())
        self._stack.addWidget(self._build_blackhole_page())
        self._stack.addWidget(self._build_api_page())
        self._stack.addWidget(self._build_complete_page())

        self._update_navigation()

    def _build_welcome_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.setSpacing(16)

        icon = QLabel("🎙")
        icon.setFont(font(40))
        icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(icon)

        title = QLabel("欢迎使用 Booth")
        title.setFont(font(18, QFont.Weight.DemiBold))
        title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(title)

        desc = QLabel("实时同声传译，就在你的 Mac 上。\n让我们花 2 分钟完成设置。")
        desc.setAlignment(Qt.AlignmentFlag.AlignCenter)
        desc.setStyleSheet("color: rgba(128,128,128,0.8); font-size: 14px;")
        desc.setWordWrap(True)
        layout.addWidget(desc)

        return page

    def _build_blackhole_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(12)

        title = QLabel("步骤 1/2: 安装音频工具")
        title.setFont(font(15, QFont.Weight.DemiBold))
        layout.addWidget(title)

        desc = QLabel(
            "Booth 需要 BlackHole 捕获系统声音，以及 SwitchAudioSource 自动切换音频输出。"
        )
        desc.setWordWrap(True)
        desc.setStyleSheet("font-size: 13px; color: rgba(128,128,128,0.8);")
        layout.addWidget(desc)

        # Detection status
        self._bh_status_frame = QFrame()
        self._bh_status_frame.setStyleSheet(
            "QFrame { border: 1px solid rgba(128,128,128,0.2); border-radius: 8px; padding: 12px; }"
        )
        bh_layout = QVBoxLayout(self._bh_status_frame)
        self._bh_status_label = QLabel("正在检测...")
        self._bh_status_label.setFont(font(13))
        self._bh_status_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        bh_layout.addWidget(self._bh_status_label)
        layout.addWidget(self._bh_status_frame)

        # Install button
        self._install_btn = QPushButton("📦 一键安装")
        self._install_btn.setObjectName("primaryButton")
        self._install_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._install_btn.clicked.connect(self._install_blackhole)
        layout.addWidget(self._install_btn)

        # Progress bar (hidden initially)
        self._install_progress = QProgressBar()
        self._install_progress.setRange(0, 0)  # Indeterminate
        self._install_progress.hide()
        layout.addWidget(self._install_progress)

        # Manual install link
        manual_btn = QPushButton("手动安装指南 ↗")
        manual_btn.setObjectName("linkButton")
        manual_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        manual_btn.clicked.connect(self._open_blackhole_github)
        layout.addWidget(manual_btn)

        # SwitchAudioSource detection
        self._sa_status_frame = QFrame()
        self._sa_status_frame.setStyleSheet(
            "QFrame { border: 1px solid rgba(128,128,128,0.2); border-radius: 8px; padding: 12px; }"
        )
        sa_layout = QVBoxLayout(self._sa_status_frame)
        self._sa_status_label = QLabel("正在检测...")
        self._sa_status_label.setFont(font(13))
        self._sa_status_label.setAlignment(Qt.AlignmentFlag.AlignCenter)
        sa_layout.addWidget(self._sa_status_label)
        layout.addWidget(self._sa_status_frame)

        # SwitchAudioSource install button
        self._install_sa_btn = QPushButton("📦 安装 SwitchAudioSource")
        self._install_sa_btn.setObjectName("secondaryButton")
        self._install_sa_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._install_sa_btn.clicked.connect(self._install_switchaudio)
        layout.addWidget(self._install_sa_btn)

        layout.addStretch()

        return page

    def _build_api_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(10)

        title = QLabel("步骤 2/2: 配置翻译服务")
        title.setFont(font(15, QFont.Weight.DemiBold))
        layout.addWidget(title)

        desc = QLabel("请输入火山引擎 API 凭据。")
        desc.setStyleSheet("font-size: 13px; color: rgba(128,128,128,0.8);")
        layout.addWidget(desc)

        help_btn = QPushButton("如何获取？↗")
        help_btn.setObjectName("linkButton")
        help_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        help_btn.clicked.connect(self._open_api_help)
        layout.addWidget(help_btn)

        # Input fields
        layout.addWidget(QLabel("App Key"))
        self._app_key_input = QLineEdit()
        self._app_key_input.setPlaceholderText("输入 App Key")
        if self.state_manager.config.app_key:
            self._app_key_input.setText(self.state_manager.config.app_key)
        layout.addWidget(self._app_key_input)

        layout.addWidget(QLabel("Access Key"))
        self._access_key_input = QLineEdit()
        self._access_key_input.setEchoMode(QLineEdit.EchoMode.Password)
        self._access_key_input.setPlaceholderText("输入 Access Key")
        if self.state_manager.config.access_key:
            self._access_key_input.setText(self.state_manager.config.access_key)
        layout.addWidget(self._access_key_input)

        layout.addWidget(QLabel("Resource ID"))
        self._resource_id_input = QLineEdit()
        self._resource_id_input.setText(self.state_manager.config.resource_id)
        layout.addWidget(self._resource_id_input)

        # Test connection button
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

        layout.addStretch()

        return page

    def _build_complete_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.setSpacing(16)

        icon = QLabel("🎉")
        icon.setFont(font(40))
        icon.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(icon)

        title = QLabel("设置完成！")
        title.setFont(font(18, QFont.Weight.DemiBold))
        title.setAlignment(Qt.AlignmentFlag.AlignCenter)
        layout.addWidget(title)

        desc = QLabel("点击 Dock 中的 Booth 图标，\n开始你的第一次翻译！")
        desc.setAlignment(Qt.AlignmentFlag.AlignCenter)
        desc.setStyleSheet("font-size: 14px; color: rgba(128,128,128,0.8);")
        desc.setWordWrap(True)
        layout.addWidget(desc)

        return page

    def _update_navigation(self):
        total_pages = self._stack.count()
        current = self._current_step

        self._back_btn.setVisible(current > 0 and current < total_pages - 1)

        if current == total_pages - 1:  # Complete page
            self._next_btn.setText("完成设置 →")
        elif current == 0:
            self._next_btn.setText("下一步 →")
        else:
            self._next_btn.setText("下一步 →")

        # Step indicator
        indicators = []
        for i in range(total_pages):
            if i == current:
                indicators.append("●")
            else:
                indicators.append("○")
        self._step_indicator.setText("  ".join(indicators))

    def _go_next(self):
        if self._current_step == self._stack.count() - 1:
            # Final step - complete
            self._save_config()
            self.state_manager.config.onboarding_completed = True
            self.state_manager.config.save()
            self.completed.emit()
            self.hide()
            return

        # Validate current page before advancing
        if self._current_step == 2:  # API page
            if not self._validate_api_fields():
                return

        self._current_step += 1
        self._stack.setCurrentIndex(self._current_step)
        self._update_navigation()

        # Trigger detection when entering BlackHole page
        if self._current_step == 1:
            self._detect_blackhole()

    def _go_back(self):
        if self._current_step > 0:
            self._current_step -= 1
            self._stack.setCurrentIndex(self._current_step)
            self._update_navigation()

    def _detect_blackhole(self):
        self._detect_switchaudio()

        from gui.translator_bridge import TranslatorBridge

        bridge = TranslatorBridge()
        installed = bridge.check_blackhole_installed()
        if installed:
            self._bh_status_label.setText("✅ 已检测到 BlackHole 2ch")
            self._bh_status_frame.setStyleSheet(
                "QFrame { border: 1px solid #34C759; border-radius: 8px;"
                " padding: 12px; background-color: rgba(52,199,89,0.05); }"
            )
            self._install_btn.hide()
        else:
            self._bh_status_label.setText("❌ 未检测到 BlackHole 2ch")
            self._bh_status_frame.setStyleSheet(
                "QFrame { border: 1px solid #FF3B30; border-radius: 8px;"
                " padding: 12px; background-color: rgba(255,59,48,0.05); }"
            )
            self._install_btn.show()

    def _install_blackhole(self):
        self._install_btn.hide()
        self._install_progress.show()
        self._bh_status_label.setText("正在安装 BlackHole 2ch...")

        async def _do_install():
            try:
                proc = await asyncio.create_subprocess_exec(
                    "brew",
                    "install",
                    "blackhole-2ch",
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                )
                stdout, stderr = await proc.communicate()
                if proc.returncode == 0:
                    self._install_progress.hide()
                    self._bh_status_label.setText("✅ 已检测到 BlackHole 2ch")
                    self._bh_status_frame.setStyleSheet(
                        "QFrame { border: 1px solid #34C759; border-radius: 8px;"
                        " padding: 12px; background-color: rgba(52,199,89,0.05); }"
                    )
                else:
                    self._install_progress.hide()
                    self._install_btn.show()
                    error = stderr.decode().strip() or "安装失败"
                    self._bh_status_label.setText(f"❌ 安装失败: {error[:100]}")
            except FileNotFoundError:
                self._install_progress.hide()
                self._install_btn.show()
                self._bh_status_label.setText("❌ 未找到 Homebrew，请先安装 Homebrew")
            except Exception as e:
                self._install_progress.hide()
                self._install_btn.show()
                self._bh_status_label.setText(f"❌ 安装出错: {e}")

        asyncio.ensure_future(_do_install())

    def _detect_switchaudio(self):
        from gui.translator_bridge import TranslatorBridge

        bridge = TranslatorBridge()
        installed = bridge.check_switchaudio_installed()
        if installed:
            self._sa_status_label.setText("✅ 已检测到 SwitchAudioSource")
            self._sa_status_frame.setStyleSheet(
                "QFrame { border: 1px solid #34C759; border-radius: 8px;"
                " padding: 12px; background-color: rgba(52,199,89,0.05); }"
            )
            self._install_sa_btn.hide()
        else:
            self._sa_status_label.setText("❌ 未检测到 SwitchAudioSource")
            self._sa_status_frame.setStyleSheet(
                "QFrame { border: 1px solid #FF9500; border-radius: 8px;"
                " padding: 12px; background-color: rgba(255,149,0,0.05); }"
            )
            self._install_sa_btn.show()

    def _install_switchaudio(self):
        self._install_sa_btn.hide()
        self._sa_status_label.setText("正在安装 SwitchAudioSource...")

        async def _do_install():
            try:
                proc = await asyncio.create_subprocess_exec(
                    "brew",
                    "install",
                    "switchaudio-osx",
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                )
                stdout, stderr = await proc.communicate()
                if proc.returncode == 0:
                    self._sa_status_label.setText("✅ 已检测到 SwitchAudioSource")
                    self._sa_status_frame.setStyleSheet(
                        "QFrame { border: 1px solid #34C759; border-radius: 8px;"
                        " padding: 12px; background-color: rgba(52,199,89,0.05); }"
                    )
                else:
                    self._install_sa_btn.show()
                    error = stderr.decode().strip() or "安装失败"
                    self._sa_status_label.setText(f"❌ 安装失败: {error[:100]}")
            except FileNotFoundError:
                self._install_sa_btn.show()
                self._sa_status_label.setText("❌ 未找到 Homebrew，请先安装 Homebrew")
            except Exception as e:
                self._install_sa_btn.show()
                self._sa_status_label.setText(f"❌ 安装出错: {e}")

        asyncio.ensure_future(_do_install())

    def _open_blackhole_github(self):
        import webbrowser

        webbrowser.open("https://github.com/ExistentialAudio/BlackHole")

    def _open_api_help(self):
        import webbrowser

        webbrowser.open("https://www.volcengine.com/docs/6561/1756902")

    def _validate_api_fields(self) -> bool:
        app_key = self._app_key_input.text().strip()
        access_key = self._access_key_input.text().strip()
        resource_id = self._resource_id_input.text().strip()

        if not app_key or not access_key or not resource_id:
            self._test_result.setText("❌ 请填写所有字段")
            self._test_result.setStyleSheet("font-size: 12px; color: #FF3B30;")
            return False
        return True

    def _save_config(self):
        config = self.state_manager.config
        config.app_key = self._app_key_input.text().strip()
        config.access_key = self._access_key_input.text().strip()
        config.resource_id = self._resource_id_input.text().strip()
        config.save()

    def _test_connection(self):
        if not self._validate_api_fields():
            return

        self._save_config()
        self._test_btn.setEnabled(False)
        self._test_result.setText("正在测试...")
        self._test_result.setStyleSheet(
            "font-size: 12px; color: rgba(128,128,128,0.8);"
        )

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

    def _center_on_screen(self):
        """Center the window on the primary screen."""
        from PySide6.QtWidgets import QApplication

        screen = QApplication.instance().primaryScreen()
        avail = screen.availableGeometry()
        x = avail.left() + (avail.width() - self.width()) // 2
        y = avail.top() + (avail.height() - self.height()) // 2
        self.move(x, y)
