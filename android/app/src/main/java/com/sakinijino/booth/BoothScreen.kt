package com.sakinijino.booth

import android.app.AlertDialog
import android.app.NotificationManager
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal class BoothScreen(private val host: MainActivity) : LinearLayout(host) {
    private val ink = host.ink
    private val status = host.label("", 12).apply {
        paddingDp(6, 0)
        fitSingleLine(11)
    }
    private val dot = View(host)
    private val statusArea = host.row()
    private val arrow = host.getDrawable(R.drawable.ui_down)?.mutate()?.apply {
        setBounds(0, 0, host.dip(16), host.dip(16))
    }
    val settings = SettingsMenu(host)
    private val launch = Action(host, "配置翻译服务", R.drawable.ui_settings, 16, onClick = host::primaryAction)
    private val controls = Action(host, "翻译控制", R.drawable.ui_settings, 16, onClick = host::openControls)
    private val gap = View(host)
    private val transcript = TranscriptView(host)
    private var lastPhase: Phase? = null
    private var lastReady = false
    private var lastOverlay = false
    private var notificationsEnabled = true
    private val offerNotifications get() = !notificationsEnabled && Booth.canPause

    init {
        orientation = VERTICAL
        setBackgroundColor(ink.base)
        val screen = resources.configuration
        val compact = screen.screenHeightDp < 620
        val margin = maxOf(if (screen.screenWidthDp < 360) 10 else 18, (screen.screenWidthDp - 840) / 2)
        val outer = host.column().apply {
            setPadding(host.dip(margin), 0, host.dip(margin), host.dip(if (compact) 8 else 16))
        }
        put(outer, MATCH, MATCH)
        outer.put(header(), MATCH, if (compact) 56 else 72)
        outer.put(transcript, MATCH, 0, 1f)
        // Only the transcript scrolls. Both actions remain reachable without overlay permission.
        outer.put(host.row().apply {
            controls.style(ink.onTeal, ink.teal, 14)
            controls.fitCaption()
            launch.fitCaption()
            put(controls, 0, MATCH, 1f)
            put(gap, 10, 1)
            put(launch, 0, MATCH, 1f)
        }, MATCH, 52, top = if (compact) 8 else 14)
    }

    private fun header() = host.row().apply {
        put(ImageView(host).apply { setImageResource(R.drawable.ui_logo) }, 35, 35)
        put(host.appName().apply {
            paddingDp(10, 0)
            // Keep the wordmark compact enough to leave space for the session status.
            maxWidth = host.dip(114)
            fitSingleLine(19)
        }, WRAP)
        put(statusArea.apply {
            put(dot, 7, 7)
            put(status, WRAP)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener { showDetails() }
            setOnLongClickListener {
                showDetails()
                true
            }
        }, 0, 48, 1f)
        put(settings, 48, 48)
    }

    fun refreshNotificationAccess() {
        val enabled = host.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true
        if (enabled != notificationsEnabled) {
            notificationsEnabled = enabled
            renderStatus()
        }
    }

    fun render() {
        val phase = Booth.phase
        val ready = Booth.config.ready
        if (lastPhase != phase || lastReady != ready || lastOverlay != Booth.overlayVisible) {
            renderControls(ready, phase)
            lastReady = ready
            lastPhase = phase
            lastOverlay = Booth.overlayVisible
        }
        renderStatus()
        transcript.refresh()
    }

    private fun details(): String? = when (Booth.phase) {
        Phase.ERROR -> Booth.status
        Phase.RECONNECTING -> Booth.statusDetail
        Phase.IDLE -> Booth.captureResult
        Phase.LIVE -> Booth.status.takeIf { Booth.silent }
        else -> null
    }

    private fun showDetails() {
        val message = listOfNotNull(
            details(),
            "通知已关闭，开启后可以从通知栏控制翻译。".takeIf { offerNotifications }
        ).joinToString("\n\n")
        if (message.isEmpty()) return
        val dialog = AlertDialog.Builder(host)
            .setTitle(status.text)
            .setMessage(message)
            .setPositiveButton("关闭", null)
        if (offerNotifications) dialog.setNeutralButton("开启通知") { _, _ -> host.openNotificationSettings() }
        dialog.show().findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
    }

    private fun renderStatus() {
        val label = when (Booth.phase) {
            Phase.IDLE -> when {
                Booth.captureResult == null -> ""
                Booth.heardAudio -> "检测成功"
                else -> "未检测到声音"
            }
            // Show a short actionable cause (e.g. 翻译额度已用完), never a raw log ID.
            Phase.ERROR -> Booth.status.substringBefore('，', "").substringBefore('（')
                .takeIf { it.length in 2..7 } ?: "翻译异常"
            Phase.LIVE -> if (Booth.silent) "等待声音" else Booth.status
            else -> Booth.status
        }
        val actionable = details() != null || offerNotifications
        if (status.text == label && statusArea.isClickable == actionable) return
        val fg = when (Booth.phase) {
            Phase.ERROR -> ink.danger
            Phase.RECONNECTING -> if (ink == Ink.DARK) 0xffebc284.toInt() else 0xff915e0b.toInt()
            else -> ink.teal
        }
        status.text = label
        status.setTextColor(fg)
        dot.visible(label.isNotEmpty())
        dot.background = host.rounded(fg, 6)
        arrow?.setTint(fg)
        status.setCompoundDrawablesRelative(null, null, if (actionable) arrow else null, null)
        statusArea.isClickable = actionable
        statusArea.isLongClickable = actionable
        statusArea.isFocusable = actionable
        statusArea.contentDescription = if (actionable) "$label，查看详情" else null
    }

    private fun renderControls(ready: Boolean, phase: Phase) {
        val fallback = Booth.canPause && !Booth.overlayVisible
        controls.visible(fallback)
        gap.visible(fallback)
        launch.available(phase != Phase.STOPPING)
        if (Booth.active) {
            launch.style(ink.danger, ink.blush, 14)
            launch.update(when (phase) {
                Phase.CHECKING -> "停止检测"
                Phase.STOPPING -> "正在停止"
                else -> "结束翻译"
            }, R.drawable.ui_stop)
        } else {
            launch.style(ink.onTeal, ink.teal, 14)
            if (ready) launch.update("开始翻译", R.drawable.ui_play)
            else launch.update("配置翻译服务", R.drawable.ui_settings)
        }
    }
}
