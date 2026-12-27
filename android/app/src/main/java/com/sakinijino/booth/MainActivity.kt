package com.sakinijino.booth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Toast
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

@Suppress("DEPRECATION")
class MainActivity : Activity() {
    internal val appearance by lazy { Appearance.load(this) }
    internal val ink by lazy { appearance.palette(resources.configuration.uiMode) }
    private lateinit var screen: BoothScreen
    private var unsubscribe: (() -> Unit)? = null
    private var waitingForOverlay = false
    private var serviceSettings: ServiceSettings? = null
    private var appearanceDialog: AlertDialog? = null
    private val updates get() = (application as BoothApplication).updates
    private var updateDialog: UpdateDialog? = null
    private var unsubscribeUpdates: (() -> Unit)? = null
    internal var demoHistory = false
        private set

    override fun onCreate(state: Bundle?) {
        setTheme(ink.style)
        super.onCreate(state)
        waitingForOverlay = state?.getBoolean("overlay") == true
        demoHistory = state?.getBoolean("demo") == true
        screen = BoothScreen(this)
        setContentView(screen)
        if (state?.getBoolean("updates") == true) openUpdates()
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (ink == Ink.LIGHT) mask else 0, mask)
            screen.setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        } else {
            window.statusBarColor = ink.base
            window.navigationBarColor = ink.base
            window.decorView.systemUiVisibility = if (ink == Ink.LIGHT) {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            } else 0
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("overlay", waitingForOverlay)
        outState.putBoolean("demo", demoHistory)
        outState.putBoolean("updates", updateDialog != null)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        unsubscribeUpdates = updates.listen {
            screen.settings.showBadge(updates.release != null)
            updateDialog?.render()
        }
        updates.checkIfDue()
        var wasActive = Booth.active
        unsubscribe = Booth.listen {
            if (Booth.phase == Phase.DEMO) demoHistory = true
            if (Booth.phase == Phase.LIVE || Booth.entries.isEmpty() && !Booth.active) demoHistory = false
            screen.render()
            if (wasActive != Booth.active) {
                wasActive = Booth.active
                updateDialog?.render()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (waitingForOverlay) {
            waitingForOverlay = false
            if (Settings.canDrawOverlays(this)) displayOverlay()
            else notifyUser("未开启悬浮窗，仍可在 Booth 内查看字幕")
        }
    }

    override fun onStop() {
        unsubscribeUpdates?.invoke()
        unsubscribeUpdates = null
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    internal fun toggleOverlay() {
        when {
            Booth.overlayVisible -> Booth.showOverlay(false)
            Settings.canDrawOverlays(this) -> displayOverlay()
            else -> AlertDialog.Builder(this)
                .setTitle("开启浮动字幕")
                .setMessage("允许 Booth 显示在其他应用上层，就能边看视频边读字幕。请在系统设置中找到 Booth 并开启权限，然后返回这里。")
                .setNegativeButton("取消", null)
                .setPositiveButton("前往设置") { _, _ ->
                    waitingForOverlay = true
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        waitingForOverlay = false
                        notifyUser("请在系统设置中允许 Booth 显示在其他应用上层")
                    }
                }.show()
        }
    }

    private fun displayOverlay() {
        if (!Booth.showOverlay(true)) notifyUser("无法显示浮动字幕，请检查悬浮窗权限")
    }

    internal fun save(config: BoothConfig): Boolean {
        try {
            Booth.save(config)
            return true
        } catch (_: Exception) {
            notifyUser("设置保存失败，请重试")
            screen.render()
            return false
        }
    }

    internal fun openSettings() {
        if (!Booth.active) {
            serviceSettings = ServiceSettings(this).also { it.show { serviceSettings = null } }
        }
    }

    internal fun chooseAppearance() {
        val options = Appearance.entries
        appearanceDialog = AlertDialog.Builder(this)
            .setTitle("外观")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOf(appearance)) { dialog, index ->
                dialog.dismiss()
                val choice = options[index]
                if (choice != appearance) {
                    choice.save(this)
                    recreate()
                }
            }
            .setNegativeButton("取消", null)
            .setOnDismissListener { appearanceDialog = null }
            .show()
    }

    internal fun openUpdates() {
        if (updateDialog == null) {
            updateDialog = UpdateDialog(this, updates).also { it.show { updateDialog = null } }
        }
    }

    override fun onDestroy() {
        appearanceDialog?.dismiss()
        updateDialog?.dismiss()
        serviceSettings?.dismiss()
        super.onDestroy()
    }

    internal fun primaryAction() {
        when {
            Booth.active -> Booth.stop()
            !Booth.config.ready -> openSettings()
            else -> confirmReplacement { explainCapture() }
        }
    }

    private fun confirmReplacement(continueAction: () -> Unit) {
        if (Booth.active) return
        if (Booth.entries.isEmpty() || demoHistory) continueAction()
        else AlertDialog.Builder(this)
            .setTitle("开始新的会话？")
            .setMessage("当前字幕将被清空。如果需要保留，请先导出。")
            .setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ -> continueAction() }.show()
    }

    internal fun demo() = confirmReplacement { Booth.startDemo() }

    internal fun clearHistory() {
        if (Booth.active) return
        AlertDialog.Builder(this)
            .setTitle("清空当前字幕？")
            .setMessage("清空后无法恢复。如果需要保留，请先导出。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ -> if (!Booth.active) Booth.clear() }.show()
    }

    internal fun checkAudio() = explainCapture(true)

    private fun explainCapture(checkOnly: Boolean = false) {
        AlertDialog.Builder(this)
            .setTitle(if (checkOnly) "检测系统音频" else "翻译设备正在播放的声音")
            .setMessage(
                if (checkOnly) "授权后请切换到目标应用并播放一段视频。Booth 会在本机检测 30 秒。可通过浮动字幕查看结果，或返回此处查看。\n\n只检测播放音频，不采集麦克风或画面，不保存、不上传。"
                else "Booth 会将允许采集的应用音频发送至火山引擎，可能产生费用。请确保已获得许可。\n\n" +
                    "Android 会请求麦克风和屏幕共享权限。Booth 只采集播放音频，不录制麦克风或画面。部分应用会限制采集。\n\n" +
                    "切换应用后翻译会继续。可在通知或 Booth 中停止翻译。"
            )
            .setNegativeButton("取消", null)
            .setPositiveButton("继续") { _, _ ->
                val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
                val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isEmpty()) requestProjection(checkOnly)
                else requestPermissions(missing.toTypedArray(), if (checkOnly) TEST_AUDIO else AUDIO)
            }.show()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if ((code != AUDIO && code != TEST_AUDIO) || grants.isEmpty()) return
        // Notification permission is optional, playback capture permission is mandatory.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestProjection(code == TEST_AUDIO)
        } else {
            AlertDialog.Builder(this)
                .setTitle("需要录音权限")
                .setMessage("Android 要求授予麦克风权限，才能采集应用播放的音频。授权后请重新开始翻译。")
                .setNegativeButton("取消", null)
                .setPositiveButton("应用设置") { _, _ ->
                    runCatching {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }.onFailure { notifyUser("请在系统设置中授予 Booth 麦克风权限") }
                }.show()
        }
    }

    private fun requestProjection(checkOnly: Boolean) {
        try {
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            startActivityForResult(intent, if (checkOnly) TEST_PROJECTION else PROJECTION)
        } catch (_: Exception) {
            notifyUser("无法请求屏幕共享，请检查设备的录制限制")
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if ((code != PROJECTION && code != TEST_PROJECTION) || Booth.active) return
        if (result != RESULT_OK || data == null) {
            notifyUser("未授权屏幕共享，未开始翻译")
            return
        }
        try {
            CaptureService.start(this, result, data, code == TEST_PROJECTION)
        } catch (_: Exception) {
            notifyUser("无法启动音频采集，请重试")
        }
    }

    internal fun export() {
        val options = arrayOf("复制全文", "纯文本  ·  TXT", "视频字幕  ·  SRT", "结构化数据  ·  JSON")
        AlertDialog.Builder(this)
            .setTitle(if (Booth.config.showSource) "导出双语字幕" else "仅导出译文")
            .setItems(options) { _, i ->
                val format = arrayOf("txt", "txt", "srt", "json")[i]
                val text = Booth.export(format)
                when {
                    text.isBlank() -> notifyUser(if (format == "srt") "还没有带时间码的完整字幕" else "还没有完整字幕")
                    i == 0 -> runCatching {
                        val clipboard = checkNotNull(getSystemService(ClipboardManager::class.java))
                        clipboard.setPrimaryClip(ClipData.newPlainText("Booth", text))
                        notifyUser("已复制字幕")
                    }.onFailure { notifyUser("复制失败，请尝试导出文件") }
                    else -> writeDownload(applicationContext, format, text)
                }
            }
            .setNegativeButton("取消", null).show()
    }

    internal fun notifyUser(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val AUDIO = 1
        const val PROJECTION = 2
        const val TEST_AUDIO = 3
        const val TEST_PROJECTION = 4
    }
}

// Publish the file only after writing succeeds. MediaStore handles duplicate names.
private fun writeDownload(context: Context, format: String, text: String) {
    thread(name = "Booth export") {
        val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "Booth-$stamp.$format")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
            put(MediaStore.Downloads.MIME_TYPE, when (format) {
                "srt" -> "application/x-subrip"
                "json" -> "application/json"
                else -> "text/plain"
            })
        }
        val resolver = context.contentResolver
        val result = runCatching {
            val uri = checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).bufferedWriter().use { it.write(text) }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) > 0)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
        context.mainExecutor.execute {
            val msg = if (result.isSuccess) "字幕已保存到下载文件夹" else "导出失败，请检查可用空间"
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }
}
