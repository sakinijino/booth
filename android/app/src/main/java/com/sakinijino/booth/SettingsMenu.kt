package com.sakinijino.booth

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.ScrollView

internal class SettingsMenu(private val host: MainActivity) : FrameLayout(host) {
    private val ink = host.ink
    private val gear = host.headerButton(R.drawable.ui_gear, "设置", ::openMenu)
    private fun badge() = View(host).apply { background = host.rounded(ink.badge, 4) }
    private val indicator = badge()
    private var popup: PopupWindow? = null
    private var updateRow: View? = null
    private var menuBadge: View? = null

    init {
        addView(gear, MATCH, MATCH)
        addView(indicator, LayoutParams(host.dip(7), host.dip(7), Gravity.END or Gravity.TOP).apply {
            topMargin = host.dip(11)
            marginEnd = host.dip(10)
        })
        showBadge(false)
    }

    fun showBadge(available: Boolean) {
        gear.contentDescription = if (available) "设置，有更新提示" else "设置"
        indicator.visible(available)
        menuBadge?.visible(available)
        updateRow?.contentDescription = if (available) "版本与更新，有新版本" else "版本与更新"
    }

    private fun openMenu() {
        if (popup != null) return
        host.dismissPreview()
        val items = host.column().apply { paddingDp(0, 8) }
        fun item(title: String, icon: Int, enabled: Boolean, action: () -> Unit) = host.row().apply {
            isFocusable = true
            contentDescription = title
            minimumHeight = host.dip(48)
            paddingDp(16, 8)
            background = RippleDrawable(ColorStateList.valueOf(ink.ripple), null, host.rounded(Color.WHITE, 8))
            setOnClickListener {
                popup?.dismiss()
                action()
            }
            isEnabled = enabled
            if (!enabled) alpha = .45f
            put(ImageView(host).apply {
                setImageResource(icon)
                setColorFilter(ink.secondary)
                if (icon == R.drawable.ui_arrow) rotation = 180f
            }, 22, 22)
            put(host.label(title, 14).apply { paddingDp(12, 0) }, 0, WRAP, 1f)
            items.put(this)
        }

        val symbol = if (ink == Ink.DARK) R.drawable.ui_moon else R.drawable.ui_sun
        item("外观", symbol, true, host::chooseAppearance).apply {
            contentDescription = "外观，${host.appearance.label}"
            put(host.label(host.appearance.label, 14, ink.secondary), WRAP)
        }
        items.put(View(host).apply { setBackgroundColor(ink.line) }, MATCH, 1)
        if (Booth.active) {
            item("找回浮窗", R.drawable.ui_panel, Booth.phase != Phase.STOPPING, host::restoreOverlay)
        } else {
            item("字幕预览", R.drawable.ui_cc, true, host::previewCaptions)
        }
        item("翻译服务设置", R.drawable.ui_settings, !Booth.active, host::openSettings)
        item("检测系统音频", R.drawable.ui_audio, !Booth.active, host::checkAudio)
        updateRow = item("版本与更新", R.drawable.ui_arrow, true, host::openUpdates).apply {
            menuBadge = badge().also { put(it, 7, 7) }
        }
        showBadge(indicator.visibility == VISIBLE)

        val screen = resources.configuration
        val width = minOf((206 * screen.fontScale.coerceAtLeast(1f)).toInt(), screen.screenWidthDp - 32)
        popup = PopupWindow(ScrollView(host).apply { addView(items) }, host.dip(width), WRAP, true).apply {
            setBackgroundDrawable(host.rounded(ink.surface, 18))
            elevation = host.dip(6).toFloat()
            isOutsideTouchable = true
            setOnDismissListener {
                popup = null
                menuBadge = null
                updateRow = null
            }
            showAsDropDown(gear, 0, 0, Gravity.END)
        }
    }

    override fun onDetachedFromWindow() {
        popup?.dismiss()
        super.onDetachedFromWindow()
    }
}
