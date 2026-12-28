package com.sakinijino.booth

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

internal val languages = linkedMapOf(
    "en" to "英语", "zh" to "中文", "ja" to "日语", "de" to "德语",
    "fr" to "法语", "es" to "西班牙语", "pt" to "葡萄牙语", "id" to "印尼语",
)

internal const val MINT = 0xFF91E8CE.toInt()
internal const val MUTED = 0xFFBED4CE.toInt()
private const val FILL = 0x14FFFFFF
private const val ACTIVE = 0xFF154A40.toInt()

internal fun View.panelFill(color: Int = Color.TRANSPARENT, radius: Int = 12) {
    background = RippleDrawable(ColorStateList.valueOf(0x27FFFFFF), context.rounded(color, radius),
        context.rounded(Color.WHITE, radius))
}

internal fun Context.panelLabel(label: String, size: Int = 14) = TextView(this).apply {
    text = label
    textSize = size.toFloat()
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    setTextColor(MUTED)
    gravity = Gravity.CENTER
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    // Respect large text until a control would be truncated. Captions scale independently.
    fitLabel()
}

private fun TextView.fitLabel() {
    val preferred = textSize.toInt()
    if (preferred > context.dip(11)) {
        setAutoSizeTextTypeUniformWithConfiguration(context.dip(11), preferred, 1, TypedValue.COMPLEX_UNIT_PX)
    }
}

internal fun Context.panelAction(label: String, size: Int = 14, click: () -> Unit) = panelLabel(label, size).apply {
    contentDescription = label
    panelFill()
    setOnClickListener { click() }
}

internal fun Context.panelIcon(icon: Int, description: String, tint: Int = MUTED, click: () -> Unit) =
    ImageButton(this).apply {
        setImageResource(icon)
        scaleType = ImageView.ScaleType.CENTER
        setPadding(0, 0, 0, 0)
        contentDescription = description
        setColorFilter(tint)
        panelFill(radius = 24)
        setOnClickListener { click() }
    }

internal class CaptionStyle(context: Context) {
    private val prefs = context.getSharedPreferences("caption_panel", Context.MODE_PRIVATE)
    private val sizes = intArrayOf(16, 19, 23, 27)
    var size = prefs.getInt("size", 1).coerceIn(sizes.indices)
        set(value) {
            field = value.coerceIn(sizes.indices)
            prefs.edit().putInt("size", field).apply()
        }
    var height = prefs.getInt("height", 1).coerceIn(0, 2)
        set(value) {
            field = value.coerceIn(0, 2)
            prefs.edit().putInt("height", field).apply()
        }
    val sp get() = sizes[size]
    val lines get() = when (height) { 0 -> 2; 1 -> 3; else -> 5 }
}

private fun TextView.selected(on: Boolean) {
    isSelected = on
    setTextColor(if (on) MINT else MUTED)
    panelFill(if (on) ACTIVE else Color.TRANSPARENT, 10)
}

/** In-window pickers keep the video app focused. No Activity, popup token or keyboard required. */
internal class OverlaySettings(
    ui: Context, private val style: CaptionStyle, private val restyle: () -> Unit,
) : ScrollView(ui) {
    private val items = ui.column().apply { paddingDp(12, 4) }
    private val options = ui.column()
    private val picker = ui.column()
    private val source = languageButton(true)
    private val target = languageButton(false)
    private val speech = ui.panelAction("语音同传") { save(Booth.config.copy(mode = "s2s")) }
    private val textOnly = ui.panelAction("仅字幕") { save(Booth.config.copy(mode = "s2t")) }
    private val volume = SeekBar(ui)
    private val volumeRow = ui.row()
    private val percent = ui.panelLabel("", 13)
    private val bilingual = ui.panelAction("显示原文") { save(Booth.config.copy(showSource = !Booth.config.showSource)) }
    private val link = ui.panelAction("联动播放器") {
        val enabled = !PlaybackLink.enabled(ui)
        PlaybackLink.setEnabled(ui, enabled)
        refreshSwitches()
        if (enabled) toast("暂停或继续翻译时，尝试同步控制播放器。部分应用不支持。")
    }
    private val sizes = listOf("小", "中", "大", "特大").mapIndexed { index, name ->
        ui.panelAction(name) { style.size = index; refreshStyle(); restyle() }
            .apply { contentDescription = "字号，$name" }
    }
    private val heights = listOf("紧凑", "标准", "加高").mapIndexed { index, name ->
        ui.panelAction(name) { style.height = index; refreshStyle(); restyle() }
            .apply { contentDescription = "字幕高度，$name" }
    }
    private var lastConfig: BoothConfig? = null
    private var tracking = false

    init {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        verticalScrollbarThumbDrawable = ui.rounded(0x77BED4CE, 4)
        addView(items, MATCH, WRAP)
        items.put(options)
        items.put(picker)
        picker.visible(false)
        options.put(ui.row().apply {
            background = ui.rounded(FILL, 13)
            put(source, 0, 46, 1f)
            put(ui.panelIcon(R.drawable.ui_swap, "交换语言", MINT) {
                val c = Booth.config
                save(c.copy(source = c.target, target = c.source))
            }, 48, 46)
            put(target, 0, 46, 1f)
        })
        options.put(segment(listOf(speech, textOnly)), top = 8)
        volume.apply {
            contentDescription = "译音音量"
            max = 150
            progressTintList = ColorStateList.valueOf(MINT)
            progressBackgroundTintList = ColorStateList.valueOf(0x44FFFFFF)
            thumbTintList = ColorStateList.valueOf(MINT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(view: SeekBar) { tracking = true }
                override fun onProgressChanged(view: SeekBar, value: Int, user: Boolean) {
                    percent.text = "$value%"
                    if (user) {
                        if (tracking) Booth.setVolume(value) else persistVolume()
                    }
                }
                override fun onStopTrackingTouch(view: SeekBar) {
                    tracking = false
                    persistVolume()
                }
            })
        }
        volumeRow.apply {
            put(ui.panelLabel("译音"), 44, 44)
            put(volume, 0, 46, 1f)
            put(percent, 51, 44)
        }
        options.put(volumeRow, top = 3)
        fun setting(label: String, buttons: List<TextView>) {
            options.put(ui.row().apply {
                put(ui.panelLabel(label), 44, 44)
                put(segment(buttons), 0, WRAP, 1f)
            }, top = 6)
        }
        setting("字号", sizes)
        setting("高度", heights)
        options.put(ui.row().apply {
            put(bilingual, 0, 46, 1f)
            put(View(ui), 8, 1)
            put(link, 0, 46, 1f)
        }, top = 8)
        refreshStyle()
    }

    private fun segment(buttons: List<TextView>) = context.row().apply {
        background = context.rounded(FILL, 13)
        paddingDp(3)
        buttons.forEach { put(it, 0, 40, 1f) }
    }

    private fun languageButton(from: Boolean) = context.panelAction("", 16) { choose(from) }.apply {
        setTextColor(Color.WHITE)
        val chevron = context.getDrawable(R.drawable.ui_down)?.mutate()
        chevron?.setTint(MUTED)
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, chevron, null)
        paddingDp(9, 0)
    }

    private fun choose(from: Boolean) {
        val c = Booth.config
        val other = if (from) c.target else c.source
        val choices = languages.filterKeys { supportedPair(it, other) }
        picker.removeAllViews()
        picker.put(context.row().apply {
            put(context.panelLabel(if (from) "原文语言" else "译文语言").apply {
                gravity = Gravity.CENTER_VERTICAL
                paddingDp(10, 0)
            }, 0, 42, 1f)
            put(context.panelAction("返回") { reset() }, 60, 44)
        })
        choices.entries.chunked(2).forEach { pair ->
            picker.put(context.row().apply {
                pair.forEach { (code, name) ->
                    put(context.panelAction(name) {
                        val current = Booth.config
                        save(if (from) current.copy(source = code) else current.copy(target = code))
                        reset()
                    }.apply {
                        selected(code == if (from) c.source else c.target)
                    }, 0, 46, 1f)
                }
                if (pair.size == 1) put(View(context), 0, 46, 1f)
            })
        }
        options.visible(false)
        picker.visible(true)
        scrollTo(0, 0)
    }

    fun reset() {
        picker.visible(false)
        options.visible(true)
        scrollTo(0, 0)
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private fun save(next: BoothConfig) {
        if (next == Booth.config) return
        runCatching { Booth.save(next) }.onFailure {
            toast("无法保存设置，请重试")
            Booth.setVolume(Booth.config.volume)
            lastConfig = null
            render()
        }
    }

    private fun persistVolume() = save(Booth.config.copy(volume = volume.progress))

    private fun refreshStyle() {
        sizes.forEachIndexed { index, view -> view.selected(index == style.size) }
        heights.forEachIndexed { index, view -> view.selected(index == style.height) }
    }

    private fun refreshSwitches() {
        fun TextView.toggle(title: String, on: Boolean) {
            contentDescription = "$title，" + if (on) "已开启" else "已关闭"
            isSelected = on
            panelFill(if (on) ACTIVE else FILL, 12)
            setTextColor(if (on) MINT else MUTED)
            text = if (on) "✓  $title" else title
        }
        bilingual.toggle("显示原文", Booth.config.showSource)
        link.toggle("联动播放器", PlaybackLink.enabled(context))
    }

    fun render() {
        val config = Booth.config
        if (lastConfig == config) return
        lastConfig = config
        source.text = languages[config.source] ?: config.source
        source.contentDescription = "原文语言，${source.text}"
        target.text = languages[config.target] ?: config.target
        target.contentDescription = "译文语言，${target.text}"
        speech.selected(config.mode == "s2s")
        textOnly.selected(config.mode == "s2t")
        volumeRow.visible(config.mode == "s2s")
        if (!tracking) {
            volume.progress = config.volume
            percent.text = "${config.volume}%"
        }
        refreshSwitches()
    }
}
