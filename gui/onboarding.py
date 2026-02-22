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
from gui.translator_bridge import TranslatorBridge

logger = logging.getLogger(__name__)


class OnboardingWindow(QWidget):
    """Step-by-step onboarding wizard"""

    completed = Signal()

    def __init__(self, state_manager: StateManager, parent=None):
        super().__init__(parent)
        self.state_manager = state_manager
        self._current_step = 0

        self.setWindowTitle("Booth 设置向导")
        self.setFixedSize(360, 480)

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
        layout.setSpacing(8)

        title = QLabel("步骤 1/2: 安装音频工具")
        title.setFont(font(15, QFont.Weight.DemiBold))
        layout.addWidget(title)

        desc = QLabel("Booth 需要以下三个工具才能正常工作。")
        desc.setWordWrap(True)
        desc.setStyleSheet("font-size: 13px; color: rgba(128,128,128,0.8);")
        layout.addWidget(desc)

        # --- Homebrew frame ---
        self._brew_status_frame = QFrame()
        self._brew_status_frame.setObjectName("brewStatusFrame")
        self._set_frame_state(self._brew_status_frame, "default")
        brew_layout = QVBoxLayout(self._brew_status_frame)
        brew_layout.setContentsMargins(0, 0, 0, 0)
        brew_layout.setSpacing(6)
        brew_top = QHBoxLayout()
        brew_name = QLabel("Homebrew")
        brew_name.setFont(font(13, QFont.Weight.DemiBold))
        brew_top.addWidget(brew_name)
        brew_top.addStretch()
        self._brew_status_label = QLabel("正在检测...")
        self._brew_status_label.setFont(font(12))
        brew_top.addWidget(self._brew_status_label)
        brew_layout.addLayout(brew_top)
        self._install_brew_btn = QPushButton("安装 Homebrew ↗")
        self._install_brew_btn.setObjectName("linkButton")
        self._install_brew_btn.setStyleSheet(
            "QPushButton#linkButton { padding: 2px 0px; }"
            "QPushButton#linkButton:hover { color: #0066DD; }"
        )
        self._install_brew_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._install_brew_btn.clicked.connect(self._open_brew_site)
        self._install_brew_btn.hide()
        brew_layout.addWidget(self._install_brew_btn)
        layout.addWidget(self._brew_status_frame)

        # --- BlackHole frame ---
        self._bh_status_frame = QFrame()
        self._bh_status_frame.setObjectName("bhStatusFrame")
        self._set_frame_state(self._bh_status_frame, "default")
        bh_layout = QVBoxLayout(self._bh_status_frame)
        bh_layout.setContentsMargins(0, 0, 0, 0)
        bh_layout.setSpacing(6)
        bh_top = QHBoxLayout()
        bh_name = QLabel("BlackHole 2ch")
        bh_name.setFont(font(13, QFont.Weight.DemiBold))
        bh_top.addWidget(bh_name)
        bh_top.addStretch()
        self._bh_status_label = QLabel("正在检测...")
        self._bh_status_label.setFont(font(12))
        bh_top.addWidget(self._bh_status_label)
        bh_layout.addLayout(bh_top)
        self._install_btn = QPushButton("安装 BlackHole")
        self._install_btn.setObjectName("secondaryButton")
        self._install_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._install_btn.clicked.connect(self._install_blackhole)
        self._install_btn.hide()
        bh_btn_row = QHBoxLayout()
        bh_btn_row.setContentsMargins(0, 0, 0, 0)
        bh_btn_row.addWidget(self._install_btn)
        bh_btn_row.addStretch()
        bh_layout.addLayout(bh_btn_row)
        layout.addWidget(self._bh_status_frame)

        # --- SwitchAudioSource frame ---
        self._sa_status_frame = QFrame()
        self._sa_status_frame.setObjectName("saStatusFrame")
        self._set_frame_state(self._sa_status_frame, "default")
        sa_layout = QVBoxLayout(self._sa_status_frame)
        sa_layout.setContentsMargins(0, 0, 0, 0)
        sa_layout.setSpacing(6)
        sa_top = QHBoxLayout()
        sa_name = QLabel("SwitchAudioSource")
        sa_name.setFont(font(13, QFont.Weight.DemiBold))
        sa_top.addWidget(sa_name)
        sa_top.addStretch()
        self._sa_status_label = QLabel("正在检测...")
        self._sa_status_label.setFont(font(12))
        sa_top.addWidget(self._sa_status_label)
        sa_layout.addLayout(sa_top)
        self._install_sa_btn = QPushButton("安装 SwitchAudioSource")
        self._install_sa_btn.setObjectName("secondaryButton")
        self._install_sa_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._install_sa_btn.clicked.connect(self._install_switchaudio)
        self._install_sa_btn.hide()
        sa_btn_row = QHBoxLayout()
        sa_btn_row.setContentsMargins(0, 0, 0, 0)
        sa_btn_row.addWidget(self._install_sa_btn)
        sa_btn_row.addStretch()
        sa_layout.addLayout(sa_btn_row)
        layout.addWidget(self._sa_status_frame)

        # --- Progress bar (shared) ---
        self._install_progress = QProgressBar()
        self._install_progress.setRange(0, 0)  # Indeterminate
        self._install_progress.hide()
        layout.addWidget(self._install_progress)

        # --- Bottom row ---
        bottom_row = QHBoxLayout()
        redetect_btn = QPushButton("🔄 重新检测")
        redetect_btn.setObjectName("linkButton")
        redetect_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        redetect_btn.clicked.connect(self._detect_audio_tools)
        bottom_row.addWidget(redetect_btn)
        bottom_row.addStretch()
        layout.addLayout(bottom_row)

        layout.addStretch()

        return page

    def _build_api_page(self) -> QWidget:
        page = QWidget()
        layout = QVBoxLayout(page)
        layout.setSpacing(4)

        title = QLabel("步骤 2/2: 配置翻译服务")
        title.setFont(font(15, QFont.Weight.DemiBold))
        layout.addWidget(title)

        desc = QLabel("请输入火山引擎 API Key。")
        desc.setStyleSheet("font-size: 13px; color: rgba(128,128,128,0.8);")
        layout.addWidget(desc)

        help_btn = QPushButton("如何获取？↗")
        help_btn.setObjectName("linkButton")
        help_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        help_btn.clicked.connect(self._open_api_help)
        layout.addWidget(help_btn)
        layout.addSpacing(8)

        def _field(label_text, widget):
            """Return a tight (label + input) group with 4 px internal gap."""
            grp = QVBoxLayout()
            grp.setSpacing(4)
            grp.setContentsMargins(0, 0, 0, 0)
            grp.addWidget(QLabel(label_text))
            grp.addWidget(widget)
            return grp

        # Input fields – groups are separated by 10 px; inside each group only 4 px
        self._app_key_input = QLineEdit()
        self._app_key_input.setPlaceholderText("输入 App Key")
        if self.state_manager.config.app_key:
            self._app_key_input.setText(self.state_manager.config.app_key)
        layout.addLayout(_field("App Key", self._app_key_input))

        layout.addSpacing(10)
        self._access_key_input = QLineEdit()
        self._access_key_input.setEchoMode(QLineEdit.EchoMode.Password)
        self._access_key_input.setPlaceholderText("输入 Access Key")
        if self.state_manager.config.access_key:
            self._access_key_input.setText(self.state_manager.config.access_key)
        layout.addLayout(_field("Access Key", self._access_key_input))

        layout.addSpacing(10)
        self._resource_id_input = QLineEdit()
        self._resource_id_input.setText(self.state_manager.config.resource_id)
        layout.addLayout(_field("Resource ID", self._resource_id_input))

        # Test connection button
        layout.addSpacing(16)
        test_row = QHBoxLayout()
        test_row.setAlignment(Qt.AlignmentFlag.AlignVCenter)
        self._test_btn = QPushButton("验证 API Key")
        self._test_btn.setObjectName("compactButton")
        self._test_btn.setCursor(Qt.CursorShape.PointingHandCursor)
        self._test_btn.clicked.connect(self._test_connection)
        test_row.addWidget(self._test_btn)

        self._test_result = QLabel()
        self._test_result.setStyleSheet("font-size: 12px;")
        self._test_result.setAlignment(Qt.AlignmentFlag.AlignVCenter)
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
            self._detect_audio_tools()

    def _go_back(self):
        if self._current_step > 0:
            self._current_step -= 1
            self._stack.setCurrentIndex(self._current_step)
            self._update_navigation()

    def _set_frame_state(self, frame: QFrame, state: str) -> None:
        """Set a status frame's border/background colour.

        Uses object-name scoped selectors (QFrame#name { … }) so the style
        does NOT cascade into child QLabel / QPushButton widgets.
        """
        name = frame.objectName()
        sel = f"QFrame#{name}"
        base = "border-radius: 8px; padding: 8px;"
        if state == "ok":
            css = (
                f"{sel} {{ border: 1px solid #34C759; {base}"
                " background-color: rgba(52,199,89,0.05); }}"
            )
        elif state == "error":
            css = (
                f"{sel} {{ border: 1px solid #FF3B30; {base}"
                " background-color: rgba(255,59,48,0.05); }}"
            )
        else:
            css = f"{sel} {{ border: 1px solid rgba(128,128,128,0.2); {base} }}"
        frame.setStyleSheet(css)

    def _detect_audio_tools(self):
        """Detect all three required audio tools."""
        self._detect_brew()
        self._detect_blackhole_device()
        self._detect_switchaudio()

    def _detect_brew(self):
        import os

        installed = (
            False
            if os.environ.get("BOOTH_SIMULATE_FRESH")
            else TranslatorBridge().check_brew_installed()
        )
        if installed:
            self._brew_status_label.setText("✅ 已安装")
            self._set_frame_state(self._brew_status_frame, "ok")
            self._install_brew_btn.hide()
        else:
            self._brew_status_label.setText("❌ 未检测到")
            self._set_frame_state(self._brew_status_frame, "error")
            self._install_brew_btn.show()

    def _detect_blackhole_device(self):
        import os

        installed = (
            False
            if os.environ.get("BOOTH_SIMULATE_FRESH")
            else TranslatorBridge().check_blackhole_installed()
        )
        if installed:
            self._bh_status_label.setText("✅ 已安装")
            self._set_frame_state(self._bh_status_frame, "ok")
            self._install_btn.hide()
        else:
            self._bh_status_label.setText("❌ 未检测到")
            self._set_frame_state(self._bh_status_frame, "error")
            self._install_btn.show()

    def _install_blackhole(self):
        import os

        self._install_btn.hide()
        self._install_progress.show()
        self._bh_status_label.setText("正在安装...")

        if os.environ.get("BOOTH_SIMULATE_FRESH"):
            import asyncio as _asyncio

            async def _dry_install():
                await _asyncio.sleep(0.5)
                self._install_progress.hide()
                self._bh_status_label.setText("✅ 已安装")
                self._set_frame_state(self._bh_status_frame, "ok")

            asyncio.ensure_future(_dry_install())
            return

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
                    self._bh_status_label.setText("✅ 已安装")
                    self._set_frame_state(self._bh_status_frame, "ok")
                else:
                    self._install_progress.hide()
                    self._install_btn.show()
                    error = stderr.decode().strip() or "安装失败"
                    self._bh_status_label.setText(f"❌ 安装失败: {error[:80]}")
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
        import os

        installed = (
            False
            if os.environ.get("BOOTH_SIMULATE_FRESH")
            else TranslatorBridge().check_switchaudio_installed()
        )
        if installed:
            self._sa_status_label.setText("✅ 已安装")
            self._set_frame_state(self._sa_status_frame, "ok")
            self._install_sa_btn.hide()
        else:
            self._sa_status_label.setText("❌ 未检测到")
            self._set_frame_state(self._sa_status_frame, "error")
            self._install_sa_btn.show()

    def _install_switchaudio(self):
        import os

        self._install_sa_btn.hide()
        self._sa_status_label.setText("正在安装...")

        if os.environ.get("BOOTH_SIMULATE_FRESH"):
            import asyncio as _asyncio

            async def _dry_install():
                await _asyncio.sleep(0.5)
                self._sa_status_label.setText("✅ 已安装")
                self._set_frame_state(self._sa_status_frame, "ok")

            asyncio.ensure_future(_dry_install())
            return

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
                    self._sa_status_label.setText("✅ 已安装")
                    self._set_frame_state(self._sa_status_frame, "ok")
                else:
                    self._install_sa_btn.show()
                    error = stderr.decode().strip() or "安装失败"
                    self._sa_status_label.setText(f"❌ 安装失败: {error[:80]}")
            except FileNotFoundError:
                self._install_sa_btn.show()
                self._sa_status_label.setText("❌ 未找到 Homebrew，请先安装 Homebrew")
            except Exception as e:
                self._install_sa_btn.show()
                self._sa_status_label.setText(f"❌ 安装出错: {e}")

        asyncio.ensure_future(_do_install())

    def _open_brew_site(self):
        import webbrowser

        webbrowser.open("https://brew.sh")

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
        self._test_result.setStyleSheet("font-size: 12px; color: rgba(128,128,128,0.8);")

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
