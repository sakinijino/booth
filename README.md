# Booth

Booth 为 Mac 和 Android 上播放的视频、直播和播客生成实时双语字幕，也能把译文读给你听。

| 下载 | 安装 |
| --- | --- |
| [Android 10+ · APK](https://github.com/sakinijino/booth/releases/latest/download/Booth-Android.apk) | 在手机上打开安装包。以后可在「设置 → 版本与更新」里升级。 |
| [Apple 芯片 Mac · macOS 14.2+](https://github.com/sakinijino/booth/releases/download/v2.2.0/Booth-macOS-arm64.dmg) | 打开 DMG，把 Booth 拖到「应用程序」。 |

[iPhone 版](#iphone)支持 iOS 27 及以上系统，目前需要用 Xcode 安装。

Mac 版未经 Apple 公证。若首次打开被拦截，请先核对[下载来源](https://github.com/sakinijino/booth/releases/tag/v2.2.0)和 [SHA-256](https://github.com/sakinijino/booth/releases/download/v2.2.0/SHA256SUMS.txt)，再按 [Apple 的说明](https://support.apple.com/zh-cn/102445)操作。

## 第一次使用

想先看效果？点齿轮里的「字幕预览」，无需密钥，也不会录音。

实时翻译需要开通[火山引擎同声传译](https://docs.volcengine.com/docs/doubao-voice/simultaneous-interpretation?lang=zh)，可能产生费用。

点「配置翻译服务」，填入 API Key（旧版凭据选 App Key + Access Key），保留默认资源 ID。点「测试连接」，成功后保存。

### Android

1. 点底部的「开始翻译」，按提示允许悬浮窗、录音和屏幕共享。
2. 浮窗出现后，Booth 退到后台。**翻译默认暂停，设置已展开**。选好语言和音量，打开视频，点浮窗左侧的播放键。
3. 轻点字幕调整设置，长按缩成悬浮球。想跟随视频暂停和继续，可开启「联动播放器」。在浮窗里手动暂停后，需要再点播放键。

断网时会保留最后一句字幕。网络恢复后从当前播放位置继续，跳过断网期间的音频。

<p>
  <img src="docs/android/home.png" width="31%" alt="首页底部的开始翻译按钮">
  <img src="docs/android/controls.png" width="31%" alt="暂停时展开的浮窗设置">
  <img src="docs/android/overlay.png" width="31%" alt="播放时的双语字幕条">
</p>

### iPhone

用 Xcode [安装开发版](CONTRIBUTING.md#iphone)后，可以直接点「字幕预览」。模拟器可看双语字幕，跨应用翻译和画中画需要真机。

1. 配置翻译服务，点「开始翻译」，在系统提示里允许共享整个屏幕。Booth 默认暂停，方便先选好语言和音量。
2. 点「画中画」，切到视频 App，再用画中画的播放键开始翻译。播放和暂停只控制 Booth，视频由原播放器控制。
3. 回到 Booth 调整设置、结束翻译或导出字幕。跨应用音频和后台画中画仍待真机验证，受保护的视频可能没有声音。

每人使用自己的火山引擎凭据，可在「翻译服务设置」里删除本机凭据和术语。[iPhone 版隐私说明](docs/ios/privacy.md)

iPhone Air 模拟器截图 · [首页](docs/ios/home.png) · [双语预览](docs/ios/preview.png) · [横屏字幕](docs/ios/landscape.png)

### macOS

1. 在底栏选语言和「语音同传」或「仅字幕」，点「开始翻译」并允许录制系统音频。点扬声器可调译音、保留原声。
2. 看视频时，打开「浮动字幕」再切回播放器。鼠标移到字幕上就能暂停翻译、调音量和字号。菜单栏也能控制翻译。
3. 用 `⌘ F` 搜索字幕，点「导出」保存到下载文件夹。暂停、切换语言或断线重连都会保留记录。

在主窗口按 `⌘ Enter` 开始、暂停或继续，`⇧ ⌘ Enter` 结束，`⇧ ⌘ P` 开关浮动字幕。

![Mac 版双语字幕](docs/booth.png)

## 常见问题

**听得到声音却没有字幕？** Android 在齿轮菜单点「检测系统音频」，再播放视频。部分应用和受保护内容禁止采集。Mac 请在「系统设置 → 隐私与安全性」检查系统音频录制权限，授权后重启 Booth。

**如何保留字幕？** 字幕只在内存中保存。退出、更新或开始下一次翻译前，请导出 TXT、SRT 或 JSON。

**哪些数据会发送出去？** 实时翻译会把系统播放的音频发送给火山引擎。英译中还会发送你填写的术语，测试连接时也会发送。Android 和 iPhone 版只接收系统音频，不采集麦克风声音或屏幕画面。凭据在 Android 上加密保存，在 iPhone 上存入本机钥匙串，在 Mac 上以明文保存在 `~/.booth/config.json`。

[版本记录](https://github.com/sakinijino/booth/releases) · [反馈问题](https://github.com/sakinijino/booth/issues) · [构建与测试](CONTRIBUTING.md)
