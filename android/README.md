# Booth for Android

Android 10（API 29）及以上。使用系统播放采集和悬浮窗，手机竖屏显示上下布局，宽屏显示双栏。语音同传会保留播放器原声，译音音量可独立调节。

## 先验证目标应用

1. 首次打开可直接点 **体验离线字幕**。它回放十组英译中字幕，不申请音频权限。
2. 点 **浮动字幕**。在系统设置中找到 Booth，允许“显示在其他应用上层”，然后返回应用。此授权可选，部分系统页面或受保护应用会隐藏浮窗。
3. 点 **实时字幕 → ⋯ → 检测系统音频**，同意系统录音与共享提示，切到目标应用并播放有声内容。检测最长 30 秒，也可在通知中提前停止。检测使用本地 PCM 缓冲区，只判断是否收到非零采样，不保存、不上传。关闭其他播放源可以避免误判。
4. 在 Booth 中配置火山同传密钥，点 **测试连接** 并保存。选好源语言和目标语言，点 **开始翻译**。每次实时翻译都需要重新确认系统共享提示。
5. 拖动浮窗标题栏移动，点 **Aa** 切换字号。向上滚动可回看最近 30 条字幕。点 × 隐藏浮窗，翻译仍然继续。可在通知或主界面停止，回到主界面导出。

<img src="../docs/android/check.png" width="288" alt="跨应用检测到测试音源的播放音频">

### 权限和隐私

- Android 的 [AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture) 要求录音权限，并通过 [MediaProjection](https://developer.android.com/media/grow/media-projection) 逐次授权。界面可能写着“麦克风”和“共享屏幕”。Booth 只创建播放音频采集器，不读取麦克风，不创建用于画面采集的虚拟显示器。
- 只允许同一用户资料下、允许播放采集的媒体、游戏或未指定用途的音频。通话音轨、部分受保护视频和禁止采集的应用不可用。原声可以听见，并不一定意味着 Booth 能采集。没有声音时不会自动改录麦克风。
- 实时翻译可能同时发送多个应用的声音。尽量在播放前暂停无关音源。Android 13 起可授权通知，以便快速停止。系统撤销共享时会停止采集。锁屏或系统节电策略也可能使会话结束。
- API Key 和旧版凭据在应用私有目录中加密保存，密钥由 Android Keystore 管理。清除应用数据会移除本机配置。导出 TXT、SRT 和 JSON 使用系统下载目录，无需访问整个存储空间。

### 开发与验证

从仓库根目录执行。也可直接在 Android Studio 中打开 `android/` 并选择 **app**。Gradle 自动获取匹配平台的 protoc，Android 构建不依赖 Rust 或 Node。

```bash
./scripts/booth android check
./scripts/booth android install
./scripts/booth android device-test
```

Windows 使用 `cd android` 和 `gradlew.bat :app:assembleDebug`。设备测试应使用专用模拟器或测试机。应用包名为 `com.sakinijino.booth`。调试包使用本机 debug 签名，正式分发需要自行配置签名。

**复现跨应用测试**　仅在测试设备上运行 `android/gradlew -p android :audio-fixture:installDebug`，安装独立的「Booth 测试音源」。先在 Booth 开启悬浮窗并启动检测，再打开测试音源，点播放。浮窗应从等待状态转为“已检测到播放音频”。检测结束后检查系统共享标记和通知是否消失。此模块仅供开发验证，不随主应用安装。
