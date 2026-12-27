# Booth

给 Mac 和 Android 上正在播放的视频、直播和播客配上实时双语字幕。看英文演讲、听日语直播时，可以让字幕悬浮在播放器上，也可以直接听中文译音。

**[下载 macOS 版](https://github.com/sakinijino/booth/releases/latest/download/Booth-macOS-arm64.dmg)**　·　**[下载 Android 版](https://github.com/sakinijino/booth/releases/latest/download/Booth-Android.apk)**　·　[版本记录](https://github.com/sakinijino/booth/releases)　·　[SHA-256 校验值](https://github.com/sakinijino/booth/releases/latest/download/SHA256SUMS.txt)

| 平台 | 安装方法 |
| --- | --- |
| Apple 芯片 Mac · macOS 14.2 及以上 | 打开 DMG，把 Booth 拖到「应用程序」，推出磁盘映像后启动。 |
| Android 10 及以上 | 用手机打开 APK，按系统提示允许本次安装。只需安装 Booth。 |

安装包无需 Python、虚拟声卡或额外播放器。**体验离线字幕** 可以免密钥试用。翻译自己的音频需要开通[火山引擎同声传译](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh)，服务可能收费。

> Mac 版使用本地签名，未经 Apple 公证。如果首次打开被拦截，请先核对下载来源和校验值。确认可信后，在「系统设置 → 隐私与安全性」中为 Booth 选择「仍要打开」。[查看 Apple 说明](https://support.apple.com/zh-cn/102445)

![Mac 上的 Booth 实时双语字幕窗口](docs/booth.png)

<p>
  <img src="docs/android/home.png" width="31%" alt="Android 上选择翻译方向和模式">
  <img src="docs/android/transcript.png" width="31%" alt="Android 深色模式下回看双语字幕">
  <img src="docs/android/overlay.png" width="31%" alt="悬浮在其他应用上方的字幕">
</p>

## 开始翻译

1. 打开 **配置服务**，填入火山引擎语音服务的 API Key。旧版凭据可选 **App Key + Access Key**。资源 ID 通常保留默认值 `volc.service_type.10053`。点 **测试连接**，成功后保存。
2. 选 **英语 → 中文** 或 **日语 → 中文**。想听原声就选 **仅字幕**，想听译音就选 **语音同传**。
3. 点 **开始翻译**，按系统提示授权。打开 **浮动字幕**，再切到视频或直播应用开始播放。Android 上点右上角齿轮左侧的字幕图标，首次使用需允许「显示在其他应用上层」。图标变绿表示浮窗已开启。
4. 看完后点 **停止翻译**，等最后一句定稿再导出。关闭浮窗不会停止翻译，也可以从 Mac 菜单栏或 Android 通知栏停止。

**Android 可以先测音源。** 点右上角齿轮 → **检测系统音频**，授权后切到目标应用播放 30 秒。通过浮窗或返回 Booth [查看检测结果](docs/android/check.png)。检测只在本机进行，无需密钥。要更换密钥或编辑术语，点齿轮 → **翻译服务设置**。

## 在 Android 上更新

使用 v2.0.1 或更早的正式版时，先[下载新版 APK](https://github.com/sakinijino/booth/releases/latest/download/Booth-Android.apk) 覆盖安装一次，无需卸载。更新前请导出需要保留的字幕。

从 v2.0.2 起，点右上角齿轮 → **版本与更新** → **立即检查**。也可以开启 **自动检查更新**（默认关闭），打开 Booth 时每天最多检查一次。有新版时齿轮和菜单项会显示红点。

点 **下载并更新** 后，Booth 会校验 APK 的 SHA-256、包名、版本和签名。首次安装可能需要允许 Booth 安装应用，授权后返回 Booth 点 **安装**，再由系统确认。检查和下载只访问 GitHub，无需登录，也不会发送火山引擎密钥、音频或字幕。

## 把字幕调到顺手

| 想做什么 | 操作 |
| --- | --- |
| 切换 Android 外观 | 点右上角齿轮 → **外观**，选 **跟随系统**（默认）、**浅色** 或 **深色**。切换不会中断翻译，浮动字幕始终使用半透明深色底。 |
| 只看中文 | 关闭 **显示原文**，导出时也只保留译文。 |
| 边看边听 | 调整译音音量。Mac 的语音同传默认静音原声，可勾选 **保留原声**。Android 会同时播放原声和译音。 |
| 调整浮窗 | 拖动浮窗移动位置。Mac 可缩放窗口，Android 点 **Aa** 调整字号。 |
| 回看或保存 | 向上滚动回看，点 **回到最新** 恢复跟随。可复制全文，或导出 TXT、SRT、JSON。SRT 仅包含有时间码的定稿句子。 |
| 用 Mac 快捷键 | 在主窗口按 `⌘ Enter` 启停，`⌘ ,` 打开设置。 |

**让专有名词更准确。** 在设置里展开 **英译中术语**，每行写一个热词，或用等号指定希望采用的译法。例如下面第一行提示识别产品名，第二行提示译文。

```text
Booth
live feed = 直播流
```

最多可填 1,000 条。术语仅在英语译中文时发送给火山引擎，包括测试连接。日译中不会发送这份列表。服务会结合上下文决定是否采用提示。

## 权限与隐私

- **系统音频**　实时翻译会把系统允许采集的播放音频发送给火山引擎。请暂停其他音源，确认有权翻译相关内容。离线演示使用内置文本，不录音、不联网。
- **Android 授权**　系统可能提示使用麦克风和共享屏幕。Booth 只读取设备播放的音频，不采集麦克风或画面。只支持同一用户下允许采集的媒体和游戏等音源。通话、部分受保护的内容和禁止采集的应用无法翻译。[Android 采集规则](https://developer.android.com/media/platform/av-capture)
- **本机数据**　两台设备需分别配置。Mac 凭据以明文保存在仅当前用户可读写的 `~/.booth/config.json`，Android 使用系统密钥库加密保存。字幕保留在内存中，需留存的内容请在退出前导出。

## 常见问题

**播放了视频却没有字幕？** Mac 在「系统设置 → 隐私与安全性」中允许 Booth 录制系统音频，重启应用。Android 先检测音源，若只有特定应用始终静音，可换用允许音频采集的播放器。

**连接失败？** 使用 **测试连接**，检查是否已开通同声传译、密钥类型和资源 ID 是否匹配。翻译方向至少一端需为中文或英语。

**Android 提示安装包冲突？** 若以前安装过开发调试版，签名不同会阻止覆盖。请先导出需要的字幕、确认能重新取得密钥，再卸载调试版并安装发布版。卸载会清除本机配置。

[从源码构建与测试](CONTRIBUTING.md) · [反馈问题](https://github.com/sakinijino/booth/issues)
