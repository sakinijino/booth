# Booth

Booth 为 Android、macOS 和 iPhone 上播放的视频、直播和播客生成实时双语字幕，也能把译文读给你听。支持英译中、日译中等语言组合。

| 平台 | 获取方式 | 状态 |
| --- | --- | --- |
| [Android](#android) 10+ | [下载 APK](https://github.com/sakinijino/booth/releases/latest/download/Booth-Android.apk) | 正式版 |
| [macOS](#macos) 14.2+ · Apple 芯片 | [下载 DMG](https://github.com/sakinijino/booth/releases/download/v2.2.0/Booth-macOS-arm64.dmg) | 正式版 |
| [iPhone](#iphone) · iOS 27+ | [在 Mac 上用 Xcode 安装](CONTRIBUTING.md#iphone) | 实验版 |

## 第一次使用

想先看效果？打开齿轮菜单里的**「字幕预览」**。预览使用内置样本，无需密钥，也不会采集声音。

**实时翻译**需要自己的[火山引擎同声传译](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh)账户，使用时可能产生费用。点「配置翻译服务」，填入 API Key（旧版凭据选 App Key + Access Key），保留默认资源 ID。点「测试连接」，成功后保存。

### Android

1. 在手机上打开 APK 安装。以后可在「设置 → 版本与更新」里升级。
2. 点底部的「开始翻译」，按提示允许悬浮窗、录音和屏幕共享。
3. 浮窗默认暂停，设置已展开。选好语言和音量，打开视频，点浮窗左侧的播放键。轻点字幕调整设置，长按缩成悬浮球。

打开「联动播放器」后，翻译会跟随视频暂停和继续。手动暂停翻译后，需要再点浮窗播放键。断网时保留最后一句字幕，联网后从当前播放位置继续。

<p>
  <img src="docs/android/home.png" width="31%" alt="首页底部的开始翻译按钮">
  <img src="docs/android/controls.png" width="31%" alt="暂停时展开的浮窗设置">
  <img src="docs/android/overlay.png" width="31%" alt="播放时的双语字幕条">
</p>

### macOS

打开 DMG，把 Booth 拖到「应用程序」。Mac 版未经 Apple 公证。若首次打开被拦截，请先核对[下载来源](https://github.com/sakinijino/booth/releases/tag/v2.2.0)和 [SHA-256](https://github.com/sakinijino/booth/releases/download/v2.2.0/SHA256SUMS.txt)，再按 [Apple 的说明](https://support.apple.com/zh-cn/102445)操作。

1. 在底栏选语言和「语音同传」或「仅字幕」，点「开始翻译」并允许录制系统音频。点扬声器可调译音、保留原声。
2. 看视频时，打开「浮动字幕」再切回播放器。鼠标移到字幕上就能暂停翻译、调音量和字号。菜单栏也能控制翻译。
3. 用 `⌘ F` 搜索字幕，点「导出」保存到下载文件夹。暂停、切换语言或断线重连都会保留记录。

在主窗口按 `⌘ Enter` 开始、暂停或继续，`⇧ ⌘ Enter` 结束，`⇧ ⌘ P` 开关浮动字幕。

![Mac 版双语字幕](docs/booth.png)

### iPhone

实验版需要在 Mac 上[用 Xcode 自行安装](CONTRIBUTING.md#iphone)。免费 Apple 账户可以在自己的 iPhone 上测试，签名有效期为 7 天。首次配置后，连接手机，在仓库根目录运行 `./scripts/booth ios install` 就能重新签名并安装当前代码。

1. 点「开始翻译」，按提示允许共享整个屏幕。翻译默认暂停，先选好语言和音量。
2. 点「画中画」，切到视频 App，再用画中画的播放键开始翻译。这个按键只控制 Booth，视频仍由原播放器控制。
3. 回到 Booth 调整设置、结束翻译或导出字幕。要删除本机凭据和术语，请打开「翻译服务设置」。

跨应用音频和后台画中画仍待真机验证。下图是 iPhone Air 模拟器中的横屏字幕预览。

![iPhone 横屏双语字幕预览](docs/ios/landscape.png)

[首页截图](docs/ios/home.png) · [竖屏预览](docs/ios/preview.png) · [iPhone 版隐私说明](docs/ios/privacy.md)

## 常见问题

**听得到声音却没有字幕？** Android 在齿轮菜单点「检测系统音频」，再播放视频。部分应用和受保护内容禁止采集。Mac 请在「系统设置 → 隐私与安全性」检查系统音频录制权限，授权后重启 Booth。

**如何保留字幕？** 字幕只在内存中保存。退出、更新或开始下一次翻译前，请导出 TXT、SRT 或 JSON。

**哪些数据会发送出去？** 实时翻译会把系统播放的音频发送给火山引擎。英译中还会发送你填写的术语，测试连接时也会发送。Android 和 iPhone 版只接收系统音频，不采集麦克风声音或屏幕画面。凭据在 Android 上加密保存，在 iPhone 上存入本机钥匙串，在 Mac 上以明文保存在 `~/.booth/config.json`。

[版本记录](https://github.com/sakinijino/booth/releases) · [反馈问题](https://github.com/sakinijino/booth/issues) · [构建与测试](CONTRIBUTING.md)
