package com.sakinijino.booth

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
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
    private enum class OverlayRequest { START, PREVIEW, RESTORE }
    private var waitingForOverlay: OverlayRequest? = null
    private var minimizeAfterLaunch = false
    private var resumed = false
    private var controlsDialog: Dialog? = null
    private var controlsForSession = false
    private var prompt: AlertDialog? = null
    private var serviceSettings: ServiceSettings? = null
    private var appearanceDialog: AlertDialog? = null
    private val updates get() = (application as BoothApplication).updates
    private var updateDialog: UpdateDialog? = null
    private var unsubscribeUpdates: (() -> Unit)? = null

    override fun onCreate(state: Bundle?) {
        setTheme(ink.style)
        super.onCreate(state)
        waitingForOverlay = state?.getString("overlayRequest")?.let { OverlayRequest.valueOf(it) }
        minimizeAfterLaunch = lastNonConfigurationInstance == true
        screen = BoothScreen(this)
        setContentView(screen)
        if (state?.getBoolean("updates") == true) openUpdates()
        if (state?.getBoolean("controls") == true && state.getBoolean("session") == Booth.active &&
            !Booth.overlayVisible) openControls()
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

    // Retain the launch gesture across rotation, never across process death or a later visit.
    override fun onRetainNonConfigurationInstance(): Any = minimizeAfterLaunch

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("overlayRequest", waitingForOverlay?.name)
        outState.putBoolean("updates", updateDialog != null)
        outState.putBoolean("controls", controlsDialog?.isShowing == true)
        outState.putBoolean("session", controlsForSession)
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
            if (controlsForSession != Booth.active && controlsDialog != null) {
                controlsDialog?.dismiss()
                controlsDialog = null
            }
            screen.render()
            if (wasActive != Booth.active) {
                wasActive = Booth.active
                updateDialog?.render()
            }
            minimizeIfReady()
        }
    }

    override fun onResume() {
        super.onResume()
        screen.refreshNotificationAccess()
        waitingForOverlay?.let { request ->
            waitingForOverlay = null
            completeOverlayRequest(request)
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        resumed = true
        minimizeIfReady()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // An explicit return via the launcher or notification wins over a delayed service start.
        minimizeAfterLaunch = false
    }

    // The projection service can start either before or after the permission UI has gone away.
    private fun minimizeIfReady() {
        if (!minimizeAfterLaunch || !resumed || !Booth.active) return
        minimizeAfterLaunch = false
        if (!Booth.canPause || !Booth.overlayVisible || isFinishing || isDestroyed) return
        // Only background our own task. A platform refusal must not interrupt capture.
        runCatching { moveTaskToBack(false) }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) minimizeAfterLaunch = false
        unsubscribeUpdates?.invoke()
        unsubscribeUpdates = null
        unsubscribe?.invoke()
        unsubscribe = null
        super.onStop()
    }

    internal fun dismissPreview() {
        if (!Booth.active && Booth.overlayVisible) Booth.showOverlay(false)
    }

    internal fun previewCaptions() = requestOverlay(OverlayRequest.PREVIEW)

    internal fun restoreOverlay() = requestOverlay(OverlayRequest.RESTORE)

    internal fun openNotificationSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }.onFailure { notifyUser("请在系统设置中开启 Booth 的通知权限") }
    }

    internal fun openControls() {
        if (controlsDialog?.isShowing == true || Booth.phase == Phase.STOPPING || Booth.phase == Phase.CHECKING) return
        controlsForSession = Booth.active
        controlsDialog = showInAppControls(this)
    }

    private fun requestOverlay(request: OverlayRequest) {
        if (Settings.canDrawOverlays(this)) return completeOverlayRequest(request)
        prompt = AlertDialog.Builder(this)
            .setTitle("开启悬浮字幕")
            .setMessage("允许 Booth 显示在其他应用上层，就能边看视频边调整字幕和翻译设置。请在系统设置中找到 Booth，开启权限后返回。")
            .setNegativeButton("取消", null)
            .setNeutralButton("仅在应用内") { _, _ -> completeOverlayRequest(request) }
            .setPositiveButton("前往设置") { _, _ ->
                waitingForOverlay = request
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    waitingForOverlay = null
                    notifyUser("无法打开悬浮窗设置，仍可在 Booth 内使用")
                    completeOverlayRequest(request)
                }
            }.show()
    }

    private fun completeOverlayRequest(request: OverlayRequest) {
        when (request) {
            OverlayRequest.START -> if (!Booth.active) explainCapture()
            OverlayRequest.PREVIEW -> if (!Booth.active && !Booth.previewOverlay()) openControls()
            OverlayRequest.RESTORE -> if (Booth.active && Booth.phase != Phase.STOPPING) {
                if (!Booth.restoreOverlay()) openControls()
            }
        }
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
        prompt?.dismiss()
        controlsDialog?.dismiss()
        appearanceDialog?.dismiss()
        updateDialog?.dismiss()
        serviceSettings?.dismiss()
        super.onDestroy()
    }

    internal fun primaryAction() {
        dismissPreview()
        when {
            Booth.active -> Booth.stop()
            !Booth.config.ready -> openSettings()
            else -> requestOverlay(OverlayRequest.START)
        }
    }

    internal fun clearHistory() {
        if (Booth.active) return
        prompt = AlertDialog.Builder(this)
            .setTitle("清空当前字幕？")
            .setMessage("清空后无法恢复。如果需要保留，请先导出。")
            .setNegativeButton("取消", null)
            .setPositiveButton("清空") { _, _ -> if (!Booth.active) Booth.clear() }.show()
    }

    internal fun checkAudio() = explainCapture(true)

    private fun explainCapture(checkOnly: Boolean = false) {
        if (Booth.active) return
        val message = buildString {
            if (checkOnly) {
                append("授权后请切换到目标应用并播放一段视频。Booth 会在本机检测 30 秒，不保存、不上传。")
            } else {
                append("授权后先暂停。")
                if (PlaybackLink.enabled(this@MainActivity)) {
                    append("已开启播放器联动，媒体开始播放时会自动翻译。")
                } else {
                    append("点播放键开始翻译。")
                }
                append("翻译时会将允许采集的应用音频发送至火山引擎，可能产生费用。请确保已获得许可。")
            }
            append("\n\nAndroid 会请求麦克风和屏幕共享权限。Booth 只采集播放音频，不录制麦克风或画面。")
            if (!Settings.canDrawOverlays(this@MainActivity)) {
                append("\n\n未开启悬浮字幕，请返回 Booth 查看和控制。")
            } else if (!checkOnly) {
                append("\n\n浮窗显示后，Booth 会退到后台。可在浮窗、通知或 Booth 中结束翻译。")
            }
            if (!checkOnly && Booth.entries.isNotEmpty()) {
                append("\n\n开始采集音频时会清空上次的字幕。如需保留，请先导出。")
            }
        }
        prompt = AlertDialog.Builder(this)
            .setTitle(if (checkOnly) "检测系统音频" else "翻译设备正在播放的声音")
            .setMessage(message)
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
            prompt = AlertDialog.Builder(this)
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
        minimizeAfterLaunch = false
        if (result != RESULT_OK || data == null) {
            notifyUser("未授权屏幕共享，未开始翻译")
            return
        }
        try {
            CaptureService.start(this, result, data, code == TEST_PROJECTION)
            minimizeAfterLaunch = code == PROJECTION
        } catch (_: Exception) {
            notifyUser("无法启动音频采集，请重试")
        }
    }

    internal fun export() {
        dismissPreview()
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
