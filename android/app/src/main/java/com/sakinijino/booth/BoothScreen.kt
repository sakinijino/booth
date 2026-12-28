package com.sakinijino.booth

import android.app.AlertDialog
import android.app.NotificationManager
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

internal class BoothScreen(private val host: MainActivity) : LinearLayout(host) {
    private val ink = host.ink
    private val status = host.label("", 12)
    private val dot = View(host)
    val settings = SettingsMenu(host)
    private val summary = host.label("", 16, bold = true)
    private val hint = host.label("", 13, ink.secondary)
    private val launch = Action(host, "配置翻译服务", R.drawable.ui_settings, 16, onClick = host::primaryAction)
    private val controls = Action(host, "翻译控制", R.drawable.ui_settings, 16, onClick = host::openControls)
    private val alert = host.label("", 13)
    private val transcript = TranscriptView(host)
    private var lastPhase: Phase? = null
    private var lastConfig: BoothConfig? = null
    private var lastOverlay = false
    private var lastWaiting = false
    private var notificationsEnabled = true
    private var offerNotifications = false

    init {
        orientation = VERTICAL
        setBackgroundColor(ink.base)
        val screen = resources.configuration
        val split = screen.screenWidthDp >= 700 || screen.screenWidthDp >= 550 && screen.screenHeightDp < 500
        val compact = screen.screenHeightDp < 620
        val outer = host.column().apply {
            val margin = maxOf(if (screen.screenWidthDp < 360) 10 else 18, (screen.screenWidthDp - 1080) / 2)
            setPadding(host.dip(margin), 0, host.dip(margin), host.dip(if (compact) 8 else 16))
        }
        put(outer, MATCH, MATCH)
        outer.put(header(), MATCH, if (compact) 56 else 72)
        val actions = host.column().apply {
            put(launchCard())
            put(alert, top = 10)
        }
        alert.apply {
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            paddingDp(14, 10)
            setOnClickListener {
                if (offerNotifications) host.openNotificationSettings()
                else AlertDialog.Builder(host).setMessage(text).setPositiveButton("关闭", null).show()
            }
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        if (split) {
            val body = host.row()
            outer.put(body, MATCH, 0, 1f)
            body.put(ScrollView(host).apply { addView(actions) }, (screen.screenWidthDp * .42f).toInt().coerceIn(265, 360), MATCH)
            body.put(View(host), 14)
            body.put(transcript, 0, MATCH, 1f)
        } else {
            // On small screens preserve room for the transcript even when errors or large text wrap.
            outer.put(object : ScrollView(host) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val maxHeight = MeasureSpec.getSize(heightMeasureSpec) / 2
                    super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
                }
            }.apply { addView(actions) })
            outer.put(transcript, MATCH, 0, 1f, if (compact) 8 else 14)
        }
    }

    private fun header() = host.row().apply {
        put(ImageView(host).apply { setImageResource(R.drawable.ui_logo) }, 35, 35)
        put(host.row().apply {
            put(host.appName().apply { paddingDp(10, 0) }, WRAP)
            put(dot, 7, 7)
            put(status.apply {
                paddingDp(6, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, 0, WRAP, 1f)
        }, 0, WRAP, 1f)
        put(settings, 48, 48)
    }

    private fun launchCard() = host.column().apply {
        card(ink)
        paddingDp(16, 16)
        summary.gravity = Gravity.CENTER
        hint.gravity = Gravity.CENTER
        put(summary)
        put(hint, top = 6)
        controls.style(ink.onTeal, ink.teal)
        put(controls, MATCH, 50, top = 14)
        put(launch, MATCH, 50, top = 14)
    }

    fun refreshNotificationAccess() {
        val enabled = host.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        if (enabled != notificationsEnabled) {
            notificationsEnabled = enabled
            render()
        }
    }

    fun render() {
        val phase = Booth.phase
        val c = Booth.config
        if (lastPhase != phase || lastConfig != c || lastOverlay != Booth.overlayVisible ||
            lastWaiting != Booth.waitingForPlayback) {
            renderControls(c, phase)
            lastConfig = c
            lastPhase = phase
            lastOverlay = Booth.overlayVisible
            lastWaiting = Booth.waitingForPlayback
        }
        val error = phase == Phase.ERROR
        val warning = error || phase == Phase.RECONNECTING || Booth.silent
        val label = when {
            error -> "翻译异常"
            phase == Phase.RECONNECTING -> "正在重连"
            Booth.silent -> "等待声音"
            phase == Phase.IDLE && !c.ready -> "待配置"
            else -> Booth.status
        }
        if (status.text != label) {
            status.text = label
            val fg = if (warning) ink.danger else if (Booth.active) ink.teal else ink.secondary
            dot.background = host.rounded(fg, 6)
            status.setTextColor(fg)
        }
        offerNotifications = !notificationsEnabled && Booth.canPause && !warning
        val note = when {
            warning -> Booth.status
            offerNotifications -> "通知已关闭，轻点开启通知栏控制。"
            else -> Booth.captureResult
        }
        alert.visible(note != null)
        if (note != null && alert.text != note) {
            alert.text = note
            alert.background = host.rounded(if (error) ink.blush else ink.soft, 12)
            alert.setTextColor(if (error) ink.danger else ink.teal)
        }
        transcript.refresh()
    }

    private fun renderControls(c: BoothConfig, phase: Phase) {
        val check = phase == Phase.CHECKING
        val fallback = Booth.canPause && !Booth.overlayVisible
        val mode = if (c.mode == "s2s") "语音同传" else "仅字幕"
        summary.text = when {
            check -> "检测系统音频"
            !c.ready -> "翻译其他应用播放的声音"
            else -> "${languages[c.source] ?: c.source} → ${languages[c.target] ?: c.target}  ·  $mode"
        }
        hint.text = when {
            check -> "请播放一段音频。仅在本机检测，最长 30 秒。"
            phase == Phase.STOPPING -> "正在接收最后一句字幕…"
            !c.ready -> "首次使用需配置火山引擎 AST 服务。"
            fallback -> "悬浮窗未开启，可在这里控制翻译。"
            Booth.waitingForPlayback -> "播放媒体时自动翻译，也可以点浮窗播放键。"
            phase == Phase.PAUSED -> "已暂停采集，轻点浮窗中的播放键继续。"
            !Booth.active && PlaybackLink.enabled(host) -> "启动后先暂停，播放媒体时自动翻译。"
            !Booth.active -> "启动后先暂停，在浮窗里点播放开始翻译。"
            else -> "轻点悬浮字幕调设置，长按缩成悬浮球。"
        }
        controls.visible(fallback)
        launch.available(phase != Phase.STOPPING)
        if (Booth.active) {
            launch.style(ink.danger, ink.blush)
            launch.update(when (phase) {
                Phase.CHECKING -> "停止检测"
                Phase.STOPPING -> "正在停止"
                else -> "停止翻译"
            }, R.drawable.ui_stop)
        } else {
            launch.style(ink.onTeal, ink.teal)
            if (c.ready) launch.update("开始翻译", R.drawable.ui_play)
            else launch.update("配置翻译服务", R.drawable.ui_settings)
        }
    }
}
