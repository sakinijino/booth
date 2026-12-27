package com.sakinijino.booth

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar

private val languages = linkedMapOf(
    "en" to "英语", "zh" to "中文", "ja" to "日语", "de" to "德语",
    "fr" to "法语", "es" to "西班牙语", "pt" to "葡萄牙语", "id" to "印尼语",
)

internal class BoothScreen(private val host: MainActivity) : LinearLayout(host) {
    private val status = host.label("", 12)
    private val dot = View(host)
    private val overlayAction = Action(host, "浮动字幕", R.drawable.ui_panel, 13, onClick = host::toggleOverlay)
    private val settings = Action(host, "", R.drawable.ui_settings, onClick = host::openSettings)
    private val source = Action(host, "英语", R.drawable.ui_down, 18, true) { chooseLanguage(true) }
    private val target = Action(host, "中文", R.drawable.ui_down, 18, true) { chooseLanguage(false) }
    private val swap = Action(host, "", R.drawable.ui_swap) {
        val c = Booth.config
        host.save(c.copy(source = c.target, target = c.source))
    }
    private val speech = Action(host, "语音同传", R.drawable.ui_audio) {
        host.save(Booth.config.copy(mode = "s2s"))
    }
    private val captions = Action(host, "仅字幕", R.drawable.ui_cc) {
        host.save(Booth.config.copy(mode = "s2t"))
    }
    private val volume = SeekBar(host)
    private val percent = host.label("", 13, Ink.secondary)
    private val sound = host.row()
    private val hint = host.label("", 13, Ink.secondary)
    private val launch = Action(host, "配置服务", R.drawable.ui_settings, 16, onClick = host::primaryAction)
    private val alert = host.label("", 13)
    private val transcript = TranscriptView(host)
    private var lastPhase: Phase? = null
    private var lastConfig: BoothConfig? = null
    private var lastOverlay = false

    init {
        orientation = VERTICAL
        setBackgroundColor(Ink.base)
        val screen = resources.configuration
        val split = screen.screenWidthDp >= 700 || screen.screenWidthDp >= 550 && screen.screenHeightDp < 500
        val compact = screen.screenHeightDp < 620
        val outer = host.column().apply {
            val margin = maxOf(if (screen.screenWidthDp < 360) 10 else 16, (screen.screenWidthDp - 1080) / 2)
            setPadding(host.dip(margin), 0, host.dip(margin), host.dip(if (compact) 8 else 16))
        }
        put(outer, MATCH, MATCH)
        outer.put(header(), MATCH, if (compact) 56 else 70)
        val controls = host.column()
        controls.put(controlCard())
        alert.apply {
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            paddingDp(14, 10)
            setOnClickListener { AlertDialog.Builder(host).setMessage(text).setPositiveButton("关闭", null).show() }
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        }
        controls.put(alert, top = 10)
        if (split) {
            val body = host.row()
            outer.put(body, MATCH, 0, 1f)
            body.put(ScrollView(host).apply { addView(controls) }, (screen.screenWidthDp * .42f).toInt().coerceIn(265, 360), MATCH)
            body.put(View(host), 14)
            body.put(transcript, 0, MATCH, 1f)
        } else {
            if (compact) {
                outer.put(ScrollView(host).apply { addView(controls) }, MATCH, (screen.screenHeightDp * .42f).toInt())
            } else outer.put(controls)
            outer.put(transcript, MATCH, 0, 1f, if (compact) 8 else 14)
        }
    }

    private fun header() = host.row().apply {
        put(ImageView(host).apply { setImageResource(R.drawable.ui_logo) }, 34, 34)
        put(host.label("Booth", 25, bold = true).apply {
            letterSpacing = -.045f
            paddingDp(9, 0)
        }, WRAP)
        put(dot, 7, 7)
        put(status.apply {
            paddingDp(6, 0)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, 0, WRAP, 1f)
        if (resources.configuration.screenWidthDp < 365) {
            overlayAction.update("")
            overlayAction.getChildAt(1).visible(false)
            put(overlayAction, 46, 46)
        } else put(overlayAction, 102, 44)
        settings.contentDescription = "设置"
        put(settings, 44, 44)
    }

    private fun controlCard() = host.column().apply {
        card()
        paddingDp(14, 14)
        put(host.row().apply {
            source.style(Ink.text)
            target.style(Ink.text)
            swap.contentDescription = "交换语言"
            swap.style(Ink.teal, Ink.soft, 24)
            put(source, 0, 48, 1f)
            put(swap, 44, 44)
            put(target, 0, 48, 1f)
        })
        put(host.row().apply {
            background = host.rounded(Ink.base, 13)
            paddingDp(4)
            put(speech, 0, 42, 1f)
            put(captions, 0, 42, 1f)
        }, top = 12)
        sound.apply {
            paddingDp(4, 0)
            put(ImageView(host).apply {
                setImageResource(R.drawable.ui_sound)
                setColorFilter(Ink.secondary)
            }, 18, 18)
            put(host.label("译音", 13, Ink.secondary).apply { paddingDp(6, 0) }, WRAP)
            put(volume, 0, 48, 1f)
            put(percent.apply {
                gravity = Gravity.END
                typeface = Typeface.MONOSPACE
            }, 46)
        }
        volume.apply {
            contentDescription = "译音音量"
            max = 150
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(view: SeekBar) {}
                override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) {
                    percent.text = "$value%"
                    if (user) Booth.setVolume(value)
                }
                override fun onStopTrackingTouch(view: SeekBar) {
                    if (Booth.config.volume != view.progress) host.save(Booth.config.copy(volume = view.progress))
                }
            })
        }
        put(sound, MATCH, 52)
        hint.gravity = Gravity.CENTER
        put(hint, MATCH, 52)
        put(launch, MATCH, 50)
    }

    private fun chooseLanguage(from: Boolean) {
        val c = Booth.config
        val other = if (from) c.target else c.source
        val available = languages.filterKeys { supportedPair(it, other) }
        val checked = available.keys.indexOf(if (from) c.source else c.target)
        AlertDialog.Builder(host)
            .setTitle(if (from) "原文语言" else "译文语言")
            .setSingleChoiceItems(available.values.toTypedArray(), checked) { dialog, which ->
                val key = available.keys.elementAt(which)
                host.save(if (from) c.copy(source = key) else c.copy(target = key))
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    fun render() {
        val phase = Booth.phase
        val c = Booth.config
        if (lastPhase != phase || lastConfig != c || lastOverlay != Booth.overlayVisible) {
            renderControls(c, phase)
            lastConfig = c
            lastPhase = phase
            lastOverlay = Booth.overlayVisible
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
            val fg = if (warning) Ink.danger else if (Booth.active) Ink.teal else Ink.secondary
            dot.background = host.rounded(fg, 6)
            status.setTextColor(fg)
        }
        val note = if (warning) Booth.status else Booth.captureResult
        alert.visible(note != null)
        if (note != null && alert.text != note) {
            alert.text = note
            alert.background = host.rounded(if (error) Ink.blush else Ink.soft, 12)
            alert.setTextColor(if (error) Ink.danger else Ink.teal)
        }
        transcript.refresh()
    }

    private fun renderControls(c: BoothConfig, phase: Phase) {
        val demo = phase == Phase.DEMO
        val check = phase == Phase.CHECKING
        val audio = c.mode == "s2s" && !demo && !check
        val locked = Booth.active
        source.update(if (demo) "英语" else languages[c.source] ?: c.source)
        target.update(if (demo) "中文" else languages[c.target] ?: c.target)
        source.contentDescription = "原文语言，${source.contentDescription}"
        target.contentDescription = "译文语言，${target.contentDescription}"
        listOf(source, target, swap, captions, speech).forEach { it.available(!locked, false) }
        settings.available(!locked)
        overlayAction.isSelected = Booth.overlayVisible
        if (overlayAction.isSelected) overlayAction.style(Ink.teal, Ink.soft) else overlayAction.style()
        for (option in listOf(speech, captions)) {
            option.isSelected = (option == speech) == audio
            if (option.isSelected) option.style(Ink.teal, Color.WHITE, 10, true) else option.style()
        }
        sound.visible(audio)
        hint.visible(!audio)
        hint.text = if (check) "本机检测 · 不上传音频" else if (demo) "示例回放 · 不采集声音" else "仅显示字幕，保留系统原声"
        if (!volume.isPressed) {
            volume.progress = c.volume
            percent.text = "${c.volume}%"
        }
        launch.available(phase != Phase.STOPPING)
        if (locked) {
            launch.style(Ink.danger, Ink.blush)
            launch.update(when (phase) {
                Phase.CHECKING -> "停止检测"
                Phase.DEMO -> "停止演示"
                Phase.STOPPING -> "正在停止"
                else -> "停止翻译"
            }, R.drawable.ui_stop)
        } else {
            launch.style(Color.WHITE, Ink.teal)
            if (c.ready) launch.update("开始翻译", R.drawable.ui_play)
            else launch.update("配置服务", R.drawable.ui_settings)
        }
    }
}
