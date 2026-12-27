package com.sakinijino.booth

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.view.Window
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import androidx.core.content.FileProvider

class UpdateProvider : FileProvider()

internal class UpdateDialog(private val host: MainActivity, private val updates: AppUpdates) {
    private val ink = host.ink
    private val dialog = Dialog(host)
    private val status = host.label("", 15)
    private val detail = host.label("", 14, ink.secondary)
    private val progress = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal)
    private val check = Action(host, "立即检查", onClick = updates::checkNow)
    private var installAfterDownload = false
    private val install = Action(host, "安装", size = 15) {
        if (updates.apk?.isFile == true) installApk()
        else {
            installAfterDownload = true
            updates.download()
        }
    }

    fun show(onDismiss: () -> Unit) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val body = host.column().apply {
            background = host.rounded(ink.surface, 24)
            paddingDp(24, 20)
            put(host.row().apply {
                gravity = android.view.Gravity.START
                put(host.appName(24), WRAP)
                put(host.label(updates.current, 16, ink.secondary).apply { paddingDp(10, 0) }, WRAP)
            })
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            put(status, top = 14)
            put(detail, top = 6)
            put(progress, MATCH, 12, top = 8)
            install.style(ink.onTeal, ink.teal)
            put(install, MATCH, 48, top = 14)
            put(View(host).apply { setBackgroundColor(ink.line) }, MATCH, 1, top = 20)
            put(Switch(host).apply {
                text = "自动检查更新"
                textSize = 16f
                setTextColor(ink.text)
                isChecked = updates.automatic
                setOnCheckedChangeListener { _, value -> updates.setAutomatic(value) }
            }, MATCH, 48, top = 8)
            put(host.label("打开 Booth 时每天检查一次。有新版会在设置旁显示红点，安装前需你确认。", 14, ink.secondary))
            check.style(ink.teal, ink.soft)
            put(check, MATCH, 48, top = 18)
            put(host.row().apply {
                put(Action(host, "浏览器下载 APK ↗") {
                    runCatching {
                        host.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$RELEASES/latest")))
                    }.onFailure { host.notifyUser("请用浏览器打开 $RELEASES/latest") }
                }.apply { style(ink.teal); gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL }, 0, 48, 1f)
                put(Action(host, "完成") { dismiss() }.apply { style(ink.teal) }, 60, 48)
            }, top = 6)
        }
        dialog.setContentView(ScrollView(host).apply { addView(body) })
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(host.dip(minOf(380, host.resources.configuration.screenWidthDp - 32)), WRAP)
        }
        dialog.setOnDismissListener { onDismiss() }
        render()
        dialog.show()
    }

    fun dismiss() = dialog.dismiss()

    fun render() {
        val release = updates.release
        val percent = updates.progress
        val ready = updates.apk?.isFile == true
        val last = updates.lastSuccess
        status.text = when {
            percent == 100 -> "正在验证安装包…"
            percent != null -> "正在下载 ${release?.version}  ·  $percent%"
            updates.busy -> "正在检查更新…"
            release != null -> "发现新版本 ${release.version}"
            updates.error != null -> "无法获取最新版本"
            last == 0L -> "尚未检查更新"
            else -> "已是最新版"
        }
        detail.text = when {
            updates.busy -> ""
            updates.error != null -> updates.error
            release != null && Booth.active -> "请先停止当前会话，再安装更新。"
            ready && !host.packageManager.canRequestPackageInstalls() -> "已验证签名。请允许 Booth 安装应用，返回后再点「安装」。"
            ready -> "安装包已验证，点「安装」后按系统提示确认。"
            release != null && Booth.entries.isNotEmpty() -> "更新会重启 Booth。请先导出需要保留的字幕。"
            release != null -> "安装包来自 GitHub，下载后将校验签名。"
            last == 0L -> "从 GitHub 检查正式版，无需登录。"
            else -> "上次检查  " + DateUtils.formatDateTime(host, last, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)
        }
        detail.visible(detail.text.isNotEmpty())
        detail.setTextColor(if (updates.error == null) ink.secondary else ink.danger)
        progress.visible(updates.busy)
        progress.isIndeterminate = percent == null || percent == 100
        progress.progress = percent ?: 0
        check.available(!updates.busy)
        install.visible(release != null)
        install.available(!updates.busy && !Booth.active)
        if (release != null) install.update(if (ready) "安装" else "下载并更新到 ${release.version}")
        if (installAfterDownload && !updates.busy) {
            installAfterDownload = false
            if (ready && dialog.window?.decorView?.hasWindowFocus() == true) installApk()
        }
    }

    private fun installApk() {
        val apk = updates.apk ?: return
        if (Booth.active) return
        try {
            if (!host.packageManager.canRequestPackageInstalls()) {
                host.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${host.packageName}")))
                return
            }
            val uri = FileProvider.getUriForFile(host, "${host.packageName}.updates", apk)
            host.startActivity(Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            host.notifyUser("无法打开系统安装程序，请在浏览器中下载 APK。")
        }
    }
}
