package com.sakinijino.booth

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** One set of controls shared between the floating window and the no-overlay fallback. */
internal class CaptionPanel(
    ui: Context,
    private val close: () -> Unit,
    private val resize: () -> Unit,
    private val floating: Boolean = true,
) : LinearLayout(ui) {
    private val preview = !Booth.active
    private val checking = Booth.phase == Phase.CHECKING
    private val style = CaptionStyle(ui)
    private var lastPhase: Phase? = null
    private val compact = ui.row()
    private val toolbar = ui.row()
    private val heading = ui.panelLabel("", 14)
    private val subtitles = TextView(ui)
    private val body = ScrollView(ui)
    private var availableHeight = ui.dip(ui.resources.configuration.screenHeightDp)
    private val controls = OverlaySettings(ui, style, ::restyle)
    private val ball = ui.panelIcon(R.drawable.ui_audio, "展开悬浮字幕", MINT) { showCaptions() }
    private val play = transport()
    private val expandedPlay = transport()
    var minimized = false
        private set
    var expanded = !floating
        private set
    val dragHandles get() = listOf(play, expandedPlay, heading, subtitles, ball)
    fun allowScroll(view: View) = view == subtitles && Booth.phase == Phase.PAUSED

    init {
        orientation = VERTICAL
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipToOutline = true
        addView(ball, MATCH, MATCH)
        compact.apply {
            paddingDp(4, 2)
            put(play, 48, 48)
            subtitles.apply {
                includeFontPadding = false
                setTextColor(Color.WHITE)
                setLineSpacing(ui.dip(1).toFloat(), 1.03f)
                gravity = Gravity.CENTER
                paddingDp(4, 2)
                textDirection = TEXT_DIRECTION_FIRST_STRONG
                setOnClickListener { if (!checking) showControls() }
                if (floating && !checking) setOnLongClickListener { minimize(); true }
            }
            body.apply {
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                addView(subtitles, MATCH, WRAP)
                addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                        scrollTo(0, subtitles.height)
                    }
                }
            }
            put(body, 0, WRAP, 1f)
            put(View(ui), 10, 1)
        }
        put(compact)
        toolbar.apply {
            paddingDp(5, 0)
            if (!preview) put(expandedPlay, 48, 48)
            heading.apply {
                setTextColor(MINT)
                paddingDp(if (preview) 12 else 4, 0)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { showCaptions() }
            }
            put(heading, 0, 48, 1f)
            put(ui.panelAction("字幕") { showCaptions() }.apply {
                contentDescription = "返回字幕"
                setCompoundDrawablesRelativeWithIntrinsicBounds(
                    ui.getDrawable(R.drawable.ui_cc)?.mutate()?.apply { setTint(MUTED) }, null, null, null)
                compoundDrawablePadding = ui.dip(5)
            }, 72, 48)
            if (floating) put(ui.panelIcon(R.drawable.ui_minimize, "缩成悬浮球") { minimize() }, 46, 48)
            if (preview || !floating) {
                put(ui.panelIcon(R.drawable.ui_close, if (preview) "关闭预览" else "关闭控制") { close() }, 46, 48)
            } else {
                put(ui.panelIcon(R.drawable.ui_stop, "结束翻译", 0xFFFFA693.toInt()) { Booth.stop() }, 46, 48)
            }
        }
        put(toolbar)
        put(controls)
        restyle()
        updateLayout()
    }

    private fun transport() = context.panelIcon(R.drawable.ui_pause, "暂停翻译", MINT) {
        when {
            preview -> close()
            checking -> Booth.stop()
            else -> Booth.togglePause()
        }
    }.apply {
        background = InsetDrawable(context.rounded(0x223FE6BA, 24), context.dip(5))
    }

    private fun restyle() {
        subtitles.textSize = style.sp.toFloat()
        fitDisplay(availableHeight)
        renderText(force = true)
    }

    // A reposition can pass the window’s *previous* height as the next measure spec.
    // Limit the line budget against screen bounds, never against the last measured row.
    fun fitDisplay(height: Int) {
        availableHeight = height
        val preferred = subtitles.lineHeight * style.lines + context.dip(6)
        val next = minOf(preferred, height / 2).coerceAtLeast(context.dip(48))
        if (body.layoutParams.height != next) {
            body.layoutParams = body.layoutParams.apply { this.height = next }
        }
    }

    private fun showControls() {
        if (checking || Booth.phase == Phase.STOPPING) return
        expanded = true
        minimized = false
        controls.reset()
        updateLayout()
    }

    fun showCaptions() {
        expanded = false
        minimized = false
        updateLayout()
    }

    private fun minimize() {
        expanded = false
        minimized = true
        updateLayout()
    }

    private fun updateLayout() {
        controls.visible(expanded)
        toolbar.visible(expanded)
        compact.visible(!expanded && !minimized)
        ball.visible(minimized)
        background = context.rounded(if (expanded) 0xFA112522.toInt() else 0xE812211F.toInt(),
            if (minimized) 28 else 18, 0x388AD8C4)
        if (expanded) renderSettings() else if (!minimized) renderText(force = true)
        resize()
    }

    fun render() {
        val phase = Booth.phase
        if (lastPhase != phase) {
            val wasPaused = lastPhase == Phase.PAUSED
            lastPhase = phase
            val paused = phase == Phase.PAUSED
            if (!preview && !checking) {
                // A pause in the video app should leave the video and its controls visible.
                if (paused && !minimized && Booth.pauseReason != PauseReason.PLAYER) showControls()
                if ((wasPaused && !paused || phase == Phase.STOPPING) && !minimized) showCaptions()
            }
            val icon = when {
                preview -> R.drawable.ui_close
                checking -> R.drawable.ui_stop
                paused -> R.drawable.ui_play
                else -> R.drawable.ui_pause
            }
            val description = when {
                preview -> "关闭预览"
                checking -> "停止检测"
                paused -> "继续翻译"
                else -> "暂停翻译"
            }
            for (button in listOf(play, expandedPlay)) {
                button.setImageResource(icon)
                button.contentDescription = description
                button.isEnabled = phase != Phase.STOPPING
            }
            ball.setImageResource(when {
                paused -> R.drawable.ui_pause
                preview || Booth.config.mode == "s2t" -> R.drawable.ui_cc
                else -> R.drawable.ui_audio
            })
            body.isVerticalScrollBarEnabled = paused
        }
        if (minimized) return
        if (expanded) renderSettings() else renderText()
    }

    private fun renderSettings() {
        heading.text = when {
            preview -> "字幕预览"
            Booth.phase == Phase.RECONNECTING -> Booth.status
            Booth.silent -> "等待声音"
            else -> Booth.status
        }
        controls.render()
    }

    private fun renderText(force: Boolean = false) {
        val phase = Booth.phase
        val text = SpannableStringBuilder()
        fun line(value: String, source: Boolean = false, older: Boolean = false) {
            if (value.isBlank() || source && !Booth.config.showSource) return
            if (text.isNotEmpty()) text.append('\n')
            val start = text.length
            text.append(value.trim())
            val color = when {
                older -> 0xB3C9DAD5.toInt()
                source -> MUTED
                else -> Color.WHITE
            }
            text.setSpan(ForegroundColorSpan(color), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (source) text.setSpan(RelativeSizeSpan(.78f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        when {
            checking -> line(if (Booth.heardAudio) "已检测到播放音频" else "请在目标应用播放音频…")
            preview -> { line("Tap to adjust captions.", source = true); line("轻点字幕调整样式") }
            phase == Phase.STOPPING -> line("正在结束翻译…")
            phase == Phase.RECONNECTING -> {
                Booth.entries.lastOrNull { it.translation.isNotBlank() }?.let { line(it.translation, older = true) }
                line(Booth.status + "…")
            }
            phase == Phase.CONNECTING -> line("正在连接…")
            else -> {
                val rows = Booth.entries
                // Recognition can run ahead of translation. Keep the most recent translated pair
                // visible until its successor arrives, instead of flashing unrelated source text.
                val translated = rows.indexOfLast { it.translation.isNotBlank() }
                val newest = if ((translated < 0 || phase == Phase.PAUSED) && Booth.config.showSource)
                    rows.lastIndex else translated
                if (newest >= 0) {
                    val first = if (phase == Phase.PAUSED) maxOf(0, newest - 29) else newest
                    for (i in first..newest) {
                        val entry = rows[i]
                        line(entry.source, source = true, older = i < newest)
                        line(entry.translation, older = i < newest)
                    }
                }
                if (text.isEmpty()) line(when {
                    Booth.waitingForPlayback -> "等待播放 · 播放时自动翻译"
                    phase == Phase.PAUSED -> "翻译已暂停"
                    Booth.silent -> "未检测到声音，请检查播放应用"
                    else -> "等待播放 · 轻点字幕调设置"
                })
            }
        }
        if (force || text != subtitles.text) {
            subtitles.text = text
            body.post { body.scrollTo(0, subtitles.height) }
        }
    }
}

internal fun showInAppControls(host: MainActivity): Dialog {
    val dialog = Dialog(host)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val panel = CaptionPanel(host, dialog::dismiss, {}, floating = false)
    dialog.setContentView(panel)
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
    val width = minOf(420, host.resources.configuration.screenWidthDp - 24)
    dialog.window?.setLayout(host.dip(width), WRAP)
    val unsubscribe = Booth.listen(panel::render)
    dialog.setOnDismissListener { unsubscribe() }
    return dialog
}
